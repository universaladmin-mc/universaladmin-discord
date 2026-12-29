package dev.universaladmin.discord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.universaladmin.action.ActionTarget;
import dev.universaladmin.action.Actor;
import dev.universaladmin.action.Source;
import dev.universaladmin.audit.AuditEvent;
import dev.universaladmin.audit.AuditEventType;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DiscordFormattingTest {

    private static final DiscordConfig.BotSettings NO_BOT =
            new DiscordConfig.BotSettings("", "", "", "", "", Map.of(), "");

    private static final DiscordConfig CONFIG = new DiscordConfig(DiscordConfig.Mode.WEBHOOK,
            "https://discord.com/api/webhooks/1/abc",
            new EventFilter(List.of("core:moderation.*", "core:reports.*"), List.of("core:moderation.notes.*")),
            false, "UniversalAdmin", "", "Test Server", NO_BOT);

    private final EmbedFormatter embeds = new EmbedFormatter(new Texts(new TestMessages(), true));

    @Test
    void filterMatchesIncludesMinusExcludes() {
        EventFilter filter = CONFIG.filter();

        assertTrue(filter.matches("core:moderation.ban"));
        assertTrue(filter.matches("core:reports.create"));
        assertFalse(filter.matches("core:moderation.notes.add"));
        assertFalse(filter.matches("core:worlds.time.set"));
    }

    @Test
    void globTreatsEverythingButTheStarLiterally() {
        assertTrue(EventFilter.glob("core:server.shutdown", "core:server.shutdown"));
        assertFalse(EventFilter.glob("core:server.shutdown", "core:serverXshutdown"));
        assertTrue(EventFilter.glob("*", "anything:at.all"));
    }

    @Test
    void payloadDisablesMentionsAndEscapesUserText() {
        AuditEvent event = AuditEvent.builder(AuditEventType.core("moderation.ban"), Actor.console(), Source.COMMAND,
                        "Banned Steve: \"@everyone\" spam\nline two")
                .target(ActionTarget.player(UUID.randomUUID(), "Steve"))
                .reason("@everyone spam")
                .build();

        String json = payload(embeds.embed(event, CONFIG));

        assertTrue(json.contains("\"allowed_mentions\":{\"parse\":[]}"));
        assertTrue(json.contains("\"title\":\"Ban\""));
        assertTrue(json.contains("\\\"@everyone\\\" spam\\nline two"));
        assertTrue(json.contains("\"name\":\"Target\",\"value\":\"Steve\""));
        assertTrue(json.contains("Test Server • core:moderation.ban"));
    }

    /** Player names and report reasons go to Discord as they are typed - also through the webhook. */
    @Test
    void textFromTheGameCannotFormatTheMessage() {
        AuditEvent event = AuditEvent.builder(AuditEventType.core("reports.create"), Actor.console(), Source.COMMAND,
                        "Reported x_Steve_x: [free ranks](https://evil.example)")
                .target(ActionTarget.player(UUID.randomUUID(), "x_Steve_x"))
                .build();

        EmbedFormatter.Embed embed = embeds.embed(event, CONFIG);

        assertTrue(embed.description().contains("\\[free ranks\\]"), embed.description());
        assertEquals("x\\_Steve\\_x", embed.fields().get(1).value());
    }

    /** Escaping doubles the length - Discord (and JDA, with an exception) refuses an embed over its limits. */
    @Test
    void staysWithinDiscordsLimits() {
        AuditEvent event = AuditEvent.builder(AuditEventType.core("moderation.ban"), Actor.console(), Source.COMMAND, "*".repeat(5000))
                .target(ActionTarget.player(UUID.randomUUID(), "_".repeat(300)))
                .reason("_".repeat(3000))
                .build();

        EmbedFormatter.Embed embed = embeds.embed(event, CONFIG);

        assertTrue(embed.characters() <= 6000, String.valueOf(embed.characters()));
        assertEquals(embed.description(), DiscordBot.toJda(embed).getDescription());
    }

    @Test
    void usesTheTranslatedAuditTextsOfUniversalAdmin() {
        TestMessages messages = new TestMessages()
                .with("en_US", "audit.entry.core.moderation-tempban.title", "Temp ban")
                .with("en_US", "audit.entry.core.moderation-tempban.text", "{0} banned {2} for {4}: {3}");
        EmbedFormatter translated = new EmbedFormatter(new Texts(messages, true));
        AuditEvent.Builder event = AuditEvent.builder(AuditEventType.core("moderation.tempban"), Actor.console(), Source.COMMAND,
                "Temp-banned Steve (summary)");

        assertEquals("Temp-banned Steve (summary)", translated.embed(event.build(), CONFIG).description(), "a value is missing");
        EmbedFormatter.Embed embed = translated.embed(
                event.metadata(Map.of("arg.0", "Steve", "arg.1", "grief_ing", "arg.2", "7d")).build(), CONFIG);

        assertEquals("Temp ban", embed.title());
        assertTrue(embed.description().endsWith(" banned Steve for 7d: grief\\_ing"), embed.description());
    }

    @Test
    void aFailedActionSaysSo() {
        AuditEvent event = AuditEvent.builder(AuditEventType.core("moderation.ban"), Actor.console(), Source.COMMAND, "Banned Steve")
                .success(false).build();

        assertEquals("Ban (failed)", embeds.embed(event, CONFIG).title());
    }

    @Test
    void unknownTypesGetAReadableFallbackTitle() {
        assertEquals("Worlds: time set", EmbedFormatter.fallbackTitle("core:worlds.time.set"));
        assertEquals("Tickets: close", EmbedFormatter.fallbackTitle("myext:tickets.close"));
    }

    @Test
    void jsonStringEscapesControlCharacters() {
        assertEquals("\"a\\\\b\\u0001\\t\"", Json.string("a\\b\u0001\t"));
    }

    @Test
    void onlyRealDiscordWebhookUrlsCountAsConfigured() {
        assertTrue(CONFIG.configured());
        assertFalse(withUrl("").configured());
        assertFalse(withUrl("http://discord.com/api/webhooks/1/abc").configured());
        assertFalse(withUrl("https://evil.example/api/webhooks/1/abc").configured());
        assertFalse(withUrl("https://discord.com.evil.example/api/webhooks/1").configured());
        assertTrue(withUrl("https://canary.discord.com/api/webhooks/1/abc").configured());
        assertTrue(withUrl("https://discord.com/api/v10/webhooks/1/a-B_c").configured());
        assertTrue(withUrl("https://discord.com/api/webhooks/1/abc?thread_id=5").configured());
        assertFalse(withUrl("https://discord.com/api/webhooks/1").configured(), "the second half of the URL is missing");
    }

    @Test
    void aWebhookThatIsGoneIsSaidSo() {
        assertEquals("discord.webhook-gone", DiscordModule.testResult(404));
        assertEquals("discord.test-unreachable", DiscordModule.testResult(WebhookClient.NOT_SENT));
        assertEquals("discord.test-failed", DiscordModule.testResult(400));
        assertEquals("discord.test-ok", DiscordModule.testResult(204));
    }

    private static String payload(EmbedFormatter.Embed embed) {
        return EmbedFormatter.WebhookMessage.payload(List.of(EmbedFormatter.message(embed, CONFIG)));
    }

    private static DiscordConfig withUrl(String url) {
        return new DiscordConfig(DiscordConfig.Mode.WEBHOOK, url, CONFIG.filter(), false, "UniversalAdmin", "", "Test Server", NO_BOT);
    }
}
