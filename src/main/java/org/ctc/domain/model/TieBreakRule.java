package org.ctc.domain.model;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/** Awards a tied pairing to the side whose driver wins the first leg that has driver results. */
public final class TieBreakRule {
    private TieBreakRule() { }

    public enum Side { HOME, AWAY }

    public record Decision(Side side, Race race) { }

    /** Start time, then matchday, because undated playoff legs carry their number in the matchday's sort index. */
    public static final Comparator<Race> LEG_ORDER = Comparator
            .comparing(Race::getDateTime, Comparator.nullsLast(Comparator.<Instant>naturalOrder()))
            .thenComparingInt(race -> race.getMatchday() == null ? 0 : race.getMatchday().getSortIndex())
            .thenComparing(Race::getId, Comparator.nullsLast(Comparator.<UUID>naturalOrder()));

    public static Optional<Decision> decide(List<Race> legs, Predicate<RaceResult> scoresForHome) {
        return ordered(legs).stream()
                .filter(leg -> !leg.getResults().isEmpty())
                .findFirst()
                .flatMap(leg -> leg.getResults().stream()
                        .filter(result -> !result.isDisqualified() && result.shownOutcome().isPlaced())
                        .min(Comparator.comparingInt(result -> RaceClassification.position(result, leg.getResults())))
                        .map(winner -> new Decision(scoresForHome.test(winner) ? Side.HOME : Side.AWAY, leg)));
    }

    /** The legs with results that start first; several when start times are equal or missing, because no time orders them. */
    public static List<Race> possibleDecidingLegs(List<Race> legs) {
        var scored = ordered(legs).stream().filter(leg -> !leg.getResults().isEmpty()).toList();
        return scored.stream().filter(leg -> Objects.equals(leg.getDateTime(), scored.getFirst().getDateTime())).toList();
    }

    /** The legs of one pairing in the order every page and service numbers them. */
    public static List<Race> ordered(List<Race> legs) {
        return legs.stream().sorted(LEG_ORDER).toList();
    }

    /** 1-based position of {@code leg} in leg order. */
    public static int legNumber(List<Race> legs, Race leg) {
        return ordered(legs).indexOf(leg) + 1;
    }
}
