package dev.universaladmin.discord;

import dev.universaladmin.core.UniversalAdmin;
import dev.universaladmin.core.UniversalAdminProvider;
import dev.universaladmin.localization.MessageBundles;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.yaml.snakeyaml.error.MarkedYAMLException;

/**
 * UniversalAdmin Discord: loads its config, then registers {@link DiscordModule}
 * with UniversalAdmin - which owns its command, permission and audit
 * subscription from then on. Needs UniversalAdmin 1.2 or newer (API 1.2:
 * running commands for a Discord member, the staff chat).
 */
public final class DiscordPlugin extends JavaPlugin {

    private static final String REQUIRED_API = "1.2";

    private volatile DiscordConfig config = DiscordConfig.from(new YamlConfiguration());
    private WebhookClient client;

    @Override
    public void onEnable() {
        Optional<UniversalAdmin> universalAdmin = UniversalAdminProvider.find();
        if (universalAdmin.isEmpty()) {
            getLogger().severe("UniversalAdmin is not running - UniversalAdminDiscord needs it and disables itself.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        if (!ApiVersion.atLeast(REQUIRED_API)) {
            getLogger().severe("UniversalAdminDiscord needs UniversalAdmin 1.2 or newer - please update it (/admin update), "
                    + "then restart the server.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        saveDefaultConfig();
        loadSettings();
        client = new WebhookClient(getLogger());
        MessageBundles.register(this, universalAdmin.get().messages(), "en_US", "de_DE");
        universalAdmin.get().extensions().register(this, new DiscordModule(() -> config, this::loadSettings, client));

        // UniversalAdmin 1.6+ checks this extension's own releases too; older ones lack the method.
        try {
            universalAdmin.get().extensions().updatesFrom(this, "universaladmin-mc/universaladmin-discord", "universaladmin-discord-");
        } catch (NoSuchMethodError olderUniversalAdmin) {
            // Updates come by hand, as before.
        }
    }

    @Override
    public void onDisable() {
        if (client != null) {
            client.close();
        }
    }

    /** Where and what. Never the message of a YAML error: it quotes the line, and that may be the one with the token. */
    static String mistake(Exception error) {
        if (error.getCause() instanceof MarkedYAMLException yaml && yaml.getProblemMark() != null) {
            return "line " + (yaml.getProblemMark().getLine() + 1) + ", column " + (yaml.getProblemMark().getColumn() + 1)
                    + ": " + yaml.getProblem();
        }
        return error instanceof IOException ? error.toString() : "it is not valid YAML";
    }

    /**
     * Reads {@code config.yml}. A file with a mistake in it changes nothing:
     * the bot must not go offline because of a missing quotation mark.
     *
     * @return whether the file could be read
     */
    private boolean loadSettings() {
        YamlConfiguration file = new YamlConfiguration();
        try {
            File source = new File(getDataFolder(), "config.yml");
            if (source.isFile()) {
                file.load(source);
            }
            try (Reader defaults = new InputStreamReader(getResource("config.yml"), StandardCharsets.UTF_8)) {
                file.setDefaults(YamlConfiguration.loadConfiguration(defaults));
            }
        } catch (IOException | InvalidConfigurationException e) {
            getLogger().severe("plugins/UniversalAdminDiscord/config.yml cannot be read - the settings from before stay in use. "
                    + "Correct this and run /admin discord reload: " + mistake(e));
            return false;
        }
        DiscordConfig.problems(file).forEach(problem -> getLogger().warning("config.yml: " + problem));
        config = DiscordConfig.from(file);
        return true;
    }
}
