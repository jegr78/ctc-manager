package org.ctc.live;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceClassification;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.domain.model.RaceOutcome;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.service.ScoringService;
import org.ctc.live.LiveCandidates.Candidate;
import org.ctc.live.LiveEntryService.LiveEntryRow;
import org.ctc.live.LiveEntryService.StoredLive;
import org.ctc.live.LivePositionResolver.LiveSource;
import org.ctc.live.LivePositionResolver.Placed;
import org.ctc.live.LiveTelemetryMemory.Telemetry;
import org.ctc.racecast.RacecastEventService;
import org.ctc.racecast.RacecastEventService.Pairing;
import org.ctc.racecast.RacecastEventService.Side;
import org.ctc.racecast.RacecastQualifyingMemory;
import org.ctc.racecast.RacecastReference;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Combines live telemetry and stored manual entries into provisional leg and pairing scores; never writes. */
@Service
@RequiredArgsConstructor
public class LiveScoreService {

    private final RaceRepository races;
    private final RaceLineupRepository lineups;
    private final RacecastEventService events;
    private final RacecastQualifyingMemory qualifying;
    private final LiveEntryService entries;
    private final LiveTelemetryMemory telemetry;
    private final LiveCandidates candidates;
    private final ScoringService scoring;

    /**
     * One leg. A saved leg has {@code saved=true}, its stored rows and points, no mode, telemetry or update time;
     * its rows carry neither source nor entered position. {@code legPoints} follows the pairing's team order.
     * {@code telemetryFixed} names the drivers whose race position fresh telemetry sets in telemetry mode.
     */
    public record LegView(UUID raceId, LiveMode mode, int revision, Instant updatedAt, Telemetry telemetry,
                          List<Row> rows, List<String> warnings, int[] legPoints, boolean saved,
                          Set<UUID> telemetryFixed) {
    }

    /** {@code teamId} and {@code teamShortName} name the pairing side the driver scores for. */
    public record Row(UUID driverId, String psnId, UUID teamId, String teamShortName, Integer position,
                      Integer entered, LiveSource source, Integer qualiPosition, boolean fastestLap, int points, String outcome) {

        public Row(UUID driverId, String psnId, UUID teamId, String teamShortName, Integer position, Integer entered,
                   LiveSource source, Integer qualiPosition, boolean fastestLap, int points) {
            this(driverId, psnId, teamId, teamShortName, position, entered, source, qualiPosition, fastestLap, points, null);
        }

        /** The position, or what a saved result shows instead of one; null without either. */
        public String shownPosition() { return outcome != null ? outcome : position == null ? null : position.toString(); }
    }

    /** {@code total} follows the pairing's team order; {@code currentLeg} is the last leg once all are saved. */
    public record Board(UUID seasonId, String title, Side first, Side second, List<LegView> legs, UUID currentLeg, int[] total,
                        boolean allSaved, boolean numbered) {

        /** "Race 2", or null for the only race of the pairing. */
        public String raceLabel(int index) {
            return numbered ? RaceNumbering.name(index + 1) : null;
        }
    }

    @Transactional(readOnly = true)
    public LegView leg(UUID raceId) {
        var race = races.findById(raceId).orElseThrow(() -> new EntityNotFoundException("Race", raceId));
        var pairing = referenceOf(race).flatMap(reference -> events.pairing(reference.value()))
                .orElseThrow(() -> new EntityNotFoundException("Live pairing of race", raceId));
        var leg = pairing.legs().stream().filter(other -> other.getId().equals(raceId)).findFirst().orElse(race);
        return leg(leg, pairing);
    }

    @Transactional(readOnly = true)
    public Optional<Board> board(RacecastReference reference) {
        return events.pairing(reference.value()).map(this::board);
    }

