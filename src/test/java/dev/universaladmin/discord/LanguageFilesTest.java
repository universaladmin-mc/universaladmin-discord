package dev.universaladmin.discord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.universaladmin.localization.LocaleScope;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class LanguageFilesTest {

    @Test
    void bothLanguagesHaveTheSameTextsWithTheSameValues() {
        Map<String, String> english = TestMessages.bundled("en_US");
        Map<String, String> german = TestMessages.bundled("de_DE");

        assertEquals(english.keySet(), german.keySet());
        english.forEach((key, text) -> {
            assertEquals(placeholders(text), placeholders(german.get(key)), key);
            // A single apostrophe would swallow the value behind it.
            assertFalse(MessageFormat.format(text, "a", "b").contains("{"), key);
            assertFalse(MessageFormat.format(german.get(key), "a", "b").contains("{"), key);
        });
    }

    @Test
    void everyTextTheCodeNamesExists() throws IOException {
        Set<String> known = TestMessages.bundled("en_US").keySet();
        Pattern key = Pattern.compile("\"(discord\\.[a-z.-]+[a-z])\"");
        Set<String> missing = new TreeSet<>();
        try (Stream<Path> sources = Files.walk(Path.of("src/main/java"))) {
            for (Path source : sources.filter(path -> path.toString().endsWith(".java")).toList()) {
                Matcher matcher = key.matcher(Files.readString(source));
                while (matcher.find()) {
                    if (!known.contains(matcher.group(1))) {
                        missing.add(matcher.group(1));
                    }
                }
            }
        }
        for (BotCommands.Definition definition : BotCommands.ALL) {
            assertTrue(known.contains(BotCommands.descriptionKey(definition)), definition.name());
            definition.options().forEach(option -> assertTrue(known.contains(BotCommands.optionDescriptionKey(option)), option.name()));
        }
        missing.remove("discord.com"); // the address
        assertEquals(Set.of(), missing);
    }

    @Test
    void aChannelKeepsTheLanguageOfTheServer() {
        Texts texts = new Texts(new TestMessages(), true);

        // A player with a German game caused it; the channel stays English.
        LocaleScope.run("de_DE", () -> {
            assertEquals("Reason", texts.get("discord.embed.reason"));
            assertEquals("verbindet sich...", texts.reply("discord.bot.state.starting"));
        });
    }

    @Test
    void valuesAreNotShownWithTheEscapesOfTheGamesTextFormat() {
        Texts texts = new Texts(new TestMessages(), true);

        assertEquals("Being handled by Discord:<red>Nick", texts.get("discord.bot.report.claimed", "Discord:<red>Nick"));
    }

    private static Set<String> placeholders(String text) {
        Set<String> result = new TreeSet<>();
        Matcher matcher = Pattern.compile("\\{\\d+}").matcher(text);
        while (matcher.find()) {
            result.add(matcher.group());
        }
        return result;
    }
}
