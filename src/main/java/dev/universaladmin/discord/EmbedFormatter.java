package dev.universaladmin.discord;

import dev.universaladmin.audit.AuditEvent;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Turns an {@link AuditEvent} into a Discord embed: a readable title and
 * sentence in the server's language ({@link EventText}), staff member /
 * player / reason fields and a colour per kind of action. Text from the
 * game is escaped ({@link Markdown}) and cut to Discord's limits here, so
 * an {@link Embed} can be sent as it is. Webhook messages always switch
 * mentions off ({@code allowed_mentions.parse = []}), so a reason containing
 * {@code @everyone} can never ping anyone.
 */
final class EmbedFormatter {

    /** Discord allows 4096 for the description, but only 6000 for a whole embed. */
    private static final int MAX_DESCRIPTION = 2000;
    private static final int MAX_FIELD = 1024;
    private static final int MAX_NAME = 256;
    private static final int MAX_FOOTER = 300;

    private static final int RED = 0xE74C3C;
    private static final int DARK_RED = 0x992D22;
    private static final int ORANGE = 0xE67E22;
    private static final int YELLOW = 0xF1C40F;
    private static final int GREEN = 0x2ECC71;
    private static final int BLUE = 0x3498DB;
    private static final int GRAY = 0x95A5A6;

    /**
     * Colour - and the title for a UniversalAdmin without translated ones -
     * of the event types an admin cares about most; anything else gets a
     * generic one.
     */
    private static final Map<String, Style> STYLES = Map.ofEntries(
            Map.entry("core:moderation.kick", new Style("Kick", YELLOW)),
            Map.entry("core:moderation.ban", new Style("Ban", RED)),
            Map.entry("core:moderation.tempban", new Style("Temporary ban", RED)),
            Map.entry("core:moderation.ipban", new Style("IP ban", DARK_RED)),
            Map.entry("core:moderation.mute", new Style("Mute", ORANGE)),
            Map.entry("core:moderation.tempmute", new Style("Temporary mute", ORANGE)),
            Map.entry("core:moderation.warn", new Style("Warning", YELLOW)),
            Map.entry("core:moderation.freeze", new Style("Freeze", BLUE)),
            Map.entry("core:moderation.unban", new Style("Unban", GREEN)),
            Map.entry("core:moderation.unmute", new Style("Unmute", GREEN)),
            Map.entry("core:moderation.unfreeze", new Style("Unfreeze", GREEN)),
            Map.entry("core:moderation.removewarn", new Style("Warning removed", GREEN)),
            Map.entry("core:reports.create", new Style("New report", ORANGE)),
            Map.entry("core:reports.claim", new Style("Report claimed", BLUE)),
            Map.entry("core:reports.resolve", new Style("Report resolved", GREEN)),
            Map.entry("core:reports.reject", new Style("Report rejected", GRAY)),
            Map.entry("core:server.shutdown", new Style("Server shutdown", DARK_RED)),
            Map.entry("core:server.restart", new Style("Server restart", ORANGE)),
            Map.entry("core:server.maintenance.enable", new Style("Maintenance on", ORANGE)),
            Map.entry("core:server.maintenance.disable", new Style("Maintenance off", GREEN)));

    private final Texts texts;

    EmbedFormatter(Texts texts) {
        this.texts = texts;
    }

    /** One embed, ready for Discord - shared by the webhook ({@link #message}) and the bot. */
    record Embed(String title, String description, int color, List<Field> fields, String footer, Instant timestamp) {

        record Field(String name, String value, boolean inline) {
        }

        /** What counts towards Discord's limit of 6000 characters for all embeds of a message. */
        int characters() {
            int fieldCharacters = fields.stream().mapToInt(field -> field.name().length() + field.value().length()).sum();
            return title.length() + description.length() + footer.length() + fieldCharacters;
        }
    }

    /**
     * One embed as webhook JSON.
     *
     * @param identity   the name and avatar it is posted with - embeds with the same one can share a message
     * @param characters see {@link Embed#characters()}
     */
    record WebhookMessage(String identity, String embed, int characters) {

