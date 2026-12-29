package dev.universaladmin.discord;

import dev.universaladmin.chat.StaffChat;
import dev.universaladmin.command.RemoteCommands;
import dev.universaladmin.core.UniversalAdmin;
import dev.universaladmin.permission.PermissionNode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.components.label.Label;
import net.dv8tion.jda.api.components.textinput.TextInput;
import net.dv8tion.jda.api.components.textinput.TextInputStyle;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.CommandAutoCompleteInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.modals.Modal;

/**
 * What comes from Discord: slash commands and their completion, the buttons
 * of the report cards, and messages in the staff chat channel. Runs on JDA's
 * threads. A member may do what their roles allow ({@link RolePermissions}) -
 * the check itself happens in UniversalAdmin, like in game.
 */
final class BotListener extends ListenerAdapter {

    private static final PermissionNode STAFF_CHAT = PermissionNode.of("universaladmin.chat.staff");
    private static final PermissionNode MANAGE_REPORTS = PermissionNode.of("universaladmin.reports.manage");
    private static final String REPORT_MODAL = "ua-report-note:";

    /** As much as fits into one line of the game's chat; longer messages take several. */
    private static final int CHAT_LINE = 256;
    private static final int MAX_CHAT_LINES = 4;

    private final DiscordBot bot;
    private final UniversalAdmin universalAdmin;
    private final DiscordConfig config;
    private final Texts texts;
    private final BotChannels channels;
    private final ReportCards reports;

    BotListener(DiscordBot bot, UniversalAdmin universalAdmin, DiscordConfig config, Texts texts, BotChannels channels, ReportCards reports) {
        this.bot = bot;
        this.universalAdmin = universalAdmin;
        this.config = config;
        this.texts = texts;
        this.channels = channels;
        this.reports = reports;
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        if (bot.stopped()) {
            return; // the bot that replaced this one answers
        }
        Member member = event.getMember();
        Optional<BotCommands.Definition> definition = BotCommands.find(event.getName());
        if (member == null || definition.isEmpty() || !isOurGuild(event.getGuild())) {
            answer(event, "discord.bot.unavailable");
            return;
        }
        BotCommands.Result result = BotCommands.commandLine(definition.get(), name -> {
            OptionMapping option = event.getOption(name);
            return option == null ? null : option.getAsString();
        });
        if (result.invalid() != null) {
            answer(event, result.invalid().messageKey());
            return;
        }
        run(event, member, result.commandLine());
    }

    @Override
    public void onCommandAutoCompleteInteraction(CommandAutoCompleteInteractionEvent event) {
        if (bot.stopped()) {
            return;
        }
        Member member = event.getMember();
        Optional<BotCommands.Definition> definition = BotCommands.find(event.getName());
        Optional<RemoteCommands> commands = universalAdmin.services().get(RemoteCommands.class);
        if (member == null || definition.isEmpty() || commands.isEmpty() || !isOurGuild(event.getGuild())) {
            event.replyChoiceStrings(List.of()).queue(null, error -> { });
            return;
        }
        String typed = event.getFocusedOption().getValue();
        String line = BotCommands.completionLine(definition.get(), event.getFocusedOption().getName(), typed, name -> {
            OptionMapping value = event.getOption(name);
            return value == null ? null : value.getAsString();
        });
        commands.get().complete(bot.actor(member), line)
                .completeOnTimeout(List.of(), 2, TimeUnit.SECONDS)
                .exceptionally(error -> List.of())
                .thenAccept(choices -> event.replyChoiceStrings(choices(definition.get(), typed, choices)).queue(null, error -> { }));
    }

    /** For {@code /ua}: the whole line with the last word completed; for player options: the names. Discord refuses empty ones. */
    static Set<String> choices(BotCommands.Definition definition, String typed, List<String> completions) {
        String head = definition.adminCommand().isEmpty() ? typed.substring(0, typed.lastIndexOf(' ') + 1) : "";
        Set<String> result = new LinkedHashSet<>();
        for (String completion : completions) {
            String value = head + completion;
            if (!completion.isBlank() && value.length() <= OptionData.MAX_CHOICE_VALUE_LENGTH && result.size() < OptionData.MAX_CHOICES) {
                result.add(value);
            }
        }
        return result;
    }

