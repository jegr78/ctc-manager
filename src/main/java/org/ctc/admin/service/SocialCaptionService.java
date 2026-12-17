package org.ctc.admin.service;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/** Proposed English post texts for manual social media posts; the admin edits them before posting. */
@Service
public class SocialCaptionService {

    /** X allows 280 characters and Bluesky 300; counting the link in full keeps the text within both. */
    static final int SHORT_LIMIT = 280;
    private static final String SHORT_TAGS = "#CTC #GT7 #SimRacing";
    private static final String LONG_TAGS = "#CTC #GT7 #GranTurismo7 #SimRacing #Esports";

    /** One pairing: full and short team names and the formatted start, or null without one. */
    public record Pairing(String home, String homeShort, String away, String awayShort, String start) {
    }

    /** Texts for X and Bluesky, for Facebook and YouTube Community, and for Instagram. */
    public record SocialCaptions(String shortText, String longText, String instagramText) {
    }

    public SocialCaptions announcement(String seasonTitle, String matchdayLabel, List<Pairing> pairings, String link) {
        var shortPairs = pairings.stream().map(p -> p.homeShort() + " vs " + p.awayShort()).toList();
        String shortText = fitted(matchdayLabel + " pairings are set: ", shortPairs, link);
        var lines = pairings.stream()
                .map(p -> p.home() + " vs " + p.away() + (p.start() == null ? "" : " · " + p.start()))
                .toList();
        String head = seasonTitle + " · " + matchdayLabel + " pairings";
        return new SocialCaptions(shortText,
                longText(head, lines, link == null ? null : "Full schedule: " + link),
                longText(head, lines, link == null ? null : "Full schedule: link in bio"));
    }

    private static String fitted(String lead, List<String> items, String link) {
        String tail = (link == null ? "" : "\n" + link) + "\n" + SHORT_TAGS;
        for (int shown = items.size(); shown > 0; shown--) {
            int rest = items.size() - shown;
            String text = lead + String.join(", ", items.subList(0, shown)) + (rest == 0 ? "" : " and " + rest + " more") + tail;
            if (text.length() <= SHORT_LIMIT) return text;
        }
        return within(lead.strip(), tail);
    }

    private static String within(String lead, String tail) {
        if (lead.length() + tail.length() <= SHORT_LIMIT) return lead + tail;
        String linkOnly = tail.substring(0, tail.lastIndexOf('\n'));
        String end = linkOnly.length() < SHORT_LIMIT / 2 ? tail : linkOnly;
        int room = SHORT_LIMIT - end.length() - 1;
        return room <= 0 ? end.strip() : lead.substring(0, Math.min(lead.length(), room)).strip() + "…" + end;
    }

    private static String longText(String head, List<String> lines, String linkLine) {
        var parts = new ArrayList<String>();
        parts.add(head);
        parts.add(String.join("\n", lines));
        if (linkLine != null) parts.add(linkLine);
        parts.add(LONG_TAGS);
        return String.join("\n\n", parts);
    }
}
