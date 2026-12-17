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

    /** Who won a played pairing; a tie-break win names the side that won it. */
    public enum Outcome { HOME, AWAY, DRAW }

    /**
     * One played pairing with its official scores. {@code walkover} marks a forfeit and {@code tieBreak} a level
     * score the race-winner tie-break decided.
     */
    public record Result(String home, String homeShort, String away, String awayShort, int homeScore, int awayScore,
                         Outcome outcome, boolean walkover, boolean tieBreak) {
        String shortLine() {
            String note = walkover ? " (w/o)" : tieBreak ? " (TB: " + (outcome == Outcome.AWAY ? awayShort : homeShort) + ")" : "";
            return homeShort + " " + homeScore + ":" + awayScore + " " + awayShort + note;
        }

        String longLine() {
            String note = walkover ? " (walkover)" : tieBreak ? " (tie-break: " + (outcome == Outcome.AWAY ? away : home) + ")" : "";
            return home + " " + homeScore + " : " + awayScore + " " + away + note;
        }
    }

    /** One standings row: full and short team name, points and the win, draw and loss record. */
    public record Standing(String name, String shortName, int points, int wins, int draws, int losses) {
    }

    /** One ranked team: full and short name. */
    public record Ranked(String name, String shortName) {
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

    public SocialCaptions matchdayResults(String seasonTitle, String matchdayLabel, List<Result> results, String link) {
        String shortText = fitted(matchdayLabel + " results: ", results.stream().map(Result::shortLine).toList(), link);
        var lines = results.stream().map(Result::longLine).toList();
        String head = seasonTitle + " · " + matchdayLabel + " results";
        return new SocialCaptions(shortText,
                longText(head, lines, link == null ? null : "All results: " + link),
                longText(head, lines, link == null ? null : "All results: link in bio"));
    }

    public SocialCaptions matchResult(String seasonTitle, String matchdayLabel, Result result, String link) {
        String shortText = fitted(headline(result) + " in " + matchdayLabel, List.of(), link);
        String head = seasonTitle + " · " + matchdayLabel;
        var lines = List.of(result.longLine());
        return new SocialCaptions(shortText,
                longText(head, lines, link == null ? null : "All results: " + link),
                longText(head, lines, link == null ? null : "All results: link in bio"));
    }

    public SocialCaptions standings(String seasonTitle, List<Standing> table, String link) {
        var shortRows = new ArrayList<String>();
        var lines = new ArrayList<String>();
        for (int i = 0; i < table.size(); i++) {
            var row = table.get(i);
            shortRows.add((i + 1) + ". " + row.shortName() + " " + row.points());
            lines.add((i + 1) + ". " + row.name() + " · " + row.points() + " pts (" + row.wins() + "-" + row.draws() + "-" + row.losses() + ")");
        }
        String head = seasonTitle + " · Standings";
        return new SocialCaptions(fitted(seasonTitle + " standings: ", shortRows, link),
                longText(head, lines, link == null ? null : "Full table: " + link),
                longText(head, lines, link == null ? null : "Full table: link in bio"));
    }

    public SocialCaptions powerRankings(String title, String subtitle, List<Ranked> ranking) {
        String head = subtitle == null || subtitle.isBlank() ? title : title + " · " + subtitle.strip();
        var shortRows = new ArrayList<String>();
        var lines = new ArrayList<String>();
        for (int i = 0; i < ranking.size(); i++) {
            shortRows.add((i + 1) + ". " + ranking.get(i).shortName());
            lines.add((i + 1) + ". " + ranking.get(i).name());
        }
        String longText = longText(head, lines, null);
        return new SocialCaptions(fitted(head + ": ", shortRows, null), longText, longText);
    }

    private static String headline(Result r) {
        String winner = r.outcome() == Outcome.AWAY ? r.awayShort() : r.homeShort();
        String loser = r.outcome() == Outcome.AWAY ? r.homeShort() : r.awayShort();
        String score = r.outcome() == Outcome.AWAY ? r.awayScore() + ":" + r.homeScore() : r.homeScore() + ":" + r.awayScore();
        if (r.walkover()) return winner + " win against " + loser + " by walkover";
        if (r.outcome() == Outcome.DRAW) return r.homeShort() + " and " + r.awayShort() + " draw " + score;
        return winner + " beat " + loser + " " + score + (r.tieBreak() ? " on tie-break" : "");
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
