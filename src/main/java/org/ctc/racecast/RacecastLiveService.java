package org.ctc.racecast;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.ctc.dataimport.DriverMatchingService;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.service.ScoringService;
import org.ctc.racecast.api.LiveState;
import org.ctc.racecast.api.WidgetValue;
import org.ctc.racecast.api.WidgetValues;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Answers racecast's live calls with the provisional leg score; reads only and never saves. */
@Service
@RequiredArgsConstructor
public class RacecastLiveService {

    public static final String LIVE_SCORE = "live-score";
    public static final String LIVE_SCORE_TITLE = "Live score";
    static final long VIEW_SECONDS = 8;
    static final int LABEL_MAX = 40;

    private final RacecastEventService events;
    private final DriverMatchingService driverMatching;
    private final ScoringService scoring;
    private final RaceLineupRepository raceLineups;
    private final RacecastQualifyingMemory qualifying;
    private final Clock clock;

    @Transactional(readOnly = true)
    public WidgetValues live(LiveState state) {
        return live(state, clock.instant());
    }

    /**
     * Answers the live score at {@code now}. A pairing with several legs switches every {@link #VIEW_SECONDS}
     * seconds between the current leg and the match total; both keep the pairing's team order.
     */
    @Transactional(readOnly = true)
    public WidgetValues live(LiveState state, Instant now) {
        validate(state);
        var pairing = events.pairing(state.ref()).orElseThrow(UnknownReferenceException::new);
        var leg = pairing.legs().stream().filter(race -> race.getId().toString().equals(state.race())).findFirst()
                .orElseThrow(UnknownReferenceException::new);
        var matched = matchDrivers(state.entries());
        boolean qualifyingMode = "qualifying".equals(state.mode());
        if (qualifyingMode) {
            var order = new HashMap<UUID, Integer>();
            matched.forEach((row, driver) -> order.putIfAbsent(driver.getId(), row.pos()));
            qualifying.remember(pairing.reference().value(), leg.getId(), order);
        }
        var grid = qualifyingMode ? Map.<UUID, Integer>of() : qualifying.positions(pairing.reference().value(), leg.getId());
        var fastestEntry = qualifyingMode || state.fastest() == null ? null : state.fastest().entry();
        var provisional = new ArrayList<RaceResult>();
        matched.forEach((row, driver) -> provisional.add(new RaceResult(leg, driver,
                qualifyingMode ? 0 : row.pos(),
                qualifyingMode ? row.pos() : grid.getOrDefault(driver.getId(), 0),
                fastestEntry != null && fastestEntry.equals(row.entry()))));
        var first = pairing.first().id();
        var second = pairing.second().id();
        var current = scoring.provisionalLegTotals(leg, first, second, provisional);
        if (pairing.legs().size() == 1) {
            return new WidgetValues(1, Map.of(LIVE_SCORE, score(pairing, "", current)));
        }
        if (Math.floorMod(now.getEpochSecond() / VIEW_SECONDS, 2) == 0) {
            int number = pairing.legs().indexOf(leg) + 1;
            return new WidgetValues(1, Map.of(LIVE_SCORE, score(pairing, " · Leg " + number, current)));
        }
        var others = pairing.legs().stream().filter(other -> !other.getId().equals(leg.getId())).toList();
        var lineups = others.stream().collect(Collectors.toMap(Race::getId, other -> lineupsOf(other.getId())));
        var stored = scoring.legTotals(others, first, lineups);
        int[] total = stored == null ? current : new int[]{stored[0] + current[0], stored[1] + current[1]};
        return new WidgetValues(1, Map.of(LIVE_SCORE, score(pairing, " · Total", total)));
    }

    /** The widget value before any live call: the first view with zero points. */
    public static WidgetValue sample(RacecastEventService.Pairing pairing) {
        return score(pairing, pairing.legs().size() == 1 ? "" : " · Leg 1", new int[]{0, 0});
    }

    private static WidgetValue score(RacecastEventService.Pairing pairing, String view, int[] points) {
        return new WidgetValue(null, List.of(
                new WidgetValue.ScoreValue(RacecastText.limit(pairing.first().shortName() + view, LABEL_MAX), Integer.toString(points[0])),
                new WidgetValue.ScoreValue(RacecastText.limit(pairing.second().shortName() + view, LABEL_MAX), Integer.toString(points[1]))));
    }

    private Map<UUID, RaceLineup> lineupsOf(UUID raceId) {
        return raceLineups.findByRaceId(raceId).stream()
                .collect(Collectors.toMap(lineup -> lineup.getDriver().getId(), Function.identity(), (a, b) -> a));
    }

    private Map<LiveState.Row, Driver> matchDrivers(List<LiveState.Row> rows) {
        var matched = new LinkedHashMap<LiveState.Row, Driver>();
        var seen = new HashSet<UUID>();
        var classified = rows.stream().filter(Objects::nonNull).filter(row -> row.pos() != null && row.pos() >= 1)
                .sorted(Comparator.comparing(LiveState.Row::pos)).toList();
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
