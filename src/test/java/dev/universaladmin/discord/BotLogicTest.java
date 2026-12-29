package dev.universaladmin.discord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.universaladmin.action.ActionTarget;
import dev.universaladmin.action.Actor;
import dev.universaladmin.action.Source;
import dev.universaladmin.audit.AuditEvent;
import dev.universaladmin.audit.AuditEventType;
import dev.universaladmin.chat.StaffChat;
import dev.universaladmin.permission.PermissionEvaluator;
import dev.universaladmin.permission.PermissionNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.exceptions.InvalidTokenException;
import net.dv8tion.jda.api.requests.CloseCode;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.kyori.adventure.text.Component;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class BotLogicTest {

    @Test
    void rolesGrantTheirPatternsOnly() {
        RolePermissions roles = new RolePermissions(Map.of(
                "1", List.of("*"),
                "2", List.of("universaladmin.moderation.*", "universaladmin.chat.staff")));

        PermissionEvaluator admin = roles.forRoles(List.of("1"));
        PermissionEvaluator moderator = roles.forRoles(List.of("2", "99"));
        PermissionEvaluator nobody = roles.forRoles(List.of("99"));

        assertTrue(admin.has(PermissionNode.of("universaladmin.server.shutdown")));
        assertTrue(moderator.has(PermissionNode.of("universaladmin.moderation.ban")));
        assertTrue(moderator.has(PermissionNode.of("universaladmin.moderation")));
        assertTrue(moderator.has(PermissionNode.of("universaladmin.chat.staff")));
        assertFalse(moderator.has(PermissionNode.of("universaladmin.moderationx")));
        assertFalse(moderator.has(PermissionNode.of("universaladmin.server.shutdown")));
        assertFalse(nobody.has(PermissionNode.of("universaladmin.chat.staff")));
    }

    @Test
    void slashCommandsBecomeAdminCommandLines() {
        BotCommands.Definition ban = BotCommands.find("ban").orElseThrow();

        assertEquals("ban Steve 7d griefing at spawn", line(ban, Map.of("player", "Steve", "duration", "7d", "reason", "griefing  at spawn")));
        assertEquals("ban Steve permanent griefing", line(ban, Map.of("player", "Steve", "duration", "permanent", "reason", "griefing")));
        assertEquals("ban Steve", line(ban, Map.of("player", "Steve")));
        assertEquals("history Notch", line(BotCommands.find("history").orElseThrow(), Map.of("player", "Notch")));
        assertEquals("notes Steve add watch him", line(BotCommands.find("ua").orElseThrow(), Map.of("command", " notes  Steve add watch him ")));
    }

    /** The ban command takes the first word of the reason as the duration if it is one. */
    @Test
    void aReasonIsNeverReadAsADuration() {
        BotCommands.Definition ban = BotCommands.find("ban").orElseThrow();

        assertEquals("ban Steve permanent 7d old account", line(ban, Map.of("player", "Steve", "reason", "7d old account")));
        assertEquals("ban Steve 12h 7d old account", line(ban, Map.of("player", "Steve", "duration", "12h", "reason", "7d old account")));
        assertEquals("kick Steve 7d old account", line(BotCommands.find("kick").orElseThrow(), Map.of("player", "Steve", "reason", "7d old account")));
    }

    /** A duration UniversalAdmin does not know would become part of the reason of a permanent ban. */
    @Test
    void refusesDurationsUniversalAdminDoesNotKnow() {
        BotCommands.Definition ban = BotCommands.find("ban").orElseThrow();

        for (String duration : List.of("1y", "0d", "7", "99999999999999999999d", "9999999999w", "1.5h")) {
            assertEquals("discord.bot.invalid-duration", invalid(ban, Map.of("player", "Steve", "duration", duration)), duration);
        }
        assertEquals("ban Steve 1d12h", line(ban, Map.of("player", "Steve", "duration", "1d 12h")));
        assertEquals("ban Steve 2W", line(ban, Map.of("player", "Steve", "duration", "2W")));
        assertEquals("ban Steve", line(ban, Map.of("player", "Steve", "duration", "Perm")));
    }

    @Test
    void takesTheNamesOfBedrockPlayers() {
        BotCommands.Definition history = BotCommands.find("history").orElseThrow();

        assertEquals("history .Steve123", line(history, Map.of("player", ".Steve123")));
        assertEquals("discord.bot.invalid-player", invalid(history, Map.of("player", "..Steve")));
    }

    @Test
    void refusesOptionsThatCouldSmuggleArguments() {
        BotCommands.Definition ban = BotCommands.find("ban").orElseThrow();

        assertEquals("discord.bot.invalid-player", invalid(ban, Map.of("player", "Steve confirm")));
        assertEquals("discord.bot.invalid-player", invalid(ban, Map.of("player", "@everyone")));
        assertEquals("discord.bot.invalid-duration", invalid(ban, Map.of("player", "Steve", "duration", "forever and ever")));
        assertEquals("discord.bot.missing-option", invalid(BotCommands.find("warn").orElseThrow(), Map.of("player", "Steve")));
        assertEquals("discord.bot.empty-command", invalid(BotCommands.find("ua").orElseThrow(), Map.of()));
    }

    @Test
    void punishTakesATemplateAndCompletesItAfterThePlayer() {
        BotCommands.Definition punish = BotCommands.find("punish").orElseThrow();

        assertEquals("punish Steve spam in global chat", line(punish, Map.of("player", "Steve", "template", "spam", "note", "in global  chat")));
        assertEquals("discord.bot.invalid-template", invalid(punish, Map.of("player", "Steve", "template", "spam confirm")));
        assertEquals("discord.bot.missing-option", invalid(punish, Map.of("player", "Steve")));
        assertEquals("punish Steve sp", BotCommands.completionLine(punish, "template", "sp", Map.of("player", " Steve ")::get));
        assertEquals("punish St", BotCommands.completionLine(punish, "player", "St", Map.<String, String>of()::get));
        assertEquals("notes St", BotCommands.completionLine(BotCommands.find("ua").orElseThrow(), "command", "notes St", name -> null));
    }

    @Test
    void requiredOptionsComeFirst() {
        List<String> names = BotCommands.ordered(BotCommands.find("ban").orElseThrow()).stream().map(BotCommands.Option::name).toList();
        assertEquals("player", names.get(0));
    }

    @Test
    void repliesAreCleanedForDiscord() {
        String text = ReplyCollector.render(List.of("[UA] Banned Steve for 7d.", "``` sneaky"));

        assertTrue(text.startsWith("```\n"));
        assertTrue(text.contains("Banned Steve for 7d.\n"));
        assertFalse(text.contains("[UA]"));
        assertFalse(text.substring(4, text.length() - 3).contains("```"));

        String longReply = ReplyCollector.render(Collections.nCopies(200, "a line of text that is long enough"));
        assertTrue(longReply.length() <= ReplyCollector.MAX_LENGTH + 10);
    }

    @Test
    void collectsLinesIntoOneReply() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            List<String> outputs = Collections.synchronizedList(new ArrayList<>());
            ReplyCollector collector = new ReplyCollector(timer, outputs::add, "nothing").start();
            collector.accept(Component.text("[UA] first"));
            collector.accept(Component.text("second"));
            timer.schedule(() -> { }, 1500, TimeUnit.MILLISECONDS).get();

            assertEquals(1, outputs.size());
            assertTrue(outputs.get(0).contains("first\nsecond\n"));
        } finally {
            timer.shutdownNow();
        }
    }

    /** /ua discord reload replaces the bot that is about to answer. */
    @Test
    void stillAnswersWhenTheTimerIsGone() {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        List<String> outputs = new ArrayList<>();
        ReplyCollector collector = new ReplyCollector(timer, outputs::add, "nothing").start();
        timer.shutdownNow();

        collector.accept(Component.text("reloaded"));

        assertEquals(1, outputs.size());
        assertTrue(outputs.get(0).contains("reloaded"));
    }

    @Test
    void completionsAreWhatDiscordAccepts() {
        BotCommands.Definition any = BotCommands.find("ua").orElseThrow();
        BotCommands.Definition ban = BotCommands.find("ban").orElseThrow();

        assertEquals(List.of("notes Steve"), List.copyOf(BotListener.choices(any, "notes St", List.of("Steve", "", " "))));
        assertEquals(List.of("Steve"), List.copyOf(BotListener.choices(ban, "St", List.of("Steve", "Steve"))));
        assertEquals(25, BotListener.choices(ban, "", IntStream.range(0, 40).mapToObj(i -> "p" + i).toList()).size());
        assertTrue(BotListener.choices(any, "x".repeat(99) + " ", List.of("Steve")).isEmpty());
    }

    @Test
    void longStaffMessagesTakeSeveralLinesInsteadOfBeingCut() {
        String message = "word ".repeat(100).trim();

        List<String> lines = BotListener.lines(message, 256, 4);

        assertEquals(2, lines.size());
        assertEquals(message, String.join(" ", lines));
        assertTrue(lines.stream().allMatch(line -> line.length() <= 256));
        List<String> endless = BotListener.lines("x".repeat(5000), 256, 4);
        assertEquals(4, endless.size());
        assertTrue(endless.get(3).endsWith("…"));
        assertEquals(List.of("hi"), BotListener.lines("hi", 256, 4));
    }

    @Test
    void staffChatFitsIntoADiscordMessage() {
        String line = DiscordBot.staffLine(new StaffChat.Message("Ni_ck", "*".repeat(3000), "lobby", null));

        assertTrue(line.startsWith("**[lobby]** **Ni\\_ck**: \\*"), line);
        assertTrue(line.length() <= 2000);
    }

    /** Members choose their name on a Discord server themselves - the audit log must still say who it was. */
    @Test
    void theAuditLogKnowsTheRealDiscordName() {
        assertEquals("Steve (evil_mod)", DiscordBot.actorName("Steve", "evil_mod"));
        assertEquals("Steve", DiscordBot.actorName("Steve", "steve"));
        // UniversalAdmin has columns that take 64 characters.
        String longest = DiscordBot.ACTOR_PREFIX + DiscordBot.actorName("N".repeat(32), "u".repeat(32));
        assertEquals("Discord:" + "N".repeat(20) + "\u2026 (" + "u".repeat(32) + ")", longest);
        assertEquals(64, longest.length());
        assertEquals("N".repeat(19) + "\u2026 (" + "u".repeat(32) + ")",
                DiscordBot.actorName("N".repeat(19) + "\uD83D\uDE00".repeat(6), "u".repeat(32)), "no half characters");
    }

    @Test
    void saysWhyTheBotCannotConnect() {
        ConnectProblem token = ConnectProblem.of(new InvalidTokenException());
        ConnectProblem intent = ConnectProblem.of(CloseCode.DISALLOWED_INTENTS);
        ConnectProblem outage = ConnectProblem.of(new IllegalStateException("UnknownHostException: discord.com\nmore"));

        assertFalse(token.retry());
        assertTrue(token.advice().contains("Reset Token"));
        assertEquals(token, ConnectProblem.of(CloseCode.AUTHENTICATION_FAILED));
        assertFalse(intent.retry());
        assertTrue(intent.advice().contains("Message Content Intent"));
        assertTrue(outage.retry());
        assertTrue(outage.advice().contains("discord.com") && !outage.advice().contains("more"));
        assertTrue(ConnectProblem.of((CloseCode) null).retry());
        assertFalse(ConnectProblem.of(new NoSuchMethodError("x")).retry());
        assertEquals(15, DiscordBot.retryDelay(1).toSeconds());
        assertEquals(60, DiscordBot.retryDelay(3).toSeconds());
        assertEquals(300, DiscordBot.retryDelay(500).toSeconds());
    }

    @Test
    void asksToReadMessagesOnlyForTheStaffChat() {
        assertTrue(DiscordBot.intents(new DiscordConfig.BotSettings("t", "1", "", "", "", Map.of(), "")).isEmpty());
        assertTrue(DiscordBot.intents(new DiscordConfig.BotSettings("t", "1", "", "2", "", Map.of(), ""))
                .contains(GatewayIntent.MESSAGE_CONTENT));
    }

    @Test
    void aReportCardShowsTheReasonAlone() {
        AuditEvent.Builder event = AuditEvent.builder(AuditEventType.core("reports.create"), Actor.console(), Source.COMMAND,
                "Reported Steve: flying").target(ActionTarget.player(UUID.randomUUID(), "Steve")).correlationId("report#12");

        assertEquals("flying", ReportCards.reason(event.build()));
        assertEquals("flying high", ReportCards.reason(event.metadata(Map.of("arg.0", "Steve", "arg.1", "flying high")).build()));
        assertEquals(12, ReportCards.reportId(event.build()).orElseThrow());
        assertTrue(ReportCards.reportId(event.correlationId("report#x").build()).isEmpty());
        assertEquals(12, ReportCards.reportOf("ua-report:resolve:12").orElseThrow());
        assertTrue(ReportCards.reportOf("other:resolve:12").isEmpty());
    }

    @Test
    void aCardHasOneStatusWhateverLanguageItWasWrittenIn() {
        MessageEmbed card = new EmbedBuilder().setTitle("Report #1").addField("Player", "Steve", true).build();

        MessageEmbed claimed = ReportCards.withStatus(card, "Status", "claimed by a_b", 1);
        MessageEmbed closed = ReportCards.withStatus(claimed, "Stand", "closed", 2);

        assertEquals("claimed by a\\_b", claimed.getFields().get(1).getValue());
        assertEquals(List.of("Player", "Stand"), closed.getFields().stream().map(MessageEmbed.Field::getName).toList());
    }

    @Test
    void saysWhatInTheConfigCannotWork() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString("""
                mode: bot
                bot:
                  guild-id: 123456789012345678
                  channels:
                    log: "#log"
                  roles:
                    Admin: ["*"]
                    333333333333333333: universaladmin.*
                    444444444444444444: []
                """);

        List<String> problems = DiscordConfig.problems(yaml);

        assertEquals(3, problems.size(), problems.toString());
        assertTrue(problems.get(0).contains("bot.channels.log"));
        assertTrue(problems.get(1).contains("\"Admin\""));
        assertTrue(problems.get(2).contains("444444444444444444"));
        assertEquals(List.of("universaladmin.*"), DiscordConfig.from(yaml).bot().roles().get("333333333333333333"));
        assertEquals("123456789012345678", DiscordConfig.from(yaml).bot().guildId());
    }

    @Test
    void comparesApiVersions() {
        assertEquals(0, ApiVersion.compare("1.2", "1.2"));
        assertTrue(ApiVersion.compare("1.10", "1.9") > 0);
        assertTrue(ApiVersion.compare("1.1", "1.2") < 0);
        assertTrue(ApiVersion.compare("2.0-beta", "1.9") > 0);
        assertTrue(ApiVersion.atLeast("1.2"), ApiVersion.running());
    }

    @Test
    void readsBotSettings() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("mode", "Bot");
        yaml.set("bot.token", "abc");
        yaml.set("bot.guild-id", "123456789012345678");
        yaml.set("bot.channels.staff-chat", "222222222222222222");
        yaml.set("bot.roles.333333333333333333", List.of("universaladmin.*"));
        yaml.set("bot.roles.not-an-id", List.of("*"));

        DiscordConfig config = DiscordConfig.from(yaml);

        assertEquals(DiscordConfig.Mode.BOT, config.mode());
        assertTrue(config.bot().configured());
        assertEquals("222222222222222222", config.bot().staffChat());
        assertEquals(Map.of("333333333333333333", List.of("universaladmin.*")), config.bot().roles());
        assertFalse(DiscordConfig.from(new YamlConfiguration()).bot().configured());
        assertEquals(DiscordConfig.Mode.WEBHOOK, DiscordConfig.from(new YamlConfiguration()).mode());
    }

    private static String line(BotCommands.Definition definition, Map<String, String> options) {
        BotCommands.Result result = BotCommands.commandLine(definition, options::get);
        assertNull(result.invalid());
        return result.commandLine();
    }

    private static String invalid(BotCommands.Definition definition, Map<String, String> options) {
        BotCommands.Result result = BotCommands.commandLine(definition, options::get);
        assertNull(result.commandLine());
        return result.invalid().messageKey();
    }
}
