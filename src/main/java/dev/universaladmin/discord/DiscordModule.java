package dev.universaladmin.discord;

import dev.universaladmin.audit.AuditEvent;
import dev.universaladmin.command.BaseAdminCommand;
import dev.universaladmin.command.CommandInvocation;
import dev.universaladmin.core.UniversalAdmin;
import dev.universaladmin.localization.MessageKey;
import dev.universaladmin.module.GuiIcon;
import dev.universaladmin.module.Module;
import dev.universaladmin.module.ModuleContext;
import dev.universaladmin.module.ModuleDescriptor;
import dev.universaladmin.module.ModuleId;
import dev.universaladmin.permission.PermissionDefault;
import dev.universaladmin.permission.PermissionDefinition;
import dev.universaladmin.permission.PermissionNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Posts UniversalAdmin's admin actions to Discord - through a webhook, or
 * (bot mode) through {@link DiscordBot}, which also bridges the staff chat,
 * offers slash commands and report buttons - plus {@code /admin discord
 * <status|test|reload>}. Everything is registered through the
 * {@link ModuleContext}, so disabling the plugin removes it again.
 */
final class DiscordModule implements Module {

    static final ModuleId ID = ModuleId.of("discord", "webhook");
    static final PermissionNode MANAGE = PermissionNode.of("universaladmin.discord.manage");

    private static final ModuleDescriptor DESCRIPTOR = ModuleDescriptor.builder(ID, "Discord")
            .description("Posts admin actions to Discord; as a bot also staff chat, slash commands and report buttons.")
            .icon(new GuiIcon("bell", "Discord"))
            .build();

    private final Supplier<DiscordConfig> config;
    private final BooleanSupplier reload;
    private final WebhookClient client;
    /** Bots a reload replaced, as long as they still say goodbye. */
    private final List<DiscordBot> retired = new ArrayList<>();
    private UniversalAdmin universalAdmin;
    private Logger logger;
    private Texts texts;
    private EmbedFormatter embeds;
    private volatile DiscordBot bot;

    /** @param reload reads the config file again; {@code false} if that did not work and the old settings stay */
    DiscordModule(Supplier<DiscordConfig> config, BooleanSupplier reload, WebhookClient client) {
        this.config = config;
        this.reload = reload;
        this.client = client;
    }

    @Override
    public ModuleDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public void onEnable(ModuleContext context) {
        universalAdmin = context.platform();
        logger = context.logger();
        texts = new Texts(universalAdmin.messages(), ApiVersion.atLeast("1.9"));
        embeds = new EmbedFormatter(texts);
        context.registerPermission(new PermissionDefinition(MANAGE, "Test and reload the Discord integration", PermissionDefault.OP));
        context.subscribeAudit(this::onAudit);
        context.registerCommand(new DiscordCommand());
        context.resources().closeable(this::stopBots);
        applyMode();
    }

    /** Starts or stops the bot to match the configuration, and says what is missing. */
    private synchronized void applyMode() {
        retired.removeIf(DiscordBot::gone);
        if (bot != null) {
            bot.retire();
            retired.add(bot);
            bot = null;
        }
        client.forgetProblems();
        DiscordConfig current = config.get();
        if (current.mode() == DiscordConfig.Mode.BOT) {
            if (!current.bot().configured()) {
                logger.warning("mode is \"bot\", but bot.token or bot.guild-id is missing in plugins/UniversalAdminDiscord/config.yml "
                        + "- see https://universaladmin-mc.github.io/UniversalAdmin/extensions/discord/, then /admin discord reload.");
                return;
            }
            bot = new DiscordBot(universalAdmin, logger, current, texts);
            bot.start();
        } else if (!current.configured()) {
            logger.warning("No valid webhook-url in plugins/UniversalAdminDiscord/config.yml yet - nothing is posted "
                    + "until one is set (then run /admin discord reload).");
        }
    }

