package org.ctc.domain.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.LineupTargetRules;
import org.ctc.domain.model.PickTargetRules;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.springframework.stereotype.Service;

/**
 * A driver races for one organisation per season; only guest starts are free. Callers that write hold the season lock and
 * may catch a refusal without losing their transaction.
 */
@Service
@RequiredArgsConstructor
public class DriverOrganisationRule {

	private static final String GUEST_HINT = ". The only option is a guest start in the race lineup";

	private final RaceResultRepository results;
	private final RaceLineupRepository lineups;
	private final SeasonDriverRepository registrations;

	/** A driver with regular results for several organisations, one team for each. */
	public record Violation(Driver driver, List<Team> teams) {}

	/** A regular start a write stores; {@code previous} is the team its result counted for until now, null without one. */
	public record Start(Driver driver, Team previous, Team team) {}

	/**
	 * One team per organisation the driver has a regular result for, a replaced team before others.
	 *
	 * @param exceptRaceId a race to leave out, or null
	 */
	public List<Team> boundTeams(Season season, UUID driverId, UUID exceptRaceId) {
		var binding = results.findByDriverIdAndRaceMatchdaySeasonId(driverId, season.getId()).stream()
				.filter(result -> !result.getRace().getId().equals(exceptRaceId)).toList();
		if (binding.isEmpty()) return List.of();
		return onePerOrganisation(season, binding, lineups.findByDriverIdAndRaceMatchdaySeasonId(driverId, season.getId()),
				registeredTeam(season, driverId));
	}

	/** Refuses a regular start or registration that would add a second organisation. */
	public void require(Season season, Driver driver, Team team, UUID exceptRaceId) {
		require(season, driver, team, boundTeams(season, driver.getId(), exceptRaceId), "");
	}

	/** {@link #require} with a hint at the guest start, which only the admin area offers. */
	public void requireInAdmin(Season season, Driver driver, Team team, UUID exceptRaceId) {
		require(season, driver, team, boundTeams(season, driver.getId(), exceptRaceId), GUEST_HINT);
	}

	/** The text of {@link #requireInAdmin(Season, Driver, Team, UUID)} for a registration, empty if it is allowed. */
	public Optional<String> registrationRefusal(Season season, Driver driver, Team team) {
		return registrationRefusal(season, driver, team, GUEST_HINT);
	}

	/** {@link #registrationRefusal(Season, Driver, Team)} without the hint at the guest start, which a team cannot enter. */
	public Optional<String> registrationRefusalForTeam(Season season, Driver driver, Team team) {
		return registrationRefusal(season, driver, team, "");
	}

	private Optional<String> registrationRefusal(Season season, Driver driver, Team team, String hint) {
		var bound = boundTeams(season, driver.getId(), null);
		return allows(season, bound, team) ? Optional.empty() : Optional.of(refusal(driver, bound, hint));
	}

	/** {@link #require(Season, Driver, Team, UUID)} for several starts of one race, with the exception of {@link #refusals}. */
	public void require(Race race, List<Start> starts) {
		requireNone(refusals(race, starts, ""));
	}

	/** {@link #requireInAdmin(Season, Driver, Team, UUID)} for several starts of one race, with the exception of {@link #refusals}. */
	public void requireInAdmin(Race race, List<Start> starts) {
		requireNone(refusals(race, starts));
	}

	/**
	 * The admin area's refusal per driver ID, in the order of the starts. A result that already breaks the rule may
	 * stay in its organisation.
	 */
	public Map<UUID, String> refusals(Race race, List<Start> starts) {
		return refusals(race, starts, GUEST_HINT);
	}

	/** Regular starts of the drivers for the team, each with the team his result in this race counts for now. */
	public List<Start> starts(Race race, Team team, List<Driver> drivers) {
		var previous = scoredTeams(race);
		return drivers.stream().map(driver -> new Start(driver, previous.get(driver.getId()), team)).toList();
	}

	/** The team each regular result of the race counts for, by driver ID. */
	public Map<UUID, Team> scoredTeams(Race race) {
		var rows = lineups.findByRaceId(race.getId()).stream()
				.collect(Collectors.toMap(row -> row.getDriver().getId(), Function.identity()));
		var teams = new HashMap<UUID, Team>();
		race.getResults().stream().filter(result -> result.getOutcome().isPlaced()).map(result -> result.getDriver().getId()).forEach(driverId -> {
			var row = rows.get(driverId);
			if (row == null || !row.isGuest()) {
				teams.put(driverId, row != null ? row.getTeam() : registeredTeam(race.getMatchday().getSeason(), driverId));
			}
		});
		return teams;
	}

	/** The driver's registration, if it names another organisation than {@code team}. */
	public Optional<SeasonDriver> registeredElsewhere(Season season, UUID driverId, Team team) {
		return registrations.findBySeasonIdAndDriverId(season.getId(), driverId)
				.filter(registration -> !sameEntrant(season, registration.getTeam(), team));
	}

	/** Whether both teams are one organisation in this season, a replaced team counting as its successor too. */
	public boolean sameEntrant(Season season, Team first, Team second) {
		return LineupTargetRules.sameOrganisation(first, second)
				|| LineupTargetRules.sameOrganisation(season.activeTeam(first), season.activeTeam(second));
	}

