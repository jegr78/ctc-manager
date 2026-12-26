package org.ctc.racecast;

import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.ctc.dataimport.DriverMatchingService;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.live.LiveScoreService;
import org.ctc.live.LiveTelemetryMemory;
import org.ctc.racecast.api.LiveState;
import org.ctc.racecast.api.WidgetValue;
import org.ctc.racecast.api.WidgetValues;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Answers racecast's live calls from the shared live state; keeps telemetry in memory and never saves to the database. */
@Service
@RequiredArgsConstructor
public class RacecastLiveService {

    public static final String LIVE_SCORE = "live-score";
    public static final String LIVE_SCORE_TITLE = "Live score";
    static final long VIEW_SECONDS = 8;
    static final int LABEL_MAX = 40;
    private static final Set<String> WITHOUT_SENDER = Set.of("no_sender", "dc", "no_data", "est", "retired");
    private static final String RED_FLAG = "red_flag";

    private final RacecastEventService events;
    private final DriverMatchingService driverMatching;
    private final RacecastQualifyingMemory qualifying;
    private final LiveTelemetryMemory telemetry;
    private final LiveScoreService liveScore;
    private final Clock clock;

    @Transactional(readOnly = true)
    public WidgetValues live(LiveState state) {
        return live(state, clock.instant());
    }

    /**
     * Answers the live score at {@code now}. A pairing with several legs switches every {@link #VIEW_SECONDS}
     * seconds between the named leg and the match total; both keep the pairing's team order and stay provisional
     * while a leg they include is unsaved.
     */
    @Transactional(readOnly = true)
    public WidgetValues live(LiveState state, Instant now) {
        validate(state);
        var pairing = events.pairing(state.ref()).orElseThrow(UnknownReferenceException::new);
        var leg = pairing.legs().stream().filter(race -> race.getId().toString().equals(state.race())).findFirst()
                .orElseThrow(UnknownReferenceException::new);
        boolean qualifyingMode = "qualifying".equals(state.mode());
        var matched = matchDrivers(state.entries(), !qualifyingMode);
        if (qualifyingMode) {
            var order = new HashMap<UUID, Integer>();
            matched.forEach((row, driver) -> order.putIfAbsent(driver.getId(), row.pos()));
            if (!order.isEmpty()) qualifying.remember(pairing.reference().value(), leg.getId(), order);
        } else if (leg.getResults().isEmpty()) {
            rememberTelemetry(leg.getId(), matched, state.fastest());
        }
        var board = liveScore.board(pairing.reference()).orElseThrow(UnknownReferenceException::new);
        var shown = board.legs().stream().filter(view -> view.raceId().equals(leg.getId())).findFirst()
                .orElseThrow(UnknownReferenceException::new);
        String view = raceView(leg, pairing.legs().indexOf(leg) + 1);
        if (pairing.legs().size() == 1) {
            return new WidgetValues(1, Map.of(LIVE_SCORE, score(pairing, view, shown.legPoints(), !shown.saved())));
        }
        if (Math.floorMod(now.getEpochSecond() / VIEW_SECONDS, 2) == 0) {
            return new WidgetValues(1, Map.of(LIVE_SCORE,
                    score(pairing, view, shown.legPoints(), !shown.saved())));
        }
        return new WidgetValues(1, Map.of(LIVE_SCORE, score(pairing, " · Total", board.total(), !board.allSaved())));
    }

    private void rememberTelemetry(UUID raceId, Map<LiveState.Row, Driver> matched, LiveState.Lap fastest) {
        if (matched.isEmpty()) return;
        var positions = new HashMap<UUID, Integer>();
        var withoutSender = new HashSet<UUID>();
        matched.forEach((row, driver) -> {
            if (withoutSender(row)) withoutSender.add(driver.getId());
            else if (placed(racePosition(row))) positions.put(driver.getId(), racePosition(row));
        });
        var fastestEntry = fastest == null ? null : fastest.entry();
        var fastestDriver = fastestEntry == null ? null : matched.entrySet().stream()
                .filter(entry -> fastestEntry.equals(entry.getKey().entry())).map(entry -> entry.getValue().getId())
                .findFirst().orElse(null);
        telemetry.remember(raceId, positions, withoutSender, fastestEntry != null, fastestDriver);
    }

