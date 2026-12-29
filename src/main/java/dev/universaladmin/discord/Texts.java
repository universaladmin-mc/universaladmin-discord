package dev.universaladmin.discord;

import dev.universaladmin.localization.ComponentMessages;
import dev.universaladmin.localization.LocaleScope;
import dev.universaladmin.localization.MessageKey;
import dev.universaladmin.localization.MessageService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/**
 * The texts for Discord: plain, and always in the server's language. What
 * goes to a channel is read by everybody - since UniversalAdmin 1.10 a text
 * would otherwise come out in the game language of whoever caused it, and
 * the same channel would switch between languages.
 */
final class Texts {

    private final MessageService messages;
    private final boolean languagePerPlayer;

    /** @param languagePerPlayer whether the running UniversalAdmin has {@link LocaleScope} (API 1.9) */
    Texts(MessageService messages, boolean languagePerPlayer) {
        this.messages = messages;
        this.languagePerPlayer = languagePerPlayer;
    }

    /** {@code key} as plain text in the server's language. */
    String get(String key, Object... args) {
        MessageKey message = MessageKey.of(key);
        return plain(languagePerPlayer ? LocaleScope.call(null, () -> messages.get(message, args)) : messages.get(message, args));
    }

    /** {@code key} in the language of the command that is running - for a reply in game. */
    String reply(String key, Object... args) {
        return plain(messages.get(MessageKey.of(key), args));
    }

    /** Whether UniversalAdmin (or the server owner) has a text for {@code key}. */
    boolean has(String key) {
        MessageKey message = MessageKey.of(key);
        return languagePerPlayer ? LocaleScope.call(null, () -> messages.has(message)) : messages.has(message);
    }

    /** The unformatted template of {@code key}, to see which values it needs. */
    String template(String key) {
        MessageKey message = MessageKey.of(key);
        return languagePerPlayer ? LocaleScope.call(null, () -> messages.get(message)) : messages.get(message);
    }

    /** Values are escaped for the game's text format, and server owners may have added colours - neither belongs in Discord. */
    private static String plain(String resolved) {
        Component rendered = ComponentMessages.render(resolved);
        return PlainTextComponentSerializer.plainText().serialize(rendered);
    }
}