	/** The driver's regular lineup rows for the organisation of {@code team} in unfinished races. */
	public List<RaceLineup> openStarts(Season season, UUID driverId, Team team) {
		var unfinished = unfinished(season);
		return lineups.findByDriverIdAndRaceMatchdaySeasonId(driverId, season.getId()).stream()
				.filter(row -> !row.isGuest() && sameEntrant(season, row.getTeam(), team))
				.filter(row -> unfinished.test(row.getRace())).toList();
	}

	/** Accepts the races of the season that are not finished, judged by the results stored now. */
	Predicate<Race> unfinished(Season season) {
		var scored = results.findByRaceMatchdaySeasonId(season.getId()).stream()
				.map(result -> result.getRace().getId()).collect(Collectors.toSet());
		return race -> !scored.contains(race.getId()) && !PickTargetRules.isFinished(race);
	}

	/** Every driver of the season with regular results for several organisations, by PSN ID. */
	public List<Violation> violations(Season season) {
		var seasonStarts = load(season);
		return seasonStarts.results().entrySet().stream()
				.map(entry -> new Violation(entry.getValue().getFirst().getDriver(), boundTeams(season, seasonStarts, entry.getKey(), null)))
				.filter(violation -> violation.teams().size() > 1)
				.sorted(Comparator.comparing(violation -> violation.driver().getPsnId())).toList();
	}

	private SeasonStarts load(Season season) {
		return new SeasonStarts(
				results.findByRaceMatchdaySeasonId(season.getId()).stream().collect(Collectors.groupingBy(result -> result.getDriver().getId())),
				lineups.findByRaceMatchdaySeasonId(season.getId()).stream().collect(Collectors.groupingBy(row -> row.getDriver().getId())),
				registrations.findBySeasonId(season.getId()).stream()
						.collect(Collectors.toMap(row -> row.getDriver().getId(), SeasonDriver::getTeam)));
	}

	private List<Team> boundTeams(Season season, SeasonStarts starts, UUID driverId, UUID exceptRaceId) {
		var binding = starts.results().getOrDefault(driverId, List.of()).stream()
				.filter(result -> !result.getRace().getId().equals(exceptRaceId)).toList();
		return onePerOrganisation(season, binding, starts.rows().getOrDefault(driverId, List.of()), starts.registered().get(driverId));
	}

	private Team registeredTeam(Season season, UUID driverId) {
		return registrations.findBySeasonIdAndDriverId(season.getId(), driverId).map(SeasonDriver::getTeam).orElse(null);
	}

	private Map<UUID, String> refusals(Race race, List<Start> starts, String hint) {
		if (starts.isEmpty()) return Map.of();
		var season = race.getMatchday().getSeason();
		var seasonStarts = load(season);
		var refusals = new LinkedHashMap<UUID, String>();
		for (var start : starts) {
			var bound = boundTeams(season, seasonStarts, start.driver().getId(), race.getId());
			boolean kept = start.previous() != null && sameEntrant(season, start.previous(), start.team())
					&& !allows(season, bound, start.previous());
			if (!kept && !allows(season, bound, start.team())) refusals.put(start.driver().getId(), refusal(start.driver(), bound, hint));
		}
		return refusals;
	}

	private static void requireNone(Map<UUID, String> refusals) {
		refusals.values().stream().findFirst().ifPresent(text -> {
			throw new BusinessRuleException(text);
		});
	}

	private void require(Season season, Driver driver, Team team, List<Team> bound, String hint) {
		if (!allows(season, bound, team)) throw new BusinessRuleException(refusal(driver, bound, hint));
	}

	private static String refusal(Driver driver, List<Team> bound, String hint) {
		return driver.getPsnId() + " already raced for " + bound.getFirst().getShortName()
				+ " this season and cannot race for another team" + hint;
	}

	private boolean allows(Season season, List<Team> bound, Team team) {
		return bound.isEmpty() || bound.stream().anyMatch(other -> sameEntrant(season, other, team));
	}

	/** The teams of one driver's results; a replaced team comes first because it matches both its sister teams and its successor. */
	private List<Team> onePerOrganisation(Season season, List<RaceResult> driverResults, List<RaceLineup> driverRows, Team registered) {
		Map<UUID, RaceLineup> rowByRace = driverRows.stream()
				.collect(Collectors.toMap(row -> row.getRace().getId(), Function.identity()));
		var raced = driverResults.stream().filter(result -> result.getOutcome().isPlaced())
				.map(result -> rowByRace.get(result.getRace().getId()))
				.filter(row -> row == null || !row.isGuest())
				.map(row -> row == null ? registered : row.getTeam())
				.filter(Objects::nonNull).distinct()
				.sorted(Comparator.comparing((Team team) -> season.activeTeam(team).getId().equals(team.getId()))
						.thenComparing(Team::getShortName)).toList();
		var teams = new ArrayList<Team>();
		for (var team : raced) {
			if (teams.stream().noneMatch(other -> sameEntrant(season, other, team))) teams.add(team);
		}
		return List.copyOf(teams);
	}

	/** What a season stores per driver. */
	private record SeasonStarts(Map<UUID, List<RaceResult>> results, Map<UUID, List<RaceLineup>> rows, Map<UUID, Team> registered) {}
}
