package org.ctc.domain.model;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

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
        return isNumbered(race) && number > 0 ? name(number) : null;
    }

    /** The label per race id; the only race of a pairing is missing from the map. */
    public static Map<UUID, String> labels(List<Race> races) {
        var labels = new HashMap<UUID, String>();
        for (var race : races) {
            String label = label(race);
            if (label != null) labels.put(race.getId(), label);
        }
        return labels;
    }

    public static String name(int number) {
        return "Race " + number;
    }

    public static boolean isNumbered(Race race) {
        return count(race) > 1;
    }

    public static boolean isNumbered(PlayoffMatchup matchup) {
        return count(matchup) > 1;
    }

    /** The races of the pairing, planned ones included, so the first has its number before the second is added. */
    public static int count(Race race) {
        if (race.getMatch() != null) return count(race.getMatch());
        return race.getPlayoffMatchup() == null ? 1 : count(race.getPlayoffMatchup());
    }

    private static int count(PlayoffMatchup matchup) {
        return Math.max(matchup.getRaces().size(), matchup.getRound().getBestOfLegs());
    }

    /** An imported playoff match follows its matchup, because the phase does not know the races of the round. */
    private static int count(Match match) {
        int planned = match.getRaces().stream().map(Race::getPlayoffMatchup).filter(Objects::nonNull).findFirst()
                .map(RaceNumbering::count)
                .orElseGet(() -> match.isBye() ? 1 : match.getMatchday().getPhase().getLegs());
        return Math.max(match.getRaces().size(), planned);
    }

    private static List<Race> legs(Race race) {
        if (race.getPlayoffMatchup() != null) return race.getPlayoffMatchup().getRaces();
        return race.getMatch() != null ? race.getMatch().getRaces() : List.of(race);
    }
}
