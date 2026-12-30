package org.ctc.domain.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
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
		var binding = results.findByRaceMatchdaySeasonId(season.getId()).stream()
				.filter(result -> result.getDriver().getId().equals(driverId) && !result.getRace().getId().equals(exceptRaceId)).toList();
		if (binding.isEmpty()) return List.of();
		var registered = registrations.findBySeasonIdAndDriverId(season.getId(), driverId).map(SeasonDriver::getTeam).orElse(null);
		return onePerOrganisation(season, binding, lineups.findByDriverIdAndRaceMatchdaySeasonId(driverId, season.getId()), registered);
	}

	/** Refuses a regular start or registration that would add a second organisation. */
	public void require(Season season, Driver driver, Team team, UUID exceptRaceId) {
		require(season, driver, team, boundTeams(season, driver.getId(), exceptRaceId), "");
	}

	/** {@link #require} with a hint at the guest start, which only the admin area offers. */
	public void requireInAdmin(Season season, Driver driver, Team team, UUID exceptRaceId) {
		require(season, driver, team, boundTeams(season, driver.getId(), exceptRaceId), GUEST_HINT);
	}

	/**
	 * {@link #requireInAdmin(Season, Driver, Team, UUID)} for several starts of one race. A result that already breaks
	 * the rule may stay in its organisation.
	 */
	public void requireInAdmin(Race race, List<Start> starts) {
		if (starts.isEmpty()) return;
		var season = race.getMatchday().getSeason();
		var seasonStarts = load(season);
		for (var start : starts) {
			var bound = boundTeams(season, seasonStarts, start.driver().getId(), race.getId());
			boolean kept = start.previous() != null && sameEntrant(season, start.previous(), start.team())
					&& !allows(season, bound, start.previous());
			if (!kept) require(season, start.driver(), start.team(), bound, GUEST_HINT);
		}
	}

	/** Whether both teams are one organisation in this season, a replaced team counting as its successor too. */
	public boolean sameEntrant(Season season, Team first, Team second) {
		return LineupTargetRules.sameOrganisation(first, second)
				|| LineupTargetRules.sameOrganisation(season.activeTeam(first), season.activeTeam(second));
	}

	/** The unfinished races in which the driver has a regular lineup row for the organisation of {@code team}. */
	public List<Race> openStarts(Season season, UUID driverId, Team team) {
		var scored = results.findByRaceMatchdaySeasonId(season.getId()).stream()
				.map(result -> result.getRace().getId()).collect(Collectors.toSet());
		return lineups.findByDriverIdAndRaceMatchdaySeasonId(driverId, season.getId()).stream()
				.filter(row -> !row.isGuest() && sameEntrant(season, row.getTeam(), team)).map(RaceLineup::getRace)
				.filter(race -> !scored.contains(race.getId()) && !PickTargetRules.isFinished(race)).toList();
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

	private void require(Season season, Driver driver, Team team, List<Team> bound, String hint) {
		if (allows(season, bound, team)) return;
		throw new BusinessRuleException(driver.getPsnId() + " already raced for " + bound.getFirst().getShortName()
				+ " this season and cannot race for another team" + hint);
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
