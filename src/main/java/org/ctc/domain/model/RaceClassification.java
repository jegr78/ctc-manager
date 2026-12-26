package org.ctc.domain.model;

import java.util.Collection;
import java.util.List;

/** Race-position classification; recorded positions and bonus-point inputs remain unchanged. */
public final class RaceClassification {
    private RaceClassification() { }

    public static boolean hasUniqueFinishingPositions(Collection<RaceResult> results) {
        var placed = results.stream().filter(r -> r.shownOutcome().isPlaced()).toList();
        return placed.stream().allMatch(r -> r.getPosition() >= 1 && r.getPosition() <= 12)
                && placed.stream().map(RaceResult::getPosition).distinct().count() == placed.size();
    }

    public static int position(RaceResult result) {
        var race = result.getRace();
        return position(result, race == null ? List.of(result) : race.getResults());
    }

    public static int position(RaceResult result, Collection<RaceResult> results) {
        if (removed(result) || !result.shownOutcome().isPlaced()) return 0;
        int removed = 0;
        for (var other : results) {
            if (removed(other) && sameRace(result, other) && other.getPosition() < result.getPosition()) removed++;
        }
        return result.getPosition() - removed;
    }

    /** A disqualified driver who keeps his race points also keeps his place, so nobody moves up. */
    private static boolean removed(RaceResult result) { return result.isDisqualified() && !result.scoresRacePoints(); }

    /** The finishing order; drivers without a position come last. */
    public static int order(int position) { return position > 0 ? position : Integer.MAX_VALUE; }

    private static boolean sameRace(RaceResult first, RaceResult second) {
        var race = first.getRace();
        var other = second.getRace();
        return race != null && (race == other || other != null && race.getId() != null && race.getId().equals(other.getId()));
    }
}
