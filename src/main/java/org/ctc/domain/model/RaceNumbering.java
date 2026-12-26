package org.ctc.domain.model;

import java.util.List;

/** Names the races of a pairing "Race 1" and "Race 2" when it has several; the only race of a pairing has no number. */
public final class RaceNumbering {

    private RaceNumbering() {
    }

    /** "Race 2", or null for the only race of a pairing. */
    public static String label(Race race) {
        return label(race, TieBreakRule.legNumber(legs(race), race));
    }

    /** Like {@link #label(Race)} where the caller already knows the number. */
    public static String label(Race race, int number) {
        return isNumbered(race) && number > 0 ? "Race " + number : null;
    }

    public static boolean isNumbered(Race race) {
        return race.getPlayoffMatchup() != null ? isNumbered(race.getPlayoffMatchup())
                : race.getMatch() != null && isNumbered(race.getMatch());
    }

    /** The planned races count too, so the first race has its number before the second is added. */
    public static boolean isNumbered(Match match) {
        return match.getRaces().size() > 1 || !match.isBye() && match.getMatchday().getPhase().getLegs() > 1;
    }

    public static boolean isNumbered(PlayoffMatchup matchup) {
        return Math.max(matchup.getRaces().size(), matchup.getRound().getBestOfLegs()) > 1;
    }

    private static List<Race> legs(Race race) {
        if (race.getPlayoffMatchup() != null) return race.getPlayoffMatchup().getRaces();
        return race.getMatch() != null ? race.getMatch().getRaces() : List.of(race);
    }
}