    private Board board(Pairing pairing) {
        var legs = pairing.legs().stream().map(leg -> leg(leg, pairing)).toList();
        var open = legs.stream().filter(leg -> !leg.saved()).toList();
        var current = open.stream().filter(leg -> lastChange(leg) != null)
                .max(Comparator.comparing(LiveScoreService::lastChange))
                .or(() -> open.stream().findFirst())
                .orElse(legs.getLast()).raceId();
        int[] total = new int[2];
        legs.forEach(leg -> {
            total[0] = Math.addExact(total[0], leg.legPoints()[0]);
            total[1] = Math.addExact(total[1], leg.legPoints()[1]);
        });
        return new Board(seasonIdOf(pairing.legs().getFirst()), pairing.title(), pairing.first(), pairing.second(), legs, current, total, open.isEmpty(),
                RaceNumbering.isNumbered(pairing.legs().getFirst()));
    }

    private static Instant lastChange(LegView leg) {
        var telemetryAt = leg.telemetry() == null ? null : leg.telemetry().at();
        if (leg.updatedAt() == null) return telemetryAt;
        if (telemetryAt == null) return leg.updatedAt();
        return telemetryAt.isAfter(leg.updatedAt()) ? telemetryAt : leg.updatedAt();
    }

    private LegView leg(Race leg, Pairing pairing) {
        return leg.getResults().isEmpty() ? live(leg, pairing) : saved(leg, pairing);
    }

    private LegView saved(Race leg, Pairing pairing) {
        var legLineups = lineups.findByRaceId(leg.getId()).stream()
                .collect(Collectors.toMap(lineup -> lineup.getDriver().getId(), Function.identity(), (a, b) -> a));
        int[] points = scoring.legTotals(List.of(leg), pairing.first().id(), Map.of(leg.getId(), legLineups));
        var results = leg.getResults();
        var rows = results.stream()
                .sorted(Comparator.comparingInt(result -> RaceClassification.order(RaceClassification.position(result, results))))
                .map(result -> {
                    var lineup = legLineups.get(result.getDriver().getId());
                    var side = ScoringService.isDriverInTeam(result, leg, pairing.first().id(), lineup)
                            ? pairing.first() : pairing.second();
                    return new Row(result.getDriver().getId(), lineup == null ? result.getDriver().getPsnId() : lineup.shownPsnId(), side.id(), side.shortName(),
                            placed(RaceClassification.position(result, results)), null, null, placed(result.getQualiPosition()),
                            result.isFastestLap(), result.getPointsTotal(),
                            result.shownOutcome() == RaceOutcome.FINISHED ? null : result.shownOutcome().name());
                })
                .toList();
        return new LegView(leg.getId(), null, 0, null, null, rows, List.of(), points, true, Set.of());
    }

    private static Integer placed(int position) { return position > 0 ? position : null; }

