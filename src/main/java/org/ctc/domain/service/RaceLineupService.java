package org.ctc.domain.service;

import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.AttachmentType;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.LineupTargetRules;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class RaceLineupService {
	private static final List<String> DRIVER_GRAPHICS = List.of("/lineup.png", "/results.png", "/provisional.png");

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
	private final DriverOrganisationRule organisations;

	public LineupData getLineupData(UUID raceId) {
		var race = raceRepository.findById(raceId)
				.orElseThrow(() -> new EntityNotFoundException("Race", raceId));
		var season = race.getMatchday().getSeason();
		var seasonTeams = season.getTeams();

		var raceTeams = Stream.of(race.getHomeTeam(), race.getAwayTeam())
				.filter(Objects::nonNull)
				.toList();

		var rows = raceLineupRepository.findByRaceId(raceId);
		var foreignRows = rows.stream().filter(row -> isForeignScorer(race, row)).toList();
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
				// A driver index may name only the parent team; a parent that races itself lists its own drivers.
				boolean parentRaces = raceTeams.stream().anyMatch(side -> side.getId().equals(parent.getId()));
				var drivers = Stream.concat(subTeams.stream(), parentRaces ? Stream.empty() : Stream.of(parent))
						.flatMap(sub -> seasonDriverRepository.findBySeasonIdAndTeamId(season.getId(), sub.getId()).stream());
				var racing = raceTeams.stream().filter(side -> side.getParentOrSelf().getId().equals(parent.getId()))
						.sorted(Comparator.comparing(Team::getShortName)).toList();
				var registered = Stream.concat(drivers, racing.stream().flatMap(side -> successorDrivers(race, side))).toList();
				teamEntries.add(new LineupTeamEntry(parent, offered(race, parent, registered, rows), racing, true));
			} else {
				var drivers = Stream.concat(seasonDriverRepository.findBySeasonIdAndTeamId(season.getId(), team.getId()).stream(),
						successorDrivers(race, team)).toList();
				teamEntries.add(new LineupTeamEntry(team, offered(race, team, drivers, rows), List.of(), false));
			}
		}

		LineupTeamEntry homeEntry = teamEntries.isEmpty() ? null : teamEntries.get(0);
		LineupTeamEntry awayEntry = teamEntries.size() > 1 ? teamEntries.get(1) : null;

		var registeredTeams = seasonDriverRepository.findBySeasonId(season.getId()).stream()
				.collect(Collectors.toMap(row -> row.getDriver().getId(), row -> row.getTeam().getShortName()));
		return new LineupData(race, homeEntry, awayEntry, foreignRows, registeredTeams);
	}

	/** Registrations for the teams that replaced this side of the race. */
	private Stream<SeasonDriver> successorDrivers(Race race, Team side) {
		return LineupTargetRules.successorTeams(race, side).stream().flatMap(team ->
				seasonDriverRepository.findBySeasonIdAndTeamId(race.getMatchday().getSeason().getId(), team.getId()).stream());
	}

	/** A row, guests included, that attributes a result to a team outside the race; without a result it is a leftover. */
	private static boolean isForeignScorer(Race race, RaceLineup row) {
		return !LineupTargetRules.competes(race, row.getTeam()) && race.getResults().stream()
				.anyMatch(result -> result.getDriver().getId().equals(row.getDriver().getId()));
	}

	/**
	 * The team's registered drivers and the ones it fielded in this race, without those the opponent fielded. Both
	 * teams offer a driver with a result but no lineup, because his registration may name another team by now.
	 */
	private static List<Driver> offered(Race race, Team team, List<SeasonDriver> registered, List<RaceLineup> rows) {
		var guests = rows.stream().filter(row -> row.isGuest() && LineupTargetRules.competes(race, row.getTeam())).map(row -> row.getDriver().getId()).collect(Collectors.toSet());
		var drivers = new LinkedHashMap<UUID, Driver>();
		registered.forEach(row -> drivers.put(row.getDriver().getId(), row.getDriver()));
		race.getResults().stream().filter(result -> !guests.contains(result.getDriver().getId()))
				.forEach(result -> drivers.putIfAbsent(result.getDriver().getId(), result.getDriver()));
		for (var row : rows) {
			if (row.isGuest()) {
				continue;
			}
			if (row.getTeam().getParentOrSelf().getId().equals(team.getParentOrSelf().getId())) {
				drivers.putIfAbsent(row.getDriver().getId(), row.getDriver());
			} else if (LineupTargetRules.competes(race, row.getTeam())) {
				drivers.remove(row.getDriver().getId());
			}
		}
		return List.copyOf(drivers.values());
	}

	public Map<UUID, UUID> getDriverAssignments(UUID raceId) {
		var existingLineups = raceLineupRepository.findByRaceId(raceId);
		var assignments = new HashMap<UUID, UUID>();
		for (var lineup : existingLineups) {
			if (!lineup.isGuest() && LineupTargetRules.competes(lineup.getRace(), lineup.getTeam())) {
				assignments.put(lineup.getDriver().getId(), lineup.getTeam().getId());
			}
		}
		return assignments;
	}

	public List<RaceLineup> getGuestLineups(UUID raceId) {
		return raceLineupRepository.findByRaceId(raceId).stream()
				.filter(row -> row.isGuest() && LineupTargetRules.competes(row.getRace(), row.getTeam()))
				.toList();
	}

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public int saveLineup(UUID raceId, Map<UUID, UUID> rosterAssignments) {
		return saveLineup(raceId, rosterAssignments, Map.of());
	}

	/**
	 * Replaces the race's lineup. Throws BusinessRuleException for a team that is neither side of the race nor a
	 * sub-team of one. A row that attributes a result to such a team stays until its driver is submitted. A guest who
	 * is no longer submitted at all loses his result.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public int saveLineup(UUID raceId, Map<UUID, UUID> rosterAssignments, Map<UUID, UUID> guestAssignments) {
		return saveLineup(raceId, rosterAssignments, guestAssignments, Map.of()).drivers();
	}

	/**
	 * Also stores the PSN IDs submitted per driver, an empty one for his current ID. A changed ID applies to every leg
	 * of the match. Drivers without a submitted ID keep the stored one, and a changed ID of a driver outside the lineup
	 * is rejected. If only PSN IDs change, a decided playoff matchup accepts them, because teams and scores stay.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public SavedLineup saveLineup(UUID raceId, Map<UUID, UUID> rosterAssignments, Map<UUID, UUID> guestAssignments,
	                              Map<UUID, Set<String>> submittedPsnIds) {
        scoreLocks.lockRace(raceId);
		var race = raceRepository.findById(raceId)
				.orElseThrow(() -> new EntityNotFoundException("Race", raceId));
		var existing = raceLineupRepository.findByRaceId(raceId);
		if (!submittedPsnIds.isEmpty()) {
			// The editor never submits a row of a team outside the race, unless its driver was selected for another team.
			var editable = existing.stream().filter(row -> LineupTargetRules.competes(race, row.getTeam())
					|| rosterAssignments.containsKey(row.getDriver().getId())
					|| guestAssignments.containsKey(row.getDriver().getId())).toList();
			if (teamsOf(editable, false).equals(rosterAssignments) && teamsOf(editable, true).equals(guestAssignments)) {
				boolean graphicsOutdated = storePsnIds(race, editable, storedPsnIds(race, existing), submittedPsnIds);
				raceLineupRepository.deleteAll(existing.stream()
						.filter(row -> !editable.contains(row) && !isForeignScorer(race, row)).toList());
				log.info("Saved the PSN IDs of the lineup for race {}", raceId);
				return new SavedLineup(editable.size(), graphicsOutdated);
			}
		}
		PlayoffDecisionGuard.requireOpen(race);

		var collisions = new HashSet<>(rosterAssignments.keySet());
		collisions.retainAll(guestAssignments.keySet());
		if (!collisions.isEmpty()) {
			throw new BusinessRuleException("Driver already assigned as roster driver");
		}

		var fielded = new HashMap<UUID, Team>();
		for (var entry : rosterAssignments.entrySet()) fielded.put(entry.getKey(), team(entry.getValue()));
		for (var entry : guestAssignments.entrySet()) fielded.put(entry.getKey(), team(entry.getValue()));
		for (var team : fielded.values()) {
			if (!LineupTargetRules.competes(race, team)) {
				throw new BusinessRuleException(team.getShortName() + " does not take part in this race. Select one of its two teams");
			}
		}
		overlaps.requireNone(race, fielded, row -> true);
		organisations.requireInAdmin(race, changedStarts(race, existing, fielded, rosterAssignments.keySet()));

		var storedPsnIds = storedPsnIds(race, existing);
		var priorGuestTeams = existing.stream()
				.filter(row -> row.isGuest() && !isForeignScorer(race, row))
				.collect(Collectors.toMap(lineup -> lineup.getDriver().getId(), lineup -> lineup.getTeam().getId()));
		var droppedGuestDriverIds = priorGuestTeams.keySet().stream()
				.filter(driverId -> !fielded.containsKey(driverId))
				.toList();

        var retainedDrivers = race.getResults().stream().map(r -> r.getDriver().getId())
                .filter(id -> !droppedGuestDriverIds.contains(id)).collect(Collectors.toSet());
        disqualificationGuard.requireRetainedDrivers(race, retainedDrivers);
		raceLineupRepository.deleteAll(existing.stream()
				.filter(row -> fielded.containsKey(row.getDriver().getId()) || !isForeignScorer(race, row)).toList());
		raceLineupRepository.flush();

		var saved = new ArrayList<RaceLineup>();
		for (var entry : rosterAssignments.entrySet()) {
			var driver = driverRepository.findById(entry.getKey())
					.orElseThrow(() -> new EntityNotFoundException("Driver", entry.getKey()));
			var team = teamRepository.findById(entry.getValue())
					.orElseThrow(() -> new EntityNotFoundException("Team", entry.getValue()));
			saved.add(raceLineupRepository.save(new RaceLineup(race, driver, team)));
		}
		for (var entry : guestAssignments.entrySet()) {
			var driver = driverRepository.findById(entry.getKey())
					.orElseThrow(() -> new EntityNotFoundException("Driver", entry.getKey()));
			var team = teamRepository.findById(entry.getValue())
					.orElseThrow(() -> new EntityNotFoundException("Team", entry.getValue()));
			saved.add(raceLineupRepository.save(new RaceLineup(race, driver, team, true)));
		}
		boolean graphicsOutdated = storePsnIds(race, saved, storedPsnIds, submittedPsnIds);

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

		log.info("Saved {} lineup entries for race {}", saved.size(), raceId);
		return new SavedLineup(saved.size(), graphicsOutdated);
	}

	/** The regular rows that are new or name another team, and the results that lose their row and then count for the registration. */
	private List<DriverOrganisationRule.Start> changedStarts(Race race, List<RaceLineup> existing, Map<UUID, Team> fielded, Set<UUID> roster) {
		var scored = race.getResults().stream().filter(result -> result.getOutcome().isPlaced())
				.map(result -> result.getDriver().getId()).collect(Collectors.toSet());
		var regular = existing.stream().filter(row -> !row.isGuest())
				.collect(Collectors.toMap(row -> row.getDriver().getId(), RaceLineup::getTeam));
		var guests = teamsOf(existing, true).keySet();
		var starts = new ArrayList<DriverOrganisationRule.Start>();
		for (var driverId : roster) {
			var team = fielded.get(driverId);
			var before = regular.get(driverId);
			if (before != null && before.getId().equals(team.getId())) continue;
			var driver = driverRepository.findById(driverId).orElseThrow(() -> new EntityNotFoundException("Driver", driverId));
			var counted = !scored.contains(driverId) || guests.contains(driverId) ? null
					: before != null ? before : registeredTeam(race, driverId);
			starts.add(new DriverOrganisationRule.Start(driver, counted, team));
		}
		for (var row : existing) {
			var driverId = row.getDriver().getId();
			if (row.isGuest() || fielded.containsKey(driverId) || !scored.contains(driverId) || isForeignScorer(race, row)) continue;
			var registered = registeredTeam(race, driverId);
			if (registered != null) starts.add(new DriverOrganisationRule.Start(row.getDriver(), row.getTeam(), registered));
		}
		return starts;
	}

	private Team registeredTeam(Race race, UUID driverId) {
		return seasonDriverRepository.findBySeasonIdAndDriverId(race.getMatchday().getSeason().getId(), driverId)
				.map(SeasonDriver::getTeam).orElse(null);
	}

	/** The alternative PSN ID per driver in this match. A row of this leg decides, else one of another leg. */
	public Map<UUID, String> getStoredPsnIds(UUID raceId) {
		var race = raceRepository.findById(raceId).orElseThrow(() -> new EntityNotFoundException("Race", raceId));
		return storedPsnIds(race, raceLineupRepository.findByRaceId(raceId));
	}

	/** The IDs besides the current one per driver who has any, including a stored one that is no alias anymore. */
	public Map<UUID, List<String>> getAlternativePsnIds(List<Driver> drivers, Map<UUID, String> storedPsnIds) {
		var alternatives = new HashMap<UUID, List<String>>();
		for (var driver : drivers) {
			var names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
			// First, so the editor finds its exact spelling even if the alias is written differently by now.
			if (storedPsnIds.containsKey(driver.getId())) names.add(storedPsnIds.get(driver.getId()));
			driver.getAliases().forEach(alias -> names.add(alias.getAlias()));
			if (!names.isEmpty()) alternatives.put(driver.getId(), List.copyOf(names));
		}
		return alternatives;
	}

	private Map<UUID, String> storedPsnIds(Race race, List<RaceLineup> ownRows) {
		var stored = new HashMap<UUID, String>();
		var otherLegs = otherLegs(race);
		if (!otherLegs.isEmpty()) {
			raceLineupRepository.findByRaceIdIn(ids(otherLegs)).stream().filter(row -> row.getPsnId() != null)
					.sorted(Comparator.comparing(row -> row.getRace().getId()))
					.forEach(row -> stored.putIfAbsent(row.getDriver().getId(), row.getPsnId()));
		}
		for (var row : ownRows) {
			if (row.getPsnId() == null) stored.remove(row.getDriver().getId());
			else stored.put(row.getDriver().getId(), row.getPsnId());
		}
		return stored;
	}

	/** Returns whether a stored graphic of the match shows an ID that changed. */
	private boolean storePsnIds(Race race, List<RaceLineup> rows, Map<UUID, String> stored, Map<UUID, Set<String>> submitted) {
		var changed = new HashMap<UUID, String>();
		for (var row : rows) {
			var driver = row.getDriver();
			var before = stored.get(driver.getId());
			var names = submitted.getOrDefault(driver.getId(), Set.of()).stream()
					.filter(name -> !name.equals(before == null ? "" : before)).toList();
			if (names.size() > 1) {
				throw new BusinessRuleException("Choose one PSN ID for " + driver.getPsnId());
			}
			row.setPsnId(names.isEmpty() ? before : alternativePsnId(driver, names.getFirst()));
			if (!Objects.equals(before, row.getPsnId())) changed.put(driver.getId(), row.getPsnId());
		}
		requireRowForEveryChange(rows, stored, submitted);
		var otherLegs = otherLegs(race);
		if (!changed.isEmpty() && !otherLegs.isEmpty()) {
			raceLineupRepository.findByRaceIdIn(ids(otherLegs)).stream().filter(row -> changed.containsKey(row.getDriver().getId()))
					.forEach(row -> row.setPsnId(changed.get(row.getDriver().getId())));
		}
		return !changed.isEmpty() && Stream.concat(Stream.of(race), otherLegs.stream()).flatMap(leg -> leg.getAttachments().stream())
				.anyMatch(file -> file.getType() == AttachmentType.FILE && DRIVER_GRAPHICS.stream().anyMatch(file.getUrl()::endsWith));
	}

	private void requireRowForEveryChange(List<RaceLineup> rows, Map<UUID, String> stored, Map<UUID, Set<String>> submitted) {
		var fielded = rows.stream().map(row -> row.getDriver().getId()).collect(Collectors.toSet());
		for (var entry : submitted.entrySet()) {
			var before = stored.getOrDefault(entry.getKey(), "");
			if (!fielded.contains(entry.getKey()) && entry.getValue().stream().anyMatch(name -> !name.equals(before))) {
				driverRepository.findById(entry.getKey()).ifPresent(driver -> {
					throw new BusinessRuleException("Add " + driver.getPsnId() + " to the lineup to change the PSN ID in this match");
				});
			}
		}
	}

	private static String alternativePsnId(Driver driver, String name) {
		if (name.isBlank() || name.equalsIgnoreCase(driver.getPsnId())) {
			return null;
		}
		return driver.findAlias(name).orElseThrow(() ->
				new BusinessRuleException("'" + name + "' is no PSN ID of " + driver.getPsnId()));
	}

	static List<Race> otherLegs(Race race) {
		var legs = race.getPlayoffMatchup() != null ? race.getPlayoffMatchup().getRaces()
				: race.getMatch() != null ? race.getMatch().getRaces() : List.<Race>of();
		return legs.stream().filter(leg -> !leg.getId().equals(race.getId())).toList();
	}

	private static List<UUID> ids(List<Race> races) {
		return races.stream().map(Race::getId).toList();
	}

	private static Map<UUID, UUID> teamsOf(List<RaceLineup> rows, boolean guests) {
		return rows.stream().filter(row -> row.isGuest() == guests)
				.collect(Collectors.toMap(row -> row.getDriver().getId(), row -> row.getTeam().getId()));
	}

	private Team team(UUID teamId) {
		return teamRepository.findById(teamId).orElseThrow(() -> new EntityNotFoundException("Team", teamId));
	}

	public record SavedLineup(int drivers, boolean graphicsOutdated) {
	}

	public record LineupTeamEntry(Team team, List<Driver> drivers, List<Team> subTeams, boolean hasSubTeams) {
	}

	public record LineupData(Race race, LineupTeamEntry homeEntry, LineupTeamEntry awayEntry,
	                         List<RaceLineup> foreignRows, Map<UUID, String> registeredTeams) {
	}
}
