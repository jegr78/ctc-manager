package org.ctc.live;

import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.exception.ValidationException;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.service.RaceResultsSavedEvent;
import org.ctc.live.model.LiveLegEntry;
import org.ctc.live.model.LiveLegState;
import org.ctc.live.repository.LiveLegStateRepository;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Stores the manually entered live positions of a leg until its results are saved. */
@Slf4j
@Service
@RequiredArgsConstructor
public class LiveEntryService {

    static final String STALE = "The live positions changed meanwhile. Reload and enter them again.";
    private static final int MAX_POSITION = 12;

    private final LiveLegStateRepository states;
    private final RaceRepository races;
    private final RaceLineupRepository lineups;
    private final SeasonDriverRepository seasonDrivers;
    private final Clock clock;

    public record LiveEntryRow(UUID driverId, Integer racePosition, Integer qualiPosition, boolean fastestLap) {
    }

    public record StoredLive(LiveMode mode, int revision, Instant updatedAt, Map<UUID, LiveEntryRow> rows) {
    }

    /** Replaces the leg's stored entries and returns the new revision; the first save expects revision 0. */
    @Transactional
    public int save(UUID raceId, int expectedRevision, LiveMode mode, List<LiveEntryRow> rows) {
        Objects.requireNonNull(mode, "mode");
        var race = races.findById(raceId).orElseThrow(() -> new EntityNotFoundException("Race", raceId));
        if (!race.getResults().isEmpty())
            throw new ValidationException("This race already has results. Change them in the results editor.");
        var state = states.findByRaceIdForUpdate(raceId).orElse(null);
        int current = state == null ? 0 : state.getRevision();
        if (current != expectedRevision) throw new ValidationException(STALE);
        var byDriver = validate(race, rows);

        if (state == null) state = new LiveLegState(raceId);
        var existing = state.getEntries().stream().collect(Collectors.toMap(LiveLegEntry::getDriverId, Function.identity()));
        state.getEntries().removeIf(entry -> !byDriver.containsKey(entry.getDriverId()));
        for (var row : byDriver.values()) {
            var entry = existing.get(row.driverId());
            if (entry == null) {
                entry = new LiveLegEntry(state, row.driverId());
                state.getEntries().add(entry);
            }
            entry.update(row.racePosition(), row.qualiPosition(), row.fastestLap());
        }
        state.revise(mode, clock.instant());
        try {
            states.saveAndFlush(state);
        } catch (DataIntegrityViolationException concurrentFirstSave) {
            throw new ValidationException(STALE);
        }
        log.info("Saved live positions for race {} in mode {} at revision {}", raceId, mode, state.getRevision());
        return state.getRevision();
    }

    @Transactional(readOnly = true)
    public Optional<StoredLive> stored(UUID raceId) {
        return states.findByRaceId(raceId).map(state -> new StoredLive(state.getMode(), state.getRevision(),
                state.getUpdatedAt(), state.getEntries().stream().collect(Collectors.toMap(LiveLegEntry::getDriverId,
                        entry -> new LiveEntryRow(entry.getDriverId(), entry.getRacePosition(), entry.getQualiPosition(),
                                entry.isFastestLap()), (a, b) -> a, LinkedHashMap::new))));
    }

    @Transactional
    public void clear(UUID raceId) {
        states.findByRaceIdForUpdate(raceId).ifPresent(state -> {
            states.delete(state);
            log.info("Cleared live positions for race {}", raceId);
        });
    }

    @EventListener
    @Transactional
    public void onResultsSaved(RaceResultsSavedEvent event) {
        clear(event.raceId());
    }

    private Map<UUID, LiveEntryRow> validate(Race race, List<LiveEntryRow> rows) {
        var byDriver = new LinkedHashMap<UUID, LiveEntryRow>();
        var racePositions = new HashSet<Integer>();
        var qualiPositions = new HashSet<Integer>();
        int fastest = 0;
        for (var row : rows) {
            if (row.driverId() == null || byDriver.putIfAbsent(row.driverId(), row) != null)
                throw new ValidationException("A driver may appear only once in a race");
            if (outOfRange(row.racePosition()) || outOfRange(row.qualiPosition()))
                throw new ValidationException("Positions must be between 1 and " + MAX_POSITION);
            if (row.racePosition() != null && !racePositions.add(row.racePosition()))
                throw new ValidationException("Race positions must be unique");
            if (row.qualiPosition() != null && !qualiPositions.add(row.qualiPosition()))
                throw new ValidationException("Qualifying positions must be unique");
            if (row.fastestLap() && ++fastest > 1)
                throw new ValidationException("Only one driver can hold the fastest lap");
        }
        if (!candidates(race).containsAll(byDriver.keySet()))
            throw new ValidationException("A driver does not belong to this race");
        return byDriver;
    }

    private static boolean outOfRange(Integer position) {
        return position != null && (position < 1 || position > MAX_POSITION);
    }

    /** The leg's lineup drivers, plus the season drivers of a pairing team that has no lineup rows on the leg. */
    private Set<UUID> candidates(Race race) {
        var legLineups = lineups.findByRaceId(race.getId());
        var drivers = new HashSet<UUID>();
        legLineups.forEach(lineup -> drivers.add(lineup.getDriver().getId()));
        var teamsWithoutLineup = new HashSet<UUID>();
        for (var team : new Team[]{race.getHomeTeam(), race.getAwayTeam()}) {
            if (team != null && legLineups.stream().noneMatch(lineup -> belongsTo(lineup.getTeam(), team.getId())))
                teamsWithoutLineup.add(team.getId());
        }
        if (!teamsWithoutLineup.isEmpty() && race.getMatchday() != null) {
            seasonDrivers.findBySeasonId(race.getMatchday().getSeason().getId()).stream()
                    .filter(sd -> teamsWithoutLineup.stream().anyMatch(teamId -> belongsTo(sd.getTeam(), teamId)))
                    .forEach(sd -> drivers.add(sd.getDriver().getId()));
        }
        return drivers;
    }

    private static boolean belongsTo(Team team, UUID teamId) {
        return team.getId().equals(teamId) || team.getParentTeam() != null && team.getParentTeam().getId().equals(teamId);
    }
}
