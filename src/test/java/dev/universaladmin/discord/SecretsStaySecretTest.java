package dev.universaladmin.discord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** Server logs get posted in public when somebody asks for help - neither the token nor the webhook may be in them. */
class SecretsStaySecretTest {

    private static final String MADE_UP = "MADEUPmadeupMADEUPmadeup00.Made0U.not-a_real-token-only-for-this-test";

    @Test
    void aTokenWithACharacterThatCannotBeInOneIsNeverTried() {
        assertNull(ConnectProblem.ofToken(MADE_UP));
        for (String token : List.of("Bot " + MADE_UP, MADE_UP + "\n" + MADE_UP, "\u201c" + MADE_UP, MADE_UP + "\u200b", "\u00fc")) {
            ConnectProblem problem = ConnectProblem.ofToken(token);
            assertNotNull(problem);
            assertFalse(problem.advice().contains("MADEUP"), problem.advice());
            assertFalse(problem.retry(), "it stays wrong");
        }
    }

    @Test
    void aMistakeInTheConfigIsNamedWithoutTheLineItIsIn() {
        String config = "bot:\n  token: \"" + MADE_UP + "\"\"\n  guild-id: \"1\"\n";
        InvalidConfigurationException error = assertThrows(InvalidConfigurationException.class,
                () -> new YamlConfiguration().loadFromString(config));

        String mistake = DiscordPlugin.mistake(error);

        assertFalse(mistake.contains(MADE_UP.substring(MADE_UP.length() - 10)), mistake);
        assertFalse(mistake.contains(MADE_UP.substring(0, 10)), mistake);
        assertEquals("line 2, column ", mistake.substring(0, 15));
    }
}
