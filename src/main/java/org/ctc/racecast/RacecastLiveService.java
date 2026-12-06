package org.ctc.racecast;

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
import lombok.RequiredArgsConstructor;
import org.ctc.dataimport.DriverMatchingService;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.service.ScoringService;
import org.ctc.racecast.api.LiveState;
import org.ctc.racecast.api.WidgetValue;
import org.ctc.racecast.api.WidgetValues;
import org.ctc.racecast.web.UnknownReferenceException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Answers racecast's live calls with the provisional leg score; reads only and never saves. */
@Service
@RequiredArgsConstructor
public class RacecastLiveService {

    public static final String LEG_SCORE = "leg-score";
    static final int LABEL_MAX = 40;

    private final RacecastEventService events;
    private final DriverMatchingService driverMatching;
    private final ScoringService scoring;
    private final RacecastQualifyingMemory qualifying;

    @Transactional(readOnly = true)
    public WidgetValues live(LiveState state) {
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
        var totals = scoring.provisionalLegTotals(leg, provisional);
        return new WidgetValues(1, Map.of(LEG_SCORE, legScore(leg, totals[0], totals[1])));
    }

    /** The leg-score value with the leg's own home and away team. */
    public static WidgetValue legScore(Race leg, int home, int away) {
        return new WidgetValue(true, List.of(
                new WidgetValue.ScoreValue(RacecastText.limit(leg.getHomeTeam().getShortName(), LABEL_MAX), Integer.toString(home)),
                new WidgetValue.ScoreValue(RacecastText.limit(leg.getAwayTeam().getShortName(), LABEL_MAX), Integer.toString(away))));
    }

    private Map<LiveState.Row, Driver> matchDrivers(List<LiveState.Row> rows) {
        var matched = new LinkedHashMap<LiveState.Row, Driver>();
        var seen = new HashSet<UUID>();
        rows.stream().filter(Objects::nonNull).filter(row -> row.pos() != null && row.pos() >= 1)
                .sorted(Comparator.comparing(LiveState.Row::pos))
                .forEach(row -> Optional.ofNullable(row.driver()).flatMap(driverMatching::findExactDriver)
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
