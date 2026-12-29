package dev.universaladmin.discord;

import dev.universaladmin.action.Actor;
import dev.universaladmin.audit.AuditEvent;
import dev.universaladmin.chat.StaffChat;
import dev.universaladmin.command.RemoteCommands;
import dev.universaladmin.core.UniversalAdmin;
import dev.universaladmin.network.NetworkListener;
import dev.universaladmin.status.PlayerStatus;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.events.guild.GuildJoinEvent;
import net.dv8tion.jda.api.events.guild.GuildLeaveEvent;
import net.dv8tion.jda.api.events.guild.GuildReadyEvent;
import net.dv8tion.jda.api.events.session.ReadyEvent;
import net.dv8tion.jda.api.events.session.ShutdownEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.CommandData;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.messages.MessageRequest;
import org.bukkit.Bukkit;

/**
 * Bot mode: one Discord bot that
 * <ul>
 *   <li>posts admin actions to a log channel (same filter as the webhook),</li>
 *   <li>bridges the staff chat with a channel, both ways,</li>
 *   <li>offers slash commands ({@code /ban}, {@code /mute}, {@code /history},
 *       {@code /ua <any admin command>}, ...) that run as the Discord member,
 *       with the permissions their roles grant ({@link RolePermissions}),</li>
 *   <li>posts new reports with buttons and keeps those cards up to date
 *       ({@link ReportCards}).</li>
 * </ul>
 * This class holds the connection and what goes to Discord; what comes from
 * there is in {@link BotListener}. Everything the bot does in UniversalAdmin
 * goes through the normal command and action path ({@link RemoteCommands}),
 * so it is permission-checked and audited like in game. Mentions are switched
 * off for every message.
 *
 * <p>One instance is one connection with one configuration: a reload stops it
 * and starts a new one.
 */
final class DiscordBot {

    /** Shown in front of a Discord member's name in game and in the audit log. */
    static final String ACTOR_PREFIX = "Discord:";
    /** As long as a name can be everywhere UniversalAdmin stores who did something. */
    private static final int MAX_ACTOR_NAME = 64;
    static final String VIA = "Discord";

    private static final String REPORTS_TOPIC = "reports.created";
    private static final String STATE_STARTING = "discord.bot.state.starting";
    private static final String STATE_ONLINE = "discord.bot.state.online";
    private static final Duration FIRST_RETRY = Duration.ofSeconds(15);
    private static final Duration LONGEST_RETRY = Duration.ofMinutes(5);
    /** Long enough for the reply to the /ua discord reload that replaced this bot. */
    private static final Duration FAREWELL = Duration.ofSeconds(3);
    private static final Duration DISCONNECT_TIMEOUT = Duration.ofSeconds(3);

    private record State(String key, Object... args) {
    }

    private final UniversalAdmin universalAdmin;
    private final Logger logger;
    private final DiscordConfig config;
    private final Texts texts;
    private final EmbedFormatter embeds;
    private final BotChannels channels;
    private final ReportCards reports;
    private final ScheduledExecutorService timer;
    private final StaffChat.Listener staffChatListener = this::toDiscord;
    private final NetworkListener remoteReports;

    private volatile JDA jda;
    private volatile State state = new State(STATE_STARTING);
    private volatile boolean stopped;
    private boolean setUp;
    private String lastActivity;