    private synchronized void stopBots() {
        retired.forEach(DiscordBot::stop);
        retired.clear();
        if (bot != null) {
            bot.stop();
            bot = null;
        }
    }

    private void onAudit(AuditEvent event) {
        DiscordConfig current = config.get();
        if (current.mode() == DiscordConfig.Mode.BOT) {
            DiscordBot running = bot;
            if (running != null) {
                running.onAudit(event);
            }
            return;
        }
        if (current.configured() && current.posts(event)) {
            client.send(current.webhookUrl(), EmbedFormatter.message(embeds.embed(event, current), current));
        }
    }

    /** The message for what became of a test message. */
    static String testResult(int status) {
        return switch (status) {
            case 401, 403, 404 -> "discord.webhook-gone";
            case WebhookClient.NOT_SENT -> "discord.test-unreachable";
            default -> status >= 200 && status < 300 ? "discord.test-ok" : "discord.test-failed";
        };
    }

    /** {@code /admin discord <status|test|reload>}. */
    final class DiscordCommand extends BaseAdminCommand {

        DiscordCommand() {
            super("discord", MANAGE, MessageKey.of("discord.command.usage"), MessageKey.of("discord.command.description"));
        }

        @Override
        public void execute(CommandInvocation invocation) {
            String sub = invocation.arg(0).map(arg -> arg.toLowerCase(Locale.ROOT)).orElse("status");
            DiscordConfig current = config.get();
            switch (sub) {
                case "reload" -> reload(invocation);
                case "test" -> {
                    if (current.mode() == DiscordConfig.Mode.BOT) {
                        testBot(invocation, current);
                    } else {
                        testWebhook(invocation, current);
                    }
                }
                default -> status(invocation, current);
            }
        }

        private void reload(CommandInvocation invocation) {
            if (!reload.getAsBoolean()) {
                invocation.reply("discord.reload-failed");
                return;
            }
            applyMode();
            DiscordConfig reloaded = config.get();
            invocation.reply(reloaded.mode() == DiscordConfig.Mode.BOT
                    ? (reloaded.bot().configured() ? "discord.reloaded-bot" : "discord.bot-not-configured")
                    : (reloaded.configured() ? "discord.reloaded" : "discord.not-configured"));
        }

        private void testBot(CommandInvocation invocation, DiscordConfig current) {
            DiscordBot running = bot;
            if (running == null) {
                invocation.reply("discord.bot-not-configured");
                return;
            }
            if (current.bot().anyChannel().isEmpty()) {
                invocation.reply("discord.test-no-channel");
                return;
            }
            invocation.reply("discord.test-sending");
            String state = running.state(); // here, in the language of whoever asked
            running.sendTest(invocation.actor().displayName())
                    .thenAccept(ok -> invocation.reply(ok ? "discord.test-ok" : "discord.test-bot-failed", state));
        }

        private void testWebhook(CommandInvocation invocation, DiscordConfig current) {
            if (!current.configured()) {
                invocation.reply("discord.not-configured");
                return;
            }
            invocation.reply("discord.test-sending");
            client.forgetProblems();
            client.send(current.webhookUrl(), EmbedFormatter.message(embeds.testEmbed(current, invocation.actor().displayName()), current))
                    .thenAccept(status -> invocation.reply(testResult(status), String.valueOf(status)));
        }

        private void status(CommandInvocation invocation, DiscordConfig current) {
            if (current.mode() == DiscordConfig.Mode.BOT) {
                DiscordBot running = bot;
                invocation.reply(running == null ? "discord.bot-not-configured" : "discord.status-bot",
                        running == null ? "" : running.state());
            } else {
                invocation.reply(!current.configured() ? "discord.not-configured"
                                : client.refused(current.webhookUrl()) ? "discord.webhook-gone" : "discord.status-on",
                        String.join(", ", current.events()));
            }
        }

        @Override
        public List<String> complete(CommandInvocation invocation) {
            return invocation.argCount() <= 1 ? List.of("status", "test", "reload") : List.of();
        }
    }
}
