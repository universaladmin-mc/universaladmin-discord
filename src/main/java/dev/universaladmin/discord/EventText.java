package dev.universaladmin.discord;

import dev.universaladmin.audit.AuditEvent;
import dev.universaladmin.localization.MessageService;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An audit event in the server's language, from the same texts the audit
 * log uses in game: {@code audit.entry.<namespace>.<action-with-dashes>}
 * with a {@code .title} and a {@code .text}. The sentence gets the staff
 * member as <code>{0}</code>, the target as <code>{1}</code> and the values
 * stored with the event ({@code arg.0}, ...) from <code>{2}</code> on.
 * UniversalAdmin 1.8 and older have neither - then there is only the English
 * summary.
 */
final class EventText {

    private static final String ARG_PREFIX = "arg.";
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\d+)");
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_.\\-]+");

    private EventText() {
    }

    static Optional<String> title(Texts texts, AuditEvent event) {
        String key = base(event) + ".title";
        return texts.has(key) ? Optional.of(texts.get(key)) : Optional.empty();
    }

    /** The translated sentence; empty if there is none or the event lacks a value it needs. */
    static Optional<String> sentence(Texts texts, AuditEvent event) {
        String key = base(event) + ".text";
        if (!texts.has(key)) {
            return Optional.empty();
        }
        List<Object> args = new ArrayList<>();
        args.add(event.actor().displayName());
        args.add(event.target() == null ? null : event.target().displayName());
        for (int i = 0; event.metadata().containsKey(ARG_PREFIX + i); i++) {
            args.add(arg(texts, String.valueOf(event.metadata().get(ARG_PREFIX + i))));
        }
        return fits(texts.template(key), args) ? Optional.of(texts.get(key, args.toArray())) : Optional.empty();
    }

    /** One of the values stored with the event, if it has it (UniversalAdmin 1.9 and newer). */
    static Optional<String> value(AuditEvent event, int index) {
        Object value = event.metadata().get(ARG_PREFIX + index);
        return value == null ? Optional.empty() : Optional.of(String.valueOf(value));
    }

    private static String base(AuditEvent event) {
        return "audit.entry." + event.type().toString().replace('.', '-').replace(':', '.');
    }

    private static boolean fits(String template, List<Object> args) {
        Matcher matcher = PLACEHOLDER.matcher(template);
        while (matcher.find()) {
            int index = Integer.parseInt(matcher.group(1));
            if (index >= args.size() || args.get(index) == null) {
                return false;
            }
        }
        return true;
    }

    /** {@code lang:<key>} is a name from the game itself, {@code text:<key>} a text from the language files. */
    private static Object arg(Texts texts, String value) {
        boolean game = value.regionMatches(true, 0, "lang:", 0, 5);
        boolean text = value.regionMatches(true, 0, "text:", 0, 5);
        if ((!game && !text) || !KEY.matcher(value.substring(5)).matches()) {
            return value;
        }
        String key = value.substring(5);
        if (game) {
            return MessageService.markup("<lang:" + key + ">");
        }
        return texts.has(key) ? MessageService.markup(texts.template(key)) : value;
    }
}
