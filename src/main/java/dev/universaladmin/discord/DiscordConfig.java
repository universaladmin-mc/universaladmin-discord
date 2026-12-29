package dev.universaladmin.discord;

import dev.universaladmin.audit.AuditEvent;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * The extension's own {@code config.yml}, parsed once per (re)load.
 *
 * @param webhookUrl empty when not configured - nothing is sent then
 * @param bot        the bot settings; used when {@code mode: bot}
 */
record DiscordConfig(
        Mode mode,
        String webhookUrl,
        EventFilter filter,
        boolean includeFailures,
        String username,
        String avatarUrl,
        String serverName,
        BotSettings bot) {

    /** With or without an API version, as Discord's clients and other tools write it. */
    private static final Pattern WEBHOOK_PATH = Pattern.compile("/api(/v\\d+)?/webhooks/\\d+/[\\w-]+/?");
    private static final Pattern ID = Pattern.compile("\\d{5,25}");

    enum Mode {
        /** One-way: admin actions through a webhook URL. */
        WEBHOOK,
        /** A Discord bot: admin actions, two-way staff chat, slash commands, report buttons. */
        BOT
    }

    /**
     * @param guildId      the Discord server the bot works in
     * @param logChannel   where admin actions are posted; empty for none
     * @param staffChat    the channel bridged with the staff chat; empty for none
     * @param reports      where new reports appear with buttons; empty for none
     * @param roles        Discord role id -> UniversalAdmin permission patterns
     * @param activity     shown under the bot's name, {@code {online}} = players online; empty for none
     */
    record BotSettings(String token, String guildId, String logChannel, String staffChat, String reports,
            Map<String, List<String>> roles, String activity) {

        BotSettings {
            roles = Map.copyOf(roles);
        }

        /** A token and a numeric server id - the minimum to start. */
        boolean configured() {
            return !token.isBlank() && ID.matcher(guildId).matches();
        }

        /** Where a test message goes; empty if no channel is set at all. */
        String anyChannel() {
            return !logChannel.isEmpty() ? logChannel : !staffChat.isEmpty() ? staffChat : reports;
        }
    }

    static DiscordConfig from(FileConfiguration config) {
        String mode = config.getString("mode", "webhook").trim().toLowerCase(Locale.ROOT);
        return new DiscordConfig(
                mode.equals("bot") ? Mode.BOT : Mode.WEBHOOK,
                config.getString("webhook-url", "").trim(),
                new EventFilter(config.getStringList("events"), config.getStringList("exclude")),
                config.getBoolean("include-failures", false),
                config.getString("username", "UniversalAdmin"),
                config.getString("avatar-url", "").trim(),
                config.getString("server-name", "Minecraft Server"),
                bot(config.getConfigurationSection("bot")));
    }

    private static BotSettings bot(ConfigurationSection section) {
        if (section == null) {
            return new BotSettings("", "", "", "", "", Map.of(), "");
        }
        Map<String, List<String>> roles = new LinkedHashMap<>();
        ConfigurationSection roleSection = section.getConfigurationSection("roles");
        if (roleSection != null) {
            for (String roleId : roleSection.getKeys(false)) {
                if (ID.matcher(roleId).matches()) {
                    roles.put(roleId, permissions(roleSection, roleId));
                }
            }
        }
        return new BotSettings(
                section.getString("token", "").trim(),
                section.getString("guild-id", "").trim(),
                section.getString("channels.log", "").trim(),
                section.getString("channels.staff-chat", "").trim(),
                section.getString("channels.reports", "").trim(),
                roles,
                section.getString("activity", "").trim());
    }

    /** The permissions of a role - usually a list, but a single one may stand there without. */
    private static List<String> permissions(ConfigurationSection roles, String roleId) {
        return roles.isString(roleId) ? List.of(roles.getString(roleId, "")) : List.copyOf(roles.getStringList(roleId));
    }

    /** What is set but cannot work - as sentences for the console. Empty settings are not a problem, they switch something off. */
    static List<String> problems(FileConfiguration config) {
        List<String> problems = new ArrayList<>();
        String mode = config.getString("mode", "webhook").trim();
        if (!mode.equalsIgnoreCase("webhook") && !mode.equalsIgnoreCase("bot")) {
            problems.add("mode is \"" + mode + "\" - only \"webhook\" and \"bot\" exist, webhook is used.");
        }
        if (!mode.equalsIgnoreCase("bot")) {
            return problems;
        }
        for (String path : List.of("bot.guild-id", "bot.channels.log", "bot.channels.staff-chat", "bot.channels.reports")) {
            String id = config.getString(path, "").trim();
            if (!id.isEmpty() && !ID.matcher(id).matches()) {
                problems.add(path + " is \"" + id + "\" - an id is a long number, see \"Copy ... ID\" in Discord's Developer Mode.");
            }
        }
        ConfigurationSection roles = config.getConfigurationSection("bot.roles");
        for (String roleId : roles == null ? List.<String>of() : List.copyOf(roles.getKeys(false))) {
            if (!ID.matcher(roleId).matches()) {
                problems.add("bot.roles has \"" + roleId + "\" - a role is given by its id (a long number), not by its name. It is ignored.");
            } else if (permissions(roles, roleId).stream().allMatch(String::isBlank)) {
                problems.add("bot.roles has role " + roleId + " without any permission - its members can do nothing.");
            }
        }
        return problems;
    }

    /** A webhook URL that actually points at Discord - anything else is refused rather than posted to. */
    boolean configured() {
        if (webhookUrl.isEmpty()) {
            return false;
        }
        try {
            URI uri = URI.create(webhookUrl);
            String host = uri.getHost() == null ? "" : uri.getHost();
            return "https".equals(uri.getScheme())
                    && (host.equals("discord.com") || host.equals("discordapp.com") || host.endsWith(".discord.com"))
                    && uri.getPath() != null && WEBHOOK_PATH.matcher(uri.getPath()).matches();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Whether {@code event} is one to post. */
    boolean posts(AuditEvent event) {
        return (event.success() || includeFailures) && filter.matches(event.type().toString());
    }

    List<String> events() {
        return filter.include();
    }
}
