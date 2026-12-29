package dev.universaladmin.discord;

import dev.universaladmin.audit.AuditEvent;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;

/**
 * New reports as cards with Claim / Resolve / Reject buttons in the reports
 * channel, kept up to date while the report is worked on - in Discord or in
 * game. Cards from before a restart are found again by their buttons.
 */
final class ReportCards {

    static final String BUTTON = "ua-report:";

    /** How far back cards from before a restart are looked for - one page of messages. */
    private static final int LOOK_BACK = 100;
    private static final int ORANGE = 0xE67E22;
    private static final int GREEN = 0x2ECC71;
    private static final int GRAY = 0x95A5A6;
    private static final int BLUE = 0x3498DB;

    private final Texts texts;
    private final DiscordConfig config;
    private final BotChannels channels;
    /** Report id -> message id; still open while the card is being posted, so that a quick claim is not lost. */
    private final Map<Long, CompletableFuture<String>> messages = new ConcurrentHashMap<>();

    ReportCards(Texts texts, DiscordConfig config, BotChannels channels) {
        this.texts = texts;
        this.config = config;
        this.channels = channels;
    }

    /** Follows what happens to reports on this server. */
    void onAudit(AuditEvent event) {
        String type = event.type().toString();
        if (!event.success() || !type.startsWith("core:reports.")) {
            return;
        }
        OptionalLong id = reportId(event);
        if (id.isEmpty()) {
            return;
        }
        String staff = event.actor().displayName();
        switch (type) {
            case "core:reports.create" -> post(id.getAsLong(), staff,
                    event.target() == null ? "?" : event.target().displayName(), reason(event), null);
            case "core:reports.claim" -> update(id.getAsLong(), texts.get("discord.bot.report.claimed", staff), BLUE, false);
            case "core:reports.resolve" -> update(id.getAsLong(), texts.get("discord.bot.report.resolved", staff), GREEN, true);
            case "core:reports.reject" -> update(id.getAsLong(), texts.get("discord.bot.report.rejected", staff), GRAY, true);
            default -> {
            }
        }
    }

    static OptionalLong reportId(AuditEvent event) {
        String correlation = event.correlationId();
        return correlation == null || !correlation.startsWith("report#")
                ? OptionalLong.empty() : number(correlation.substring("report#".length()));
    }

    /** What the player wrote - stored with the event; before UniversalAdmin 1.9 only as part of its summary. */
    static String reason(AuditEvent event) {
        return EventText.value(event, 1).orElseGet(() -> {
            String prefix = "Reported " + (event.target() == null ? "" : event.target().displayName()) + ": ";
            return event.summary().startsWith(prefix) ? event.summary().substring(prefix.length()) : event.summary();
        });
    }

    /** @param server where the report was filed, {@code null} for this server */
    void post(long id, String reporter, String target, String reason, String server) {
        String channel = config.bot().reports();
        if (id <= 0 || channels.find(channel).isEmpty()) {
            return;
        }
        MessageEmbed embed = embed(id, reporter, target, reason, server);
        messages.put(id, channels.send(channel, found -> found.sendMessageEmbeds(embed)
                        .addComponents(ActionRow.of(buttons(id, false, false))))
                .thenApply(Message::getId));
    }

    /** A card's button was pressed: from now on this message is the one to update. */
    void remember(long id, String messageId) {
        messages.put(id, CompletableFuture.completedFuture(messageId));
    }

    /** Finds the open cards among the latest messages of the reports channel. */
    void findOpenCards() {
        channels.send(config.bot().reports(), channel -> channel.getHistory().retrievePast(LOOK_BACK)).thenAccept(found -> {
            if (found == null) {
                return;
            }
            for (Message message : found) {
                if (message.getAuthor().equals(message.getJDA().getSelfUser())) {
                    openReport(message).ifPresent(id ->
                            messages.putIfAbsent(id, CompletableFuture.completedFuture(message.getId())));
                }
            }
        });
    }

    private static Optional<Long> openReport(Message message) {
        return message.getComponentTree().findAll(Button.class).stream()
                .filter(button -> !button.isDisabled())
                .map(button -> reportOf(button.getCustomId()))
                .filter(OptionalLong::isPresent)
                .map(OptionalLong::getAsLong)
                .findFirst();
    }

    /** The report a button belongs to: {@code ua-report:<action>:<id>}. */
    static OptionalLong reportOf(String buttonId) {
        if (buttonId == null || !buttonId.startsWith(BUTTON)) {
            return OptionalLong.empty();
        }
        return number(buttonId.substring(buttonId.lastIndexOf(':') + 1));
    }

    private static OptionalLong number(String text) {
        try {
            return OptionalLong.of(Long.parseLong(text));
        } catch (NumberFormatException e) {
            return OptionalLong.empty();
        }
    }

    private void update(long id, String status, int color, boolean closed) {
        CompletableFuture<String> card = closed ? messages.remove(id) : messages.get(id);
        if (card == null) {
            return;
        }
        String channel = config.bot().reports();
        card.thenCompose(messageId -> channels.send(channel, found -> found.retrieveMessageById(messageId))).thenAccept(message -> {
            if (message != null && !message.getEmbeds().isEmpty()) {
                MessageEmbed updated = withStatus(message.getEmbeds().get(0), texts.get("discord.bot.report.status"), status, color);
                channels.send(channel, found -> message.editMessageEmbeds(updated)
                        .setComponents(ActionRow.of(buttons(id, true, closed))));
            }
        });
    }

    /** The card with its last line - the status - replaced, whatever language it was written in. */
    static MessageEmbed withStatus(MessageEmbed card, String label, String status, int color) {
        EmbedBuilder updated = new EmbedBuilder(card).setColor(color);
        updated.getFields().removeIf(field -> !field.isInline());
        return updated.addField(label, Markdown.text(status, 1024), false).build();
    }

    private MessageEmbed embed(long id, String reporter, String target, String reason, String server) {
        String serverName = config.serverName();
        return new EmbedBuilder()
                .setTitle(texts.get("discord.bot.report.title", String.valueOf(id)))
                .setDescription(Markdown.text(reason == null ? "" : reason, 2000))
                .setColor(ORANGE)
                .addField(texts.get("discord.bot.report.player"), Markdown.text(target, 256), true)
                .addField(texts.get("discord.bot.report.reporter"), Markdown.text(reporter, 256), true)
                .setFooter(EmbedFormatter.limit(server == null ? serverName : serverName + " • " + server, 300))
                .setTimestamp(Instant.now())
                .build();
    }

    private List<Button> buttons(long id, boolean claimed, boolean closed) {
        return List.of(
                Button.primary(BUTTON + "claim:" + id, texts.get("discord.bot.report.claim")).withDisabled(claimed || closed),
                Button.success(BUTTON + "resolve:" + id, texts.get("discord.bot.report.resolve")).withDisabled(closed),
                Button.danger(BUTTON + "reject:" + id, texts.get("discord.bot.report.reject")).withDisabled(closed));
    }
}