    DiscordBot(UniversalAdmin universalAdmin, Logger logger, DiscordConfig config, Texts texts) {
        this.universalAdmin = universalAdmin;
        this.logger = logger;
        this.config = config;
        this.texts = texts;
        this.embeds = new EmbedFormatter(texts);
        this.channels = new BotChannels(() -> jda, logger);
        this.reports = new ReportCards(texts, config, channels);
        this.remoteReports = message -> reports.post(
                Long.parseLong(message.get("id", "0")), message.get("reporter", "?"), message.get("target", "?"),
                message.get("reason", ""), message.source());
        this.timer = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "UniversalAdminDiscord-bot");
            thread.setDaemon(true);
            return thread;
        });
    }

    // ---------------------------------------------------------------- connection

    /** Connects in the background; problems end up in the log and in {@link #state()}. */
    void start() {
        MessageRequest.setDefaultMentions(EnumSet.noneOf(Message.MentionType.class));
        timer.execute(() -> connect(1));
    }

    private void connect(int attempt) {
        if (stopped) {
            return;
        }
        ConnectProblem unusable = ConnectProblem.ofToken(config.bot().token());
        if (unusable != null) {
            failed(unusable, attempt);
            return;
        }
        try {
            JDA connecting = JDABuilder.createLight(config.bot().token(), intents(config.bot()))
                    .setEnableShutdownHook(false) // disabling the plugin ends the connection
                    .addEventListeners(new Connection(attempt), new BotListener(this, universalAdmin, config, texts, channels, reports))
                    .build();
            synchronized (this) {
                if (!stopped) {
                    jda = connecting;
                    return;
                }
            }
            connecting.shutdownNow(); // stopped while it was logging in
        } catch (RuntimeException | LinkageError e) {
            // The timer would swallow an error, e.g. of a library that does not fit, and the bot "connect" forever.
            failed(ConnectProblem.of(e), attempt);
        }
    }

    /** Reading messages is a right the bot needs only for the staff chat - without that channel it works without. */
    static Set<GatewayIntent> intents(DiscordConfig.BotSettings bot) {
        return bot.staffChat().isEmpty() ? EnumSet.noneOf(GatewayIntent.class)
                : EnumSet.of(GatewayIntent.GUILD_MESSAGES, GatewayIntent.MESSAGE_CONTENT);
    }

    private void failed(ConnectProblem problem, int attempt) {
        if (stopped) {
            return;
        }
        jda = null;
        state = new State(problem.stateKey());
        if (!problem.retry()) {
            logger.warning(problem.advice());
            return;
        }
        if (attempt == 1) {
            logger.warning(problem.advice() + " It keeps trying - see /admin discord status.");
        }
        schedule(() -> connect(attempt + 1), retryDelay(attempt));
    }

    /** 15 seconds, then twice as long each time, up to five minutes. */
    static Duration retryDelay(int attempt) {
        Duration delay = FIRST_RETRY.multipliedBy(1L << Math.min(attempt - 1, 10));
        return delay.compareTo(LONGEST_RETRY) < 0 ? delay : LONGEST_RETRY;
    }

    private void schedule(Runnable task, Duration delay) {
        try {
            timer.schedule(task, delay.toMillis(), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException alreadyStopped) {
            // Nothing left to do.
        }
    }

    /** What happens to the connection itself; JDA reconnects on its own as long as that can work. */
    private final class Connection extends ListenerAdapter {

        private final int attempt;
        private volatile boolean ready;
        private volatile boolean working;

        Connection(int attempt) {
            this.attempt = attempt;
        }

        @Override
        public void onReady(ReadyEvent event) {
            ready = true;
            Guild guild = event.getJDA().getGuildById(config.bot().guildId());
            if (guild != null) {
                joined(event.getJDA(), guild);
            } else {
                missing(event.getJDA());
            }
        }

        private void missing(JDA connected) {
            if (!stopped) {
                state = new State("discord.bot.state.not-in-guild", config.bot().guildId());
                logger.warning("The Discord bot is not a member of server " + config.bot().guildId() + " (bot.guild-id). Invite it with "
                        + inviteUrl(connected) + " - it starts as soon as it has joined.");
            }
        }

        /** Also when the server was not available at first because of a Discord outage. */
        @Override
        public void onGuildReady(GuildReadyEvent event) {
            joined(event.getJDA(), event.getGuild());
        }

        @Override
        public void onGuildJoin(GuildJoinEvent event) {
            joined(event.getJDA(), event.getGuild());
        }

        private void joined(JDA connected, Guild guild) {
            if (ready && !working && guild.getId().equals(config.bot().guildId())) {
                working = true;
                setUp(connected, guild);
            }
        }

        @Override
        public void onGuildLeave(GuildLeaveEvent event) {
            if (event.getGuild().getId().equals(config.bot().guildId())) {
                working = false;
                missing(event.getJDA());
            }
        }

        /** Only of a connection that was there: a login that fails is answered by {@link #connect}. */
        @Override
        public void onShutdown(ShutdownEvent event) {
            if (event.getJDA() == jda) {
                failed(ConnectProblem.of(event.getCloseCode()), ready ? 1 : attempt);
            }
        }
    }

    private String inviteUrl(JDA connected) {
        return connected.setRequiredScopes("applications.commands").getInviteUrl(
                Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_SEND_IN_THREADS, Permission.MESSAGE_EMBED_LINKS,
                Permission.MESSAGE_HISTORY, Permission.MESSAGE_ADD_REACTION) + "&guild_id=" + config.bot().guildId();
    }

    private synchronized void setUp(JDA connected, Guild guild) {
        if (stopped) {
            return;
        }
        state = new State(STATE_ONLINE, connected.getSelfUser().getName(), guild.getName());
        logger.info("Discord bot online as " + connected.getSelfUser().getName() + " on " + guild.getName() + ".");
        guild.updateCommands().addCommands(slashCommands()).queue(
                done -> { },
                error -> logger.warning("Could not register the slash commands: " + error.getMessage()
                        + " - invite the bot again with " + inviteUrl(connected)));
        channels.check(guild, config.bot());
        reports.findOpenCards();
        if (setUp) {
            return; // connected again
        }
        setUp = true;
        universalAdmin.services().get(StaffChat.class).ifPresent(chat -> chat.subscribe(staffChatListener));
        universalAdmin.network().subscribe(REPORTS_TOPIC, remoteReports);
        if (!config.bot().activity().isEmpty()) {
            timer.scheduleAtFixedRate(this::updateActivity, 0, 60, TimeUnit.SECONDS);
        }
    }

    /**
     * Switches the bot off for a new one. It ignores everything from now on,
     * but the connection stays for a moment: the reload may have come from
     * Discord, and the answer goes back through it.
     */
    void retire() {
        silence();
        schedule(this::disconnect, FAREWELL);
    }

    /** Switches the bot off with the plugin; what it is still sending gets a few seconds. */
    void stop() {
        silence();
        disconnect();
    }

    /** Whether nothing of it is left. */
    boolean gone() {
        return timer.isShutdown();
    }

    private synchronized void silence() {
        if (stopped) {
            return;
        }
        stopped = true;
        universalAdmin.services().get(StaffChat.class).ifPresent(chat -> chat.unsubscribe(staffChatListener));
        universalAdmin.network().unsubscribe(REPORTS_TOPIC, remoteReports);
    }

    private void disconnect() {
        JDA current = jda;
        jda = null;
        if (current != null) {
            current.shutdown();
            try {
                if (!current.awaitShutdown(DISCONNECT_TIMEOUT)) {
                    current.shutdownNow();
                }
            } catch (InterruptedException e) {
                current.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        timer.shutdownNow();
    }

    boolean stopped() {
        return stopped;
    }

    /** What the bot is doing right now - for {@code /admin discord status}. */
    String state() {
        State current = state;
        JDA connection = jda;
        if (current.key().equals(STATE_ONLINE) && (connection == null || connection.getStatus() != JDA.Status.CONNECTED)) {
            return texts.reply("discord.bot.state.reconnecting");
        }
        return texts.reply(current.key(), current.args());
    }

    // ---------------------------------------------------------------- UniversalAdmin -> Discord

    /**
     * Posts a test message to the log channel (or, without one, the staff chat
     * or reports channel); completes with whether Discord accepted it.
     */
    CompletableFuture<Boolean> sendTest(String sentBy) {
        MessageEmbed embed = toJda(embeds.testEmbed(config, sentBy));
        return channels.send(config.bot().anyChannel(), channel -> channel.sendMessageEmbeds(embed))
                .handle((message, error) -> message != null);
    }

    void onAudit(AuditEvent event) {
        if (stopped || jda == null) {
            return;
        }
        reports.onAudit(event);
        if (config.posts(event)) {
            channels.send(config.bot().logChannel(), channel -> channel.sendMessageEmbeds(toJda(embeds.embed(event, config))));
        }
    }

    static MessageEmbed toJda(EmbedFormatter.Embed embed) {
        EmbedBuilder builder = new EmbedBuilder()
                .setTitle(embed.title())
                .setDescription(embed.description())
                .setColor(embed.color())
                .setFooter(embed.footer())
                .setTimestamp(embed.timestamp());
        embed.fields().forEach(field -> builder.addField(field.name(), field.value(), field.inline()));
        return builder.build();
    }

    /** In game (or another server) -> Discord. Messages that came from Discord are not echoed back. */
    private void toDiscord(StaffChat.Message message) {
        if (!stopped && !VIA.equals(message.via())) {
            channels.send(config.bot().staffChat(), channel -> channel.sendMessage(staffLine(message)));
        }
    }

    static String staffLine(StaffChat.Message message) {
        String server = message.server() == null ? "" : "**[" + Markdown.text(message.server(), 100) + "]** ";
        String via = message.via() == null ? "" : "*[" + Markdown.text(message.via(), 100) + "]* ";
        String head = server + via + "**" + Markdown.text(message.sender(), 200) + "**: ";
        return head + Markdown.text(message.text(), Message.MAX_CONTENT_LENGTH - head.length());
    }

    // ---------------------------------------------------------------- Discord -> UniversalAdmin

    /**
     * The UniversalAdmin actor for a Discord member - with what their roles
     * allow. Members choose their name on a server themselves, so the audit
     * log also gets the one that is unique in Discord.
     */
    Actor actor(Member member) {
        List<String> roles = member.getRoles().stream().map(Role::getId).toList();
        return Actor.remote(ACTOR_PREFIX + actorName(member.getEffectiveName(), member.getUser().getName()),
                new RolePermissions(config.bot().roles()).forRoles(roles));
    }

    /** The unique name stays whole, a long shown one is cut. */
    static String actorName(String shownName, String uniqueName) {
        if (shownName.equalsIgnoreCase(uniqueName)) {
            return shownName;
        }
        String unique = " (" + uniqueName + ")";
        int room = MAX_ACTOR_NAME - ACTOR_PREFIX.length() - unique.length();
        if (shownName.length() <= room) {
            return shownName + unique;
        }
        int end = Character.isHighSurrogate(shownName.charAt(room - 2)) ? room - 2 : room - 1;
        return shownName.substring(0, end) + "\u2026" + unique;
    }

    /** Runs {@code /admin <commandLine>} as {@code member}; the replies become the answer to their command or button. */
    void run(Member member, String commandLine, InteractionHook hook) {
        ReplyCollector collector = new ReplyCollector(timer, text -> hook.editOriginal(text).queue(null, error -> { }),
                texts.get("discord.bot.no-reply")).start();
        universalAdmin.services().get(RemoteCommands.class).ifPresentOrElse(
                commands -> commands.run(actor(member), commandLine, collector),
                () -> hook.editOriginal(texts.get("discord.bot.unavailable")).queue(null, error -> { }));
    }

    // ---------------------------------------------------------------- helpers

    /** Vanished staff are not counted - the number would give them away. */
    private void updateActivity() {
        universalAdmin.scheduler().supplyOnMainThread(() -> Bukkit.getOnlinePlayers().size()
                - universalAdmin.services().get(PlayerStatus.class).map(PlayerStatus::vanishedOnline).orElse(0)).thenAccept(online -> {
            JDA current = jda;
            String activity = EmbedFormatter.limit(
                    config.bot().activity().replace("{online}", String.valueOf(Math.max(0, online))), Activity.MAX_ACTIVITY_NAME_LENGTH);
            if (current != null && !stopped && !activity.equals(lastActivity)) {
                current.getPresence().setActivity(Activity.customStatus(activity));
                lastActivity = activity;
            }
        });
    }

    private List<CommandData> slashCommands() {
        List<CommandData> commands = new ArrayList<>();
        for (BotCommands.Definition definition : BotCommands.ALL) {
            SlashCommandData command = Commands.slash(definition.name(),
                    EmbedFormatter.limit(texts.get(BotCommands.descriptionKey(definition)), CommandData.MAX_DESCRIPTION_LENGTH));
            for (BotCommands.Option option : BotCommands.ordered(definition)) {
                command.addOptions(new OptionData(OptionType.STRING, option.name(),
                        EmbedFormatter.limit(texts.get(BotCommands.optionDescriptionKey(option)), OptionData.MAX_DESCRIPTION_LENGTH),
                        option.required(), option.autocomplete()));
            }
            commands.add(command);
        }
        return commands;
    }
}
