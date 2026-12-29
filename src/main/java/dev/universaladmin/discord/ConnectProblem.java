package dev.universaladmin.discord;

import java.util.regex.Pattern;
import net.dv8tion.jda.api.exceptions.InvalidTokenException;
import net.dv8tion.jda.api.requests.CloseCode;

/**
 * Why the bot is not connected, in words an admin can act on.
 *
 * @param stateKey what {@code /admin discord status} says
 * @param advice   the sentence for the console
 * @param retry    whether trying again later can help - a wrong token stays wrong
 */
record ConnectProblem(String stateKey, String advice, boolean retry) {

    private static final String PORTAL = "in the Discord Developer Portal (https://discord.com/developers/applications, "
            + "your application, Bot)";

    private static final ConnectProblem TOKEN = new ConnectProblem("discord.bot.state.invalid-token",
            "Discord does not accept bot.token. Press \"Reset Token\" " + PORTAL
                    + ", put the new token into plugins/UniversalAdminDiscord/config.yml and run /admin discord reload.", false);
    private static final ConnectProblem INTENT = new ConnectProblem("discord.bot.state.missing-intent",
            "The bot is not allowed to read messages, which the staff chat needs. Switch on \"Message Content Intent\" " + PORTAL
                    + " and run /admin discord reload - or leave bot.channels.staff-chat empty.", false);

    private static final Pattern TOKEN_CHARACTERS = Pattern.compile("[A-Za-z0-9._-]+");

    /**
     * What is wrong with {@code token} before it is even tried, {@code null}
     * if nothing. JDA must never see one with a blank or an invisible
     * character in it: its error message quotes the token, and with some
     * characters it does not return at all.
     */
    static ConnectProblem ofToken(String token) {
        return TOKEN_CHARACTERS.matcher(token).matches() ? null : TOKEN;
    }

    /** What went wrong while logging in. */
    static ConnectProblem of(Throwable error) {
        if (error instanceof InvalidTokenException) {
            return TOKEN;
        }
        String advice = "The Discord bot could not connect (" + error.toString().lines().findFirst().orElse("") + ").";
        return error instanceof LinkageError
                ? new ConnectProblem("discord.bot.state.broken", advice + " The Discord library (JDA) does not work here - another plugin "
                        + "or a damaged file in the server's libraries folder may be the reason.", false)
                : unreachable(advice);
    }

    /** Why Discord ended the connection for good; {@code null} if it did not say. */
    static ConnectProblem of(CloseCode code) {
        return switch (code) {
            case null -> unreachable("The Discord bot lost its connection.");
            case AUTHENTICATION_FAILED -> TOKEN;
            case DISALLOWED_INTENTS, INVALID_INTENTS -> INTENT;
            default -> unreachable("Discord ended the bot's connection: " + code.getMeaning());
        };
    }

    private static ConnectProblem unreachable(String advice) {
        return new ConnectProblem("discord.bot.state.unreachable", advice, true);
    }
}