        /** The request body for several embeds with the same identity (at most ten). */
        static String payload(List<WebhookMessage> messages) {
            StringBuilder embeds = new StringBuilder();
            for (WebhookMessage message : messages) {
                embeds.append(embeds.isEmpty() ? "" : ",").append(message.embed());
            }
            return "{" + messages.get(0).identity() + ",\"allowed_mentions\":{\"parse\":[]},\"embeds\":[" + embeds + "]}";
        }
    }

    Embed embed(AuditEvent event, DiscordConfig config) {
        String type = event.type().toString();
        Style style = STYLES.getOrDefault(type, new Style(fallbackTitle(type), BLUE));
        String title = EventText.title(texts, event).orElse(style.title());
        List<Embed.Field> fields = new ArrayList<>();
        fields.add(field("staff", event.actor().displayName(), MAX_NAME, true));
        if (event.target() != null) {
            fields.add(field("target", event.target().displayName(), MAX_NAME, true));
        }
        if (event.reason() != null && !event.reason().isBlank()) {
            fields.add(field("reason", event.reason(), MAX_FIELD, false));
        }
        if (event.oldValue() != null || event.newValue() != null) {
            fields.add(field("change", (event.oldValue() == null ? "-" : event.oldValue())
                    + " → " + (event.newValue() == null ? "-" : event.newValue()), MAX_FIELD, false));
        }
        return new Embed(
                limit(event.success() ? title : texts.get("discord.embed.failed", title), 256),
                Markdown.text(EventText.sentence(texts, event).orElse(event.summary()), MAX_DESCRIPTION),
                event.success() ? style.color() : GRAY,
                fields,
                limit(config.serverName() + " • " + type, MAX_FOOTER),
                event.timestamp());
    }

    /** The message for {@code /admin discord test}. */
    Embed testEmbed(DiscordConfig config, String sentBy) {
        return new Embed(
                limit(texts.get("discord.embed.test-title"), 256),
                Markdown.text(texts.get("discord.embed.test-text", sentBy, config.serverName()), MAX_DESCRIPTION),
                GREEN,
                List.of(),
                limit(config.serverName(), MAX_FOOTER),
                Instant.now());
    }

    static WebhookMessage message(Embed embed, DiscordConfig config) {
        StringBuilder fields = new StringBuilder();
        for (Embed.Field field : embed.fields()) {
            fields.append(fields.isEmpty() ? "" : ",")
                    .append("{\"name\":").append(Json.string(field.name()))
                    .append(",\"value\":").append(Json.string(field.value()))
                    .append(",\"inline\":").append(field.inline()).append('}');
        }
        String identity = "\"username\":" + Json.string(config.username())
                + (config.avatarUrl().isEmpty() ? "" : ",\"avatar_url\":" + Json.string(config.avatarUrl()));
        String json = "{\"title\":" + Json.string(embed.title())
                + ",\"description\":" + Json.string(embed.description())
                + ",\"color\":" + embed.color()
                + ",\"fields\":[" + fields + "]"
                + ",\"footer\":{\"text\":" + Json.string(embed.footer()) + "}"
                + ",\"timestamp\":" + Json.string(DateTimeFormatter.ISO_INSTANT.format(embed.timestamp())) + "}";
        return new WebhookMessage(identity, json, embed.characters());
    }

    private Embed.Field field(String name, String value, int max, boolean inline) {
        return new Embed.Field(texts.get("discord.embed." + name),
                value == null || value.isBlank() ? "-" : Markdown.text(value, max), inline);
    }

    /** {@code core:worlds.time.set} → {@code Worlds: time set}. */
    static String fallbackTitle(String type) {
        String name = type.contains(":") ? type.substring(type.indexOf(':') + 1) : type;
        int dot = name.indexOf('.');
        String module = dot < 0 ? name : name.substring(0, dot);
        String rest = dot < 0 ? "" : name.substring(dot + 1).replace('.', ' ').replace('-', ' ');
        String capitalized = module.isEmpty() ? module : module.substring(0, 1).toUpperCase(Locale.ROOT) + module.substring(1);
        return rest.isEmpty() ? capitalized : capitalized + ": " + rest;
    }

    static String limit(String value, int max) {
        if (value.length() <= max) {
            return value;
        }
        int end = Character.isHighSurrogate(value.charAt(max - 2)) ? max - 2 : max - 1;
        return value.substring(0, end) + "…";
    }

    private record Style(String title, int color) {
    }
}
