package org.ctc.sitegen.calendar;

import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CalendarDescriptionTest {

    @Test
    void givenPlainText_whenSanitizing_thenNewlinesBecomeBreaks() {
        // when / then
        assertThat(CalendarDescription.sanitize("a\nb")).isEqualTo("a<br>b");
    }

    @Test
    void givenCrlfPlainText_whenSanitizing_thenOneBreakPerLineEnd() {
        // when / then
        assertThat(CalendarDescription.sanitize("a\r\nb")).as("CRLF is one break, not two").isEqualTo("a<br>b");
    }

    @Test
    void givenAngleBracketedText_whenSanitizing_thenItStaysVisible() {
        // when
        String html = CalendarDescription.sanitize("Plain text <https://example.org/x> and mail <name@x.org>\nline2");

        // then
        assertThat(Jsoup.parseBodyFragment(html).text())
                .contains("Plain text <https://example.org/x> and mail <name@x.org>", "line2");
        assertThat(html).contains("<br>");
    }

    @Test
    void givenScriptAndJavascriptLink_whenSanitizing_thenBothAreNeutralised() {
        // when
        String script = CalendarDescription.sanitize("<script>alert(1)</script>ok");
        String link = CalendarDescription.sanitize("<a href=\"javascript:x\" onclick=\"y\">a</a>");

        // then
        assertThat(script).isEqualTo("ok");
        assertThat(link).doesNotContain("javascript:", "onclick", "href");
    }

    @Test
    void givenLink_whenSanitizing_thenItOpensSafelyInNewTab() {
        // when
        String html = CalendarDescription.sanitize("<a href=\"https://example.org\">b</a>");

        // then
        var link = Jsoup.parseBodyFragment(html).selectFirst("a[href=https://example.org]");
        assertThat(link).isNotNull();
        assertThat(link.attr("rel")).isEqualTo("noopener noreferrer");
        assertThat(link.attr("target")).isEqualTo("_blank");
    }

    @Test
    void givenHtmlWithNewlines_whenSanitizing_thenNoBreaksAreAdded() {
        // when
        String html = CalendarDescription.sanitize("<ul>\n<li>a</li>\n</ul>");

        // then
        assertThat(html).doesNotContain("<br>").contains("<li>a</li>");
    }

    @Test
    void givenUppercaseTags_whenSanitizing_thenTreatedAsHtml() {
        // when
        String html = CalendarDescription.sanitize("<P>First</P><B>bold</B>");

        // then
        assertThat(Jsoup.parseBodyFragment(html).select("p, b")).hasSize(2);
    }

    @Test
    void givenBlankOrEmptyMarkup_whenSanitizing_thenResultIsEmpty() {
        // when / then
        assertThat(CalendarDescription.sanitize(null)).isEmpty();
        assertThat(CalendarDescription.sanitize("  \n ")).isEmpty();
        assertThat(CalendarDescription.sanitize("<p> </p>")).isEmpty();
    }
}
