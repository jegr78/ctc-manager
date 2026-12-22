package org.ctc.domain.service;

import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class RaceLineupService {
    private final ScoreWriteLockService scoreLocks;
    private final RaceDisqualificationLifecycleGuard disqualificationGuard;

	private final RaceRepository raceRepository;
	private final RaceLineupRepository raceLineupRepository;
	private final SeasonDriverRepository seasonDriverRepository;
	private final TeamRepository teamRepository;
	private final DriverRepository driverRepository;
	private final RaceResultRepository raceResultRepository;
	private final ScoringService scoringService;
    private final LineupOverlapService overlaps;

	public LineupData getLineupData(UUID raceId) {
		var race = raceRepository.findById(raceId)
				.orElseThrow(() -> new EntityNotFoundException("Race", raceId));
		var season = race.getMatchday().getSeason();
		var seasonTeams = season.getTeams();

		var raceTeams = Stream.of(race.getHomeTeam(), race.getAwayTeam())
				.filter(Objects::nonNull)
				.toList();

		var fielded = raceLineupRepository.findByRaceId(raceId).stream().filter(row -> !row.isGuest()).toList();
		var foreignRows = fielded.stream().filter(row -> !racesFor(race, row.getTeam())).toList();
		var teamEntries = new ArrayList<LineupTeamEntry>();

		for (var team : raceTeams) {
			if (team.isSubTeam()) {
				var parent = team.getParentOrSelf();
				if (teamEntries.stream().anyMatch(e -> e.team().getId().equals(parent.getId()))) {
					continue;
				}

				var subTeams = seasonTeams.stream()
						.filter(t -> t.isSubTeam() && t.getParentOrSelf().getId().equals(parent.getId()))
						.sorted(Comparator.comparing(Team::getShortName))
						.toList();
				var drivers = subTeams.stream()
						.flatMap(sub -> seasonDriverRepository.findBySeasonIdAndTeamId(season.getId(), sub.getId()).stream())
						.toList();
				teamEntries.add(new LineupTeamEntry(parent, offered(race, parent, drivers, fielded), subTeams, true));
			} else {
				var drivers = seasonDriverRepository.findBySeasonIdAndTeamId(season.getId(), team.getId());
				teamEntries.add(new LineupTeamEntry(team, offered(race, team, drivers, fielded), List.of(), false));
			}
		}

		LineupTeamEntry homeEntry = teamEntries.isEmpty() ? null : teamEntries.get(0);
		LineupTeamEntry awayEntry = teamEntries.size() > 1 ? teamEntries.get(1) : null;

		return new LineupData(race, homeEntry, awayEntry, foreignRows);
	}

	/** Whether the team's organisation plays this race; a race without teams accepts any. */
	private static boolean racesFor(Race race, Team team) {
		var raceTeams = Stream.of(race.getHomeTeam(), race.getAwayTeam()).filter(Objects::nonNull).toList();
		return raceTeams.isEmpty() || raceTeams.stream()
				.anyMatch(raceTeam -> raceTeam.getParentOrSelf().getId().equals(team.getParentOrSelf().getId()));
	}

	/**
	 * The team's registered drivers and the ones it fielded in this race, without those the opponent fielded. Both
	 * teams offer a driver with a result but no lineup, because his registration may name another team by now.
	 */
	private static List<Driver> offered(Race race, Team team, List<SeasonDriver> registered, List<RaceLineup> fielded) {
		var drivers = new LinkedHashMap<UUID, Driver>();
		registered.forEach(row -> drivers.put(row.getDriver().getId(), row.getDriver()));
		race.getResults().forEach(result -> drivers.putIfAbsent(result.getDriver().getId(), result.getDriver()));
		for (var row : fielded) {
			if (row.getTeam().getParentOrSelf().getId().equals(team.getParentOrSelf().getId())) {
				drivers.putIfAbsent(row.getDriver().getId(), row.getDriver());
			} else if (racesFor(race, row.getTeam())) {
				drivers.remove(row.getDriver().getId());
			}
		}
		return List.copyOf(drivers.values());
	}

	public Map<UUID, UUID> getDriverAssignments(UUID raceId) {
		var existingLineups = raceLineupRepository.findByRaceId(raceId);
		var assignments = new HashMap<UUID, UUID>();
		for (var lineup : existingLineups) {
			if (!lineup.isGuest() && racesFor(lineup.getRace(), lineup.getTeam())) {
				assignments.put(lineup.getDriver().getId(), lineup.getTeam().getId());
			}
		}
		return assignments;
	}

	public List<RaceLineup> getGuestLineups(UUID raceId) {
		return raceLineupRepository.findByRaceId(raceId).stream()
				.filter(RaceLineup::isGuest)
				.toList();
	}

	@Transactional
	public int saveLineup(UUID raceId, Map<UUID, UUID> rosterAssignments) {
		return saveLineup(raceId, rosterAssignments, Map.of());
	}

	/** Replaces the race's lineup; a row of a team outside the race stays until its driver is submitted for another one. */
	@Transactional
	public int saveLineup(UUID raceId, Map<UUID, UUID> rosterAssignments, Map<UUID, UUID> guestAssignments) {
        scoreLocks.lockRace(raceId);
		var race = raceRepository.findById(raceId)
				.orElseThrow(() -> new EntityNotFoundException("Race", raceId));
		PlayoffDecisionGuard.requireOpen(race);

		var collisions = new HashSet<>(rosterAssignments.keySet());
		collisions.retainAll(guestAssignments.keySet());
		if (!collisions.isEmpty()) {
			throw new BusinessRuleException("Driver already assigned as roster driver");
		}

		if (!guestAssignments.isEmpty()) {
			var validTeamIds = validFieldingTeamIds(race);
			boolean invalidTeam = guestAssignments.values().stream().anyMatch(teamId -> !validTeamIds.contains(teamId));
			if (invalidTeam) {
				throw new BusinessRuleException("Guest team is not one of the race's participating teams");
			}
		}

		var fielded = new HashMap<UUID, Team>();
		for (var entry : rosterAssignments.entrySet()) fielded.put(entry.getKey(), team(entry.getValue()));
		for (var entry : guestAssignments.entrySet()) fielded.put(entry.getKey(), team(entry.getValue()));
		overlaps.requireNone(race, fielded, row -> true);

		var existing = raceLineupRepository.findByRaceId(raceId);
		var priorGuestTeams = existing.stream()
				.filter(RaceLineup::isGuest)
				.collect(Collectors.toMap(lineup -> lineup.getDriver().getId(), lineup -> lineup.getTeam().getId()));
		var droppedGuestDriverIds = priorGuestTeams.keySet().stream()
				.filter(driverId -> !guestAssignments.containsKey(driverId))
				.toList();

        var retainedDrivers = race.getResults().stream().map(r -> r.getDriver().getId())
                .filter(id -> !droppedGuestDriverIds.contains(id)).collect(Collectors.toSet());
        disqualificationGuard.requireRetainedDrivers(race, retainedDrivers);
		raceLineupRepository.deleteAll(existing.stream().filter(row -> row.isGuest() || racesFor(race, row.getTeam())
				|| fielded.containsKey(row.getDriver().getId())).toList());
		raceLineupRepository.flush();

		int count = 0;
		for (var entry : rosterAssignments.entrySet()) {
			var driver = driverRepository.findById(entry.getKey())
					.orElseThrow(() -> new EntityNotFoundException("Driver", entry.getKey()));
			var team = teamRepository.findById(entry.getValue())
					.orElseThrow(() -> new EntityNotFoundException("Team", entry.getValue()));
			raceLineupRepository.save(new RaceLineup(race, driver, team));
			count++;
		}
		for (var entry : guestAssignments.entrySet()) {
			var driver = driverRepository.findById(entry.getKey())
					.orElseThrow(() -> new EntityNotFoundException("Driver", entry.getKey()));
			var team = teamRepository.findById(entry.getValue())
					.orElseThrow(() -> new EntityNotFoundException("Team", entry.getValue()));
			raceLineupRepository.save(new RaceLineup(race, driver, team, true));
			count++;
		}

		boolean resultsDropped = false;
		for (var driverId : droppedGuestDriverIds) {
			var dropped = raceResultRepository.findByRaceIdAndDriverId(raceId, driverId);
			if (dropped.isPresent()) {
				race.getResults().remove(dropped.get());
				raceResultRepository.delete(dropped.get());
				resultsDropped = true;
			}
		}
		raceLineupRepository.flush();
		if (resultsDropped) {
			scoringService.recomputeMatchScoresFromAllLegs(race);
		} else {
			scoringService.aggregateMatchScores(race);
		}

		log.info("Saved {} lineup entries for race {}", count, raceId);
		return count;
	}

	private Team team(UUID teamId) {
		return teamRepository.findById(teamId).orElseThrow(() -> new EntityNotFoundException("Team", teamId));
	}

	private Set<UUID> validFieldingTeamIds(Race race) {
		var seasonTeams = race.getMatchday().getSeason().getTeams();
		var validIds = new HashSet<UUID>();
		Stream.of(race.getHomeTeam(), race.getAwayTeam())
				.filter(Objects::nonNull)
				.forEach(team -> {
					var parentId = team.getParentOrSelf().getId();
					validIds.add(team.getId());
					validIds.add(parentId);
					seasonTeams.stream()
							.filter(seasonTeam -> seasonTeam.getParentOrSelf().getId().equals(parentId))
							.forEach(seasonTeam -> validIds.add(seasonTeam.getId()));
				});
		return validIds;
	}

	public record LineupTeamEntry(Team team, List<Driver> drivers, List<Team> subTeams, boolean hasSubTeams) {
	}

	public record LineupData(Race race, LineupTeamEntry homeEntry, LineupTeamEntry awayEntry,
	                         List<RaceLineup> foreignRows) {
	}
}
