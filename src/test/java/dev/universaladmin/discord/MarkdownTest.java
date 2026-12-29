package dev.universaladmin.discord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class MarkdownTest {

    @Test
    void namesAndReasonsStayAsTyped() {
        assertEquals("\\_\\_xX\\_Pro\\_Xx\\_\\_", Markdown.escape("__xX_Pro_Xx__"));
        assertEquals("\\*\\*bold\\*\\* \\~\\~no\\~\\~ \\|\\|spoiler\\|\\| \\`code\\`", Markdown.escape("**bold** ~~no~~ ||spoiler|| `code`"));
        assertEquals("a \\\\ b", Markdown.escape("a \\ b"));
    }

    @Test
    void aLinkCannotHideItsAddress() {
        String escaped = Markdown.escape("[free ranks](https://evil.example/a_b)");

        assertEquals("\\[free ranks\\](https://evil.example/a_b)", escaped);
        // Two of them glued together: the first address must not swallow the second link.
        assertTrue(Markdown.escape("https://a.example/[x](https://b.example)").contains("\\[x\\]"));
        assertTrue(Markdown.escape("<@123> <t:0:R>").startsWith("\\<@123"));
    }

    @Test
    void headingsAndQuotesOnlyCountAtTheStartOfALine() {
        assertEquals("\\# big\n\\> quote\n  \\- item", Markdown.escape("# big\n> quote\n  - item"));
        assertEquals("report #5 - a > b", Markdown.escape("report #5 - a > b"));
    }

    @Test
    void theLimitCountsTheBackslashesAndNeverCutsAnEscapeInHalf() {
        for (int max = 5; max < 12; max++) {
            String cut = Markdown.text("*".repeat(50), max);
            assertTrue(cut.length() <= max, cut);
            assertTrue(cut.endsWith("*…"), cut);
        }
        String emoji = Markdown.text("😀".repeat(10), 6);
        assertFalse(Character.isHighSurrogate(emoji.charAt(emoji.length() - 2)));
        assertEquals("short", Markdown.text("short", 5));
    }
}