    @Override
    public void onButtonInteraction(ButtonInteractionEvent event) {
        String button = event.getComponentId();
        if (bot.stopped() || !button.matches(ReportCards.BUTTON + "(claim|resolve|reject):\\d+")) {
            return;
        }
        Member member = event.getMember();
        if (member == null || !isOurGuild(event.getGuild())) {
            answer(event, "discord.bot.unavailable");
            return;
        }
        if (!bot.actor(member).hasPermission(MANAGE_REPORTS)) {
            answer(event, "discord.bot.not-allowed");
            return;
        }
        ReportCards.reportOf(button).ifPresent(id -> reports.remember(id, event.getMessageId()));
        String[] parts = button.substring(ReportCards.BUTTON.length()).split(":");
        if (parts[0].equals("claim")) {
            run(event, member, "reports claim " + parts[1]);
            return;
        }
        TextInput note = TextInput.create("note", TextInputStyle.PARAGRAPH).setRequired(false).setMaxLength(400).build();
        Modal modal = Modal.create(REPORT_MODAL + parts[0] + ":" + parts[1],
                        EmbedFormatter.limit(texts.get("discord.bot.report.note-title", parts[1]), Modal.MAX_TITLE_LENGTH))
                .addComponents(Label.of(EmbedFormatter.limit(texts.get("discord.bot.report.note-label"), Label.LABEL_MAX_LENGTH), note))
                .build();
        event.replyModal(modal).queue(null, error -> { });
    }

    @Override
    public void onModalInteraction(ModalInteractionEvent event) {
        String id = event.getModalId();
        Member member = event.getMember();
        if (bot.stopped() || member == null || !isOurGuild(event.getGuild()) || !id.matches(REPORT_MODAL + "(resolve|reject):\\d+")) {
            return;
        }
        String[] parts = id.substring(REPORT_MODAL.length()).split(":");
        var value = event.getValue("note");
        String note = value == null ? "" : value.getAsString().replaceAll("\\s+", " ").trim();
        run(event, member, "reports " + parts[0] + " " + parts[1] + (note.isEmpty() ? "" : " " + note));
    }

    @Override
    public void onMessageReceived(MessageReceivedEvent event) {
        Member member = event.getMember();
        if (bot.stopped() || member == null || event.getAuthor().isBot() || event.isWebhookMessage()
                || !event.getChannel().getId().equals(config.bot().staffChat())) {
            return;
        }
        Message message = event.getMessage();
        if (!bot.actor(member).hasPermission(STAFF_CHAT)) {
            channels.send(config.bot().staffChat(), channel -> message.addReaction(Emoji.fromUnicode("🚫")));
            return;
        }
        String text = message.getContentDisplay().replaceAll("\\s+", " ").trim();
        if (!message.getAttachments().isEmpty()) {
            text = (text + " " + texts.get("discord.bot.attachment")).trim();
        }
        if (text.isEmpty()) {
            return;
        }
        List<String> lines = lines(text, CHAT_LINE, MAX_CHAT_LINES);
        universalAdmin.services().get(StaffChat.class).ifPresent(chat ->
                lines.forEach(line -> chat.send(member.getEffectiveName(), line, DiscordBot.VIA)));
    }

    /** {@code text} in at most {@code maxLines} pieces of at most {@code length} characters, cut between words where possible. */
    static List<String> lines(String text, int length, int maxLines) {
        List<String> lines = new ArrayList<>();
        String rest = text;
        while (rest.length() > length && lines.size() < maxLines - 1) {
            int space = rest.lastIndexOf(' ', length);
            int end = space > length / 2 ? space : Character.isHighSurrogate(rest.charAt(length - 1)) ? length - 1 : length;
            lines.add(rest.substring(0, end).trim());
            rest = rest.substring(end).trim();
        }
        lines.add(EmbedFormatter.limit(rest, length));
        return lines;
    }

    private void run(IReplyCallback event, Member member, String commandLine) {
        event.deferReply(true).queue(hook -> bot.run(member, commandLine, hook), error -> { });
    }

    private void answer(IReplyCallback event, String key) {
        event.reply(texts.get(key)).setEphemeral(true).queue(null, error -> { });
    }

    private boolean isOurGuild(Guild guild) {
        return guild != null && guild.getId().equals(config.bot().guildId());
    }
}
