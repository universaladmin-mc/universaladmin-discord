package dev.universaladmin.discord;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.requests.RestAction;

/**
 * The channels from the config - text channels, announcement channels or
 * threads - and sending something there without ever failing into the caller:
 * a deleted channel or a missing right is logged once per channel, not with
 * every message.
 */
final class BotChannels {

    private final Supplier<JDA> jda;
    private final Logger logger;
    private final Set<String> warned = ConcurrentHashMap.newKeySet();

    BotChannels(Supplier<JDA> jda, Logger logger) {
        this.jda = jda;
        this.logger = logger;
    }

    Optional<GuildMessageChannel> find(String id) {
        JDA current = jda.get();
        if (current == null || id == null || id.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(current.getChannelById(GuildMessageChannel.class, id));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /**
     * Runs what {@code action} makes of the channel; the future fails if
     * Discord refused it, and stays empty-handed ({@code null}) without a
     * channel.
     */
    <T> CompletableFuture<T> send(String channelId, Function<GuildMessageChannel, RestAction<T>> action) {
        Optional<GuildMessageChannel> channel = find(channelId);
        if (channel.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        CompletableFuture<T> result;
        try {
            result = action.apply(channel.get()).submit();
        } catch (RuntimeException e) {
            // JDA checks the rights and the text before it sends anything.
            result = CompletableFuture.failedFuture(e);
        }
        return result.whenComplete((done, error) -> {
            if (error != null) {
                warn(channelId, channel.get().getName(), error);
            }
        });
    }

    private void warn(String channelId, String name, Throwable error) {
        if (warned.add(channelId)) {
            logger.warning("Discord refused something from the bot in #" + name + ": " + error.getMessage()
                    + " - check the bot's permissions in that channel. (Shown once.)");
        }
    }

    /** Checks the configured channels once, so that a missing right shows up now and not with the first ban. */
    void check(Guild guild, DiscordConfig.BotSettings bot) {
        for (String problem : problems(guild, bot)) {
            logger.warning(problem);
        }
    }

    private List<String> problems(Guild guild, DiscordConfig.BotSettings bot) {
        List<String> problems = new ArrayList<>();
        problem(guild, "log", bot.logChannel(), EnumSet.of(Permission.MESSAGE_EMBED_LINKS), problems);
        problem(guild, "staff-chat", bot.staffChat(), EnumSet.of(Permission.MESSAGE_ADD_REACTION, Permission.MESSAGE_HISTORY), problems);
        problem(guild, "reports", bot.reports(), EnumSet.of(Permission.MESSAGE_EMBED_LINKS, Permission.MESSAGE_HISTORY), problems);
        return problems;
    }

    private void problem(Guild guild, String setting, String id, EnumSet<Permission> needed, List<String> problems) {
        if (id.isBlank()) {
            return;
        }
        Optional<GuildMessageChannel> channel = find(id);
        if (channel.isEmpty()) {
            problems.add("bot.channels." + setting + ": there is no channel " + id + " the bot can see - check the id, and that "
                    + "the bot may view the channel. Nothing is posted there.");
            return;
        }
        if (!channel.get().canTalk()) {
            needed.add(channel.get().getType().isThread() ? Permission.MESSAGE_SEND_IN_THREADS : Permission.MESSAGE_SEND);
        }
        needed.removeIf(permission -> guild.getSelfMember().hasPermission(channel.get(), permission));
        if (!needed.isEmpty()) {
            problems.add("The bot is missing rights in #" + channel.get().getName() + " (bot.channels." + setting + "): "
                    + needed.stream().map(Permission::getName).collect(Collectors.joining(", ")) + ".");
        }
    }
}