    private LegView live(Race leg, Pairing pairing) {
        var stored = entries.stored(leg.getId());
        var mode = stored.map(StoredLive::mode).orElse(LiveMode.TELEMETRY);
        var manual = stored.map(StoredLive::rows).orElse(Map.of());
        var snapshot = telemetry.snapshot(leg.getId());
        var drivers = candidates.of(leg).stream()
                .collect(Collectors.toMap(candidate -> candidate.driver().getId(), Function.identity(), (a, b) -> a,
                        LinkedHashMap::new));
        var ids = List.copyOf(drivers.keySet());

        var sending = new HashMap<UUID, Integer>(snapshot.map(Telemetry::positions).orElse(Map.of()));
        var racePositions = entered(manual, LiveEntryRow::racePosition);
        var staleDrivers = snapshot.map(Telemetry::staleDrivers).orElse(Set.of());
        sending.keySet().removeIf(id -> staleDrivers.contains(id) && racePositions.containsKey(id));
        var race = LivePositionResolver.resolve(mode, ids, sending, racePositions);
        var telemetryRace = mode == LiveMode.TELEMETRY ? race
                : LivePositionResolver.resolve(LiveMode.TELEMETRY, ids, sending, racePositions);
        var telemetryFixed = telemetryRace.rows().stream()
                .filter(placed -> placed.source() == LiveSource.TELEMETRY && !staleDrivers.contains(placed.driverId()))
                .map(Placed::driverId).collect(Collectors.toUnmodifiableSet());
        var grid = LivePositionResolver.resolve(mode, ids,
                qualifying.positions(pairing.reference().value(), leg.getId()), entered(manual, LiveEntryRow::qualiPosition));
        var qualiPositions = new HashMap<UUID, Integer>();
        grid.rows().forEach(placed -> qualiPositions.put(placed.driverId(), placed.position()));

        var placedIds = race.rows().stream().filter(placed -> placed.position() != null).map(Placed::driverId).toList();
        var fastest = manual.values().stream().filter(LiveEntryRow::fastestLap).map(LiveEntryRow::driverId).findFirst()
                .orElse(mode == LiveMode.TELEMETRY
                        ? snapshot.map(Telemetry::fastestDriver).filter(placedIds::contains).orElse(null)
                        : null);

        var provisional = new LinkedHashMap<UUID, RaceResult>();
        for (var placed : race.rows()) {
            var quali = qualiPositions.get(placed.driverId());
            if (placed.position() == null && quali == null) continue;
            provisional.put(placed.driverId(), new RaceResult(leg, drivers.get(placed.driverId()).driver(),
                    placed.position() == null ? 0 : placed.position(), quali == null ? 0 : quali,
                    placed.driverId().equals(fastest)));
        }
        int[] legPoints = scoring.provisionalLegTotals(leg, pairing.first().id(), pairing.second().id(),
                List.copyOf(provisional.values()));

        var rows = race.rows().stream().map(placed -> {
            var candidate = drivers.get(placed.driverId());
            var side = sideOf(candidate, pairing);
            var result = provisional.get(placed.driverId());
            return new Row(placed.driverId(), candidate.psnId(), side.id(), side.shortName(),
                    placed.position(), placed.entered(), placed.source(), qualiPositions.get(placed.driverId()),
                    placed.driverId().equals(fastest), result == null ? 0 : result.getPointsTotal());
        }).toList();

        var warnings = new ArrayList<>(race.warnings());
        grid.warnings().forEach(warning -> warnings.add("Qualifying: " + warning));
        return new LegView(leg.getId(), mode, stored.map(StoredLive::revision).orElse(0),
                stored.map(StoredLive::updatedAt).orElse(null), snapshot.orElse(null), rows, List.copyOf(warnings),
                legPoints, false, telemetryFixed);
    }

    private static Map<UUID, Integer> entered(Map<UUID, LiveEntryRow> manual, Function<LiveEntryRow, Integer> position) {
        var values = new HashMap<UUID, Integer>();
        manual.forEach((driverId, row) -> {
            var value = position.apply(row);
            if (value != null) values.put(driverId, value);
        });
        return values;
    }

    private static Side sideOf(Candidate candidate, Pairing pairing) {
        Team team = candidate.team();
        if (LiveCandidates.belongsTo(team, pairing.first().id())) return pairing.first();
        if (LiveCandidates.belongsTo(team, pairing.second().id())) return pairing.second();
        return new Side(team.getId(), team.getShortName());
    }

    /** The owning season of a leg, or null for a leg without matchday and matchup. */
    public static UUID seasonIdOf(Race race) {
        if (race.getMatchday() != null) return race.getMatchday().getSeason().getId();
        return race.getPlayoffMatchup() == null ? null
                : race.getPlayoffMatchup().getRound().getPlayoff().getSeason().getId();
    }

    /** The pairing a leg belongs to: its playoff matchup, else its match. */
    public static Optional<RacecastReference> referenceOf(Race race) {
        if (race.getPlayoffMatchup() != null) return Optional.of(RacecastReference.playoff(race.getPlayoffMatchup().getId()));
        return Optional.ofNullable(race.getMatch()).map(match -> RacecastReference.match(match.getId()));
    }
}