    /** Racecast's {@code pos} of a red flag row without {@code game_pos} is only its estimate, so it places nobody. */
    private static Integer racePosition(LiveState.Row row) {
        if (row.gamePos() != null) return row.gamePos();
        return heldByRedFlag(row) ? null : row.pos();
    }

    private static boolean heldByRedFlag(LiveState.Row row) {
        return row.gamePos() == null && RED_FLAG.equals(row.status());
    }

    private static boolean withoutSender(LiveState.Row row) {
        return row.status() != null && WITHOUT_SENDER.contains(row.status());
    }

    private static boolean placed(Integer position) {
        return position != null && position >= 1;
    }

    /** The widget value before any live call: the first view with zero points. */
    public static WidgetValue sample(RacecastEventService.Pairing pairing) {
        return score(pairing, raceView(pairing.legs().getFirst(), 1), new int[]{0, 0}, false);
    }

    private static String raceView(Race leg, int number) {
        String label = RaceNumbering.label(leg, number);
        return label == null ? "" : " · " + label;
    }

    private static WidgetValue score(RacecastEventService.Pairing pairing, String view, int[] points, boolean provisional) {
        return new WidgetValue(provisional ? Boolean.TRUE : null, List.of(
                new WidgetValue.ScoreValue(RacecastText.limit(pairing.first().shortName() + view, LABEL_MAX), Integer.toString(points[0])),
                new WidgetValue.ScoreValue(RacecastText.limit(pairing.second().shortName() + view, LABEL_MAX), Integer.toString(points[1]))));
    }

    /**
     * Matches placed rows and, in race mode, rows without sender and red flag rows without game position, which keep
     * the driver's last position; the best placed row of a driver wins.
     */
    private Map<LiveState.Row, Driver> matchDrivers(List<LiveState.Row> rows, boolean raceMode) {
        Function<LiveState.Row, Integer> position = raceMode ? RacecastLiveService::racePosition : LiveState.Row::pos;
        var matched = new LinkedHashMap<LiveState.Row, Driver>();
        var seen = new HashSet<UUID>();
        var classified = rows.stream().filter(Objects::nonNull)
                .filter(row -> placed(position.apply(row)) || raceMode && (withoutSender(row) || heldByRedFlag(row)))
                .sorted(Comparator.comparing(row -> placed(position.apply(row)) ? position.apply(row) : null,
                        Comparator.nullsLast(Comparator.<Integer>naturalOrder())))
                .toList();
        var drivers = driverMatching.findExactDrivers(classified.stream().map(LiveState.Row::driver)
                .filter(Objects::nonNull).toList());
        classified.forEach(row -> Optional.ofNullable(row.driver()).map(drivers::get)
                        .filter(driver -> seen.add(driver.getId()))
                        .ifPresent(driver -> matched.put(row, driver)));
        return matched;
    }

    private static void validate(LiveState state) {
        if (state.v() == null || state.v() != 1) throw new InvalidRacecastRequestException("v must be 1");
        if (!"race".equals(state.mode()) && !"qualifying".equals(state.mode()))
            throw new InvalidRacecastRequestException("mode must be race or qualifying");
        if (state.entries() == null) throw new InvalidRacecastRequestException("entries is required");
        if (state.entries().size() > RacecastResultService.MAX_ENTRIES)
            throw new InvalidRacecastRequestException("entries must hold at most " + RacecastResultService.MAX_ENTRIES + " rows");
        var fastest = state.fastest() == null ? null : state.fastest().entry();
        if (!RacecastResultService.fits(fastest) || state.entries().stream()
                .anyMatch(row -> row != null && !(RacecastResultService.fits(row.driver()) && RacecastResultService.fits(row.entry()))))
            throw new InvalidRacecastRequestException(
                    "driver and entry must hold at most " + RacecastResultService.FIELD_MAX + " characters");
        if (state.ref() == null || state.race() == null) throw new InvalidRacecastRequestException("ref and race are required");
    }
}
