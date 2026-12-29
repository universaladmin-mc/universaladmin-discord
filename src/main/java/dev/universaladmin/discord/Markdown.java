package dev.universaladmin.discord;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Text from the game for a Discord message: every character Discord reads
 * as formatting is escaped, so a player name or a report reason shows up
 * exactly as it was typed - also {@code [free ranks](https://...)}, which
 * would hide the address behind the words otherwise. Links stay clickable.
 */
final class Markdown {

    /** A link as such - without the characters that could end it and start formatting. */
    private static final Pattern LINK = Pattern.compile("https?://[^\\s\\[\\]<>()|`*\\\\]+");
    private static final String FORMATTING = "\\*_~`|[]<";
    /** Only formatting at the start of a line: headings, quotes, lists. */
    private static final String LINE_START = "#>-+";

    private Markdown() {
    }

    /** {@code text} escaped and, escaping included, at most {@code max} characters long. */
    static String text(String text, int max) {
        String escaped = escape(text);
        if (escaped.length() <= max) {
            return escaped;
        }
        int end = max - 1;
        if (Character.isHighSurrogate(escaped.charAt(end - 1))) {
            end--;
        }
        int backslashes = 0;
        while (backslashes < end && escaped.charAt(end - 1 - backslashes) == '\\') {
            backslashes++;
        }
        // Cut between a backslash and the character it escapes: the backslash goes too.
        return escaped.substring(0, end - backslashes % 2) + "…";
    }

    static String escape(String text) {
        StringBuilder out = new StringBuilder(text.length() + 16);
        Matcher links = LINK.matcher(text);
        int done = 0;
        while (links.find()) {
            escape(text, done, links.start(), out);
            out.append(links.group());
            done = links.end();
        }
        escape(text, done, text.length(), out);
        return out.toString();
    }

    private static void escape(String text, int from, int to, StringBuilder out) {
        for (int i = from; i < to; i++) {
            char c = text.charAt(i);
            if (FORMATTING.indexOf(c) >= 0 || (LINE_START.indexOf(c) >= 0 && startsLine(text, i))) {
                out.append('\\');
            }
            out.append(c);
        }
    }

    private static boolean startsLine(String text, int index) {
        for (int i = index - 1; i >= 0; i--) {
            char before = text.charAt(i);
            if (before == '\n') {
                return true;
            }
            if (!Character.isWhitespace(before)) {
                return false;
            }
        }
        return true;
    }
}
