package org.ctc.sitegen.calendar;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.safety.Safelist;

import java.util.regex.Pattern;

/** Turns a feed description into safe HTML. */
public final class CalendarDescription {

    // Only known HTML tag names count as markup, so plain-text "<https://...>" or "<name@host>" stays visible.
    private static final Pattern HTML_TAG = Pattern.compile("(?i)</?(a|b|br|p|i|u|s|ul|ol|li|strong|em|span|div|font"
            + "|h[1-6]|hr|pre|code|blockquote|sub|sup|small|table|tr|td|th|img|script|style|iframe)(?=[\\s/>])[^>]*>");
    private static final Pattern NEWLINE = Pattern.compile("\\r?\\n");
    private static final Safelist DESCRIPTION = Safelist.basic().addTags("u")
            .removeEnforcedAttribute("a", "rel")
            .addEnforcedAttribute("a", "rel", "noopener noreferrer")
            .addEnforcedAttribute("a", "target", "_blank");

    private CalendarDescription() {
    }

    /** Returns the description as safe HTML, or an empty string when nothing visible remains. */
    public static String sanitize(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String html = HTML_TAG.matcher(text).find() ? text
                : NEWLINE.matcher(text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")).replaceAll("<br>");
        String clean = Jsoup.clean(html, "", DESCRIPTION, new Document.OutputSettings().prettyPrint(false));
        return Jsoup.parseBodyFragment(clean).text().isBlank() ? "" : clean;
    }
}
