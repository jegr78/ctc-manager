package org.ctc.testsupport;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.TestHelper;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.PlacementMatches;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.PlayoffRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonPhaseGroupRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.PlayoffSeedingService;
import org.ctc.domain.service.PlayoffService;
import org.ctc.domain.service.SeasonManagementService;
import org.ctc.domain.service.SeasonPhaseService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A committed season with dated and undated races and a decided four-team playoff: Alpha is last in the table and wins
 * the title over Charlie, Bravo and Delta share third place because their match was not played. Alpha's primary color is
 * black, Bravo has a color of its own in the season, Charlie has no logo and Delta an invalid color.
 */
@Component
@RequiredArgsConstructor
public class PublicSiteFixture {

	public static final Instant FIRST_RACE = Instant.parse("2098-03-07T20:00:00Z");
	public static final Instant SECOND_RACE = Instant.parse("2098-03-08T23:30:00Z");
	public static final Instant SEMIFINAL_RACE = Instant.parse("2098-07-01T19:00:00Z");

	private final TestHelper helper;
	private final TransactionTemplate transactions;
	private final PlayoffService playoffService;
	private final PlayoffSeedingService seeding;
	private final SeasonPhaseService phases;
	private final SeasonManagementService seasonManagement;
	private final SeasonRepository seasons;
	private final TeamRepository teams;
	private final DriverRepository drivers;
	private final MatchRepository matches;
	private final RaceRepository races;
	private final RaceResultRepository results;
	private final RaceLineupRepository lineups;
	private final PhaseTeamRepository phaseTeams;
	private final MatchdayRepository matchdays;
	private final SeasonPhaseGroupRepository groups;
	private final PlayoffRepository playoffs;

	public record Fixture(String id, Season season, Team alpha, Team bravo, Team charlie, Team delta, Driver first, Driver second,
	                      UUID matchdayOne, UUID matchdayTwo, UUID playoffId, UUID semifinalRaceOne, UUID semifinalRaceTwo,
	                      UUID semifinalDayOne, UUID semifinalDayTwo) {
	}

	public Fixture create(String logoUrl) {
		String id = UUID.randomUUID().toString().substring(0, 8);
		var base = transactions.execute(status -> league(id, logoUrl));
		var playoff = playoffService.createPlayoff(base.season().getId(), "Test Playoffs", 4, PlacementMatches.ALL, null, null, null, false);
		transactions.executeWithoutResult(status -> playoffs.findById(playoff.getId()).orElseThrow().getRounds().stream()
				.filter(round -> round.getLabel().equals("Semifinal")).forEach(round -> round.setBestOfLegs(2)));
		seeding.seedTeam(matchup(playoff.getId(), "Semifinal", 0), base.alpha().getId(), 1);
		seeding.seedTeam(matchup(playoff.getId(), "Semifinal", 0), base.bravo().getId(), 2);
		seeding.seedTeam(matchup(playoff.getId(), "Semifinal", 1), base.charlie().getId(), 1);
		seeding.seedTeam(matchup(playoff.getId(), "Semifinal", 1), base.delta().getId(), 2);
		var semifinal = matchup(playoff.getId(), "Semifinal", 0);
		var one = playoffService.addRaceToMatchup(semifinal, null, null, SEMIFINAL_RACE).getId();
		var two = playoffService.addRaceToMatchup(semifinal, null, null, null).getId();
		transactions.executeWithoutResult(status -> {
			raced(races.findById(one).orElseThrow(), base);
			raced(races.findById(two).orElseThrow(), base);
		});
		playoffService.setWinnerManually(semifinal, base.alpha().getId(), "Test decision");
		playoffService.setWinnerManually(matchup(playoff.getId(), "Semifinal", 1), base.charlie().getId(), "Test decision");
		playoffService.setWinnerManually(matchup(playoff.getId(), "Final", 0), base.alpha().getId(), "Test decision");
		playoffService.declareNotPlayed(matchup(playoff.getId(), "3rd Place Match", 0), null);
		return new Fixture(id, base.season(), base.alpha(), base.bravo(), base.charlie(), base.delta(), base.first(), base.second(),
				base.dayOne(), base.dayTwo(), playoff.getId(), one, two, matchdayOf(one), matchdayOf(two));
	}

	/** Gives both teams of the race the same points. */
	public void tie(UUID raceId) {
		transactions.executeWithoutResult(status -> results.findByRaceId(raceId).forEach(result -> result.setPointsTotal(20)));
	}

	public record Groups(UUID groupA, UUID groupB, UUID matchdayOneOfB) {
	}

	/** Alpha and Bravo play in one group, Charlie and Delta in another with a "Matchday 1" of its own; Matchday 2 is played. */
	public Groups splitIntoGroups(Fixture fixture) {
		return transactions.execute(status -> {
			var phase = matchdays.findById(fixture.matchdayOne()).orElseThrow().getPhase();
			phase.setLayout(PhaseLayout.GROUPS);
			var groupA = groups.save(new SeasonPhaseGroup(phase, "Test Group A", 0));
			var groupB = groups.save(new SeasonPhaseGroup(phase, "Test Group B", 1));
			phaseTeams.findByPhaseId(phase.getId()).forEach(row -> row.setGroup(
					List.of(fixture.alpha().getId(), fixture.bravo().getId()).contains(row.getTeam().getId()) ? groupA : groupB));
			var ofB = helper.createMatchday(phase.getSeason(), "Matchday 1", 1);
			ofB.setGroup(groupB);
			matchdays.findById(fixture.matchdayOne()).orElseThrow().setGroup(groupA);
			for (var match : matches.findByMatchdayPhaseId(phase.getId())) {
				if (match.getMatchday().getId().equals(fixture.matchdayTwo())) {
					match.setAwayTeam(fixture.bravo());
					match.setHomeScore(5);
					match.setAwayScore(3);
				} else if (match.getHomeTeam().getId().equals(fixture.charlie().getId())) {
					match.setMatchday(ofB);
					races.findByMatchdayId(fixture.matchdayOne()).stream().filter(race -> race.getMatch().getId().equals(match.getId()))
							.forEach(race -> race.setMatchday(ofB));
				}
			}
			return new Groups(groupA.getId(), groupB.getId(), ofB.getId());
		});
	}

	/** The third place match still waits for its result. */
	public void leaveThirdPlaceOpen(Fixture fixture) {
		transactions.executeWithoutResult(status -> matchupOf(fixture, "3rd Place Match").setNotPlayed(false));
	}

	public void leaveTitleOpen(Fixture fixture) {
		transactions.executeWithoutResult(status -> matchupOf(fixture, "Final").setWinner(null));
	}

	/** The third place match that was not played has only one team. */
	public void emptyThirdPlaceSlot(Fixture fixture) {
		transactions.executeWithoutResult(status -> matchupOf(fixture, "3rd Place Match").setTeam2(null));
	}

	/** Two matches on Matchday 2 with home and away swapped in the race: Bravo beat Alpha 30:10, Charlie won 9:4 by quick score. */
	public void playSwappedLegs(Fixture fixture) {
		transactions.executeWithoutResult(status -> {
			var day = matchdays.findById(fixture.matchdayTwo()).orElseThrow();
			var played = swapped(helper.createRace(day, scored(helper.createMatch(day, fixture.alpha(), fixture.bravo()), 10, 30)));
			result(played, fixture.second(), fixture.bravo(), 1, 30);
			result(played, fixture.first(), fixture.alpha(), 2, 10);
			swapped(helper.createRace(day, scored(helper.createMatch(day, fixture.delta(), fixture.charlie()), 4, 9)));
		});
	}

	/** Echo takes over Charlie's place in the season. */
	public void replaceCharlie(Fixture fixture) {
		var echo = transactions.execute(status -> team("Echo", fixture.id(), null, "#00ff00", null, null));
		seasonManagement.replaceTeam(fixture.season().getId(), fixture.charlie().getId(), echo.getId(), LocalDate.of(2098, 6, 1));
	}

	/** A later season without a regular phase, with Alpha in another color and the first driver. */
	public Season addSeasonWithoutPhases(Fixture fixture) {
		return transactions.execute(status -> {
			var season = new Season("Test_Bare_" + fixture.id(), 2098, 2);
			season.addTeam(teams.findById(fixture.alpha().getId()).orElseThrow());
			season.getSeasonTeams().forEach(row -> row.setPrimaryColor("#00ff00"));
			season = seasons.save(season);
			helper.createSeasonDriver(season, fixture.first(), fixture.alpha());
			return season;
		});
	}

	/** Gives the season, its matchdays and groups, Alpha and the first driver new names. */
	public void renameEverything(Fixture fixture) {
		transactions.executeWithoutResult(status -> {
			var season = seasons.findById(fixture.season().getId()).orElseThrow();
			season.setName("Test_Renamed_Season_" + fixture.id());
			season.setDescription("Test Renamed Season 1 - 2098");
			for (var day : matchdays.findBySeasonIdOrderBySortIndexAsc(season.getId())) {
				day.setLabel("Test Renamed Day " + day.getId().toString().substring(0, 8));
				if (day.getGroup() != null) day.getGroup().setName("Test Renamed " + day.getGroup().getSortIndex());
			}
			var alpha = teams.findById(fixture.alpha().getId()).orElseThrow();
			alpha.setName("Test Renamed " + fixture.id());
			alpha.setShortName("Test_Renamed_" + fixture.id());
			drivers.findById(fixture.first().getId()).orElseThrow().setPsnId("Test_Renamed_" + fixture.id());
		});
	}

	/** A sub-team of Delta with Delta's short name that plays in the same season. */
	public Team addNamesakeOfDelta(Fixture fixture) {
		return transactions.execute(status -> {
			var season = seasons.findById(fixture.season().getId()).orElseThrow();
			var sub = helper.createSubTeam("Test Delta Two " + fixture.id(), fixture.delta().getShortName(), teams.findById(fixture.delta().getId()).orElseThrow());
			season.addTeam(sub);
			phaseTeams.save(new PhaseTeam(phases.findRegularPhase(season.getId()), sub));
			var day = matchdays.findById(fixture.matchdayTwo()).orElseThrow();
			helper.createRace(day, scored(helper.createMatch(day, fixture.bravo(), sub), 12, 6));
			return sub;
		});
	}

	public void delete(Fixture fixture) {
		transactions.executeWithoutResult(status -> seasons.findByYearAndNumber(2098, 2).stream()
				.filter(season -> season.getName().equals("Test_Bare_" + fixture.id())).forEach(helper::deleteSeasonCascade));
		transactions.executeWithoutResult(status -> {
			var season = seasons.findById(fixture.season().getId()).orElseThrow();
			var teamIds = List.of(fixture.alpha().getId(), fixture.bravo().getId(), fixture.charlie().getId(), fixture.delta().getId());
			lineups.deleteAll(lineups.findByRaceMatchdaySeasonId(season.getId()));
			lineups.flush();
			races.deleteAll(races.findByMatchdaySeasonId(season.getId()));
			races.flush();
			playoffs.findById(fixture.playoffId()).orElseThrow().getRounds().stream().flatMap(round -> round.getMatchups().stream())
					.forEach(matchup -> {
						matchup.setNextMatchup(null);
						matchup.setLoserNextMatchup(null);
					});
			playoffs.flush();
			season.getPhases().forEach(phase -> phaseTeams.deleteAll(phaseTeams.findByPhaseId(phase.getId())));
			phaseTeams.flush();
			helper.deleteSeasonCascade(season);
			seasons.flush();
			drivers.deleteAllById(List.of(fixture.first().getId(), fixture.second().getId()));
			teams.deleteAll(teams.findAll().stream()
					.filter(team -> team.getParentTeam() != null && teamIds.contains(team.getParentTeam().getId())).toList());
			teams.flush();
			teams.deleteAllById(teamIds);
			teams.deleteAll(teams.findAllByShortName("Test_Echo_" + fixture.id()));
		});
	}

	private record League(Season season, Team alpha, Team bravo, Team charlie, Team delta, Driver first, Driver second, UUID dayOne, UUID dayTwo) {
	}

	private League league(String id, String logoUrl) {
		var season = helper.createSeason("Test_S1-2098_" + id, 2098, 1);
		season.setDescription("Season 1 - 2098");
		var alpha = team("Alpha", id, logoUrl, "#000000", "#ff0000", "#ffffff");
		var bravo = team("Bravo", id, logoUrl, "#ffff04", null, null);
		var charlie = team("Charlie", id, null, "#9923e9", null, null);
		var delta = team("Delta", id, logoUrl, "red;x:y", null, null);
		var regular = phases.findRegularPhase(season.getId());
		for (var team : List.of(alpha, bravo, charlie, delta)) {
			season.addTeam(team);
			phaseTeams.save(new PhaseTeam(regular, team));
		}
		season.getSeasonTeams().stream().filter(row -> row.getTeam().equals(bravo)).forEach(row -> row.setPrimaryColor("#016aff"));
		season = seasons.save(season);
		var day = helper.createMatchday(season, "Matchday 1", 1);
		var open = helper.createMatchday(season, "Matchday 2", 2);
		var league = new League(season, alpha, bravo, charlie, delta, helper.createDriver("Test_First_" + id, "First"),
				helper.createDriver("Test_Second_" + id, "Second"), day.getId(), open.getId());
		helper.createSeasonDriver(season, league.first(), alpha);
		helper.createSeasonDriver(season, league.second(), bravo);
		raced(dated(helper.createRace(day, scored(helper.createMatch(day, alpha, bravo), 10, 30)), FIRST_RACE), league);
		dated(helper.createRace(day, scored(helper.createMatch(day, charlie, delta), 25, 20)), SECOND_RACE);
		helper.createRace(open, helper.createMatch(open, alpha, charlie));
		return league;
	}

	private Team team(String name, String id, String logoUrl, String primary, String secondary, String accent) {
		var team = helper.createTeam("Test " + name + " " + id, "Test_" + name + "_" + id);
		team.setLogoUrl(logoUrl);
		team.setPrimaryColor(primary);
		team.setSecondaryColor(secondary);
		team.setAccentColor(accent);
		return teams.save(team);
	}

	private Match scored(Match match, int home, int away) {
		match.setHomeScore(home);
		match.setAwayScore(away);
		return matches.save(match);
	}

	private Race dated(Race race, Instant start) {
		race.setDateTime(start);
		return races.save(race);
	}

	private void raced(Race race, League league) {
		result(race, league.second(), league.bravo(), 1, 30);
		result(race, league.first(), league.alpha(), 2, 10);
	}

	private void result(Race race, Driver driver, Team team, int position, int points) {
		lineups.save(new RaceLineup(race, driver, team));
		var result = new RaceResult(race, driver, position, position, false);
		result.setPointsTotal(points);
		results.save(result);
	}

	private PlayoffMatchup matchupOf(Fixture fixture, String round) {
		return playoffs.findById(fixture.playoffId()).orElseThrow().getRounds().stream().filter(candidate -> candidate.getLabel().equals(round))
				.findFirst().orElseThrow().getMatchups().getFirst();
	}

	private Race swapped(Race race) {
		race.setHomeTeamOverride(race.getMatch().getAwayTeam());
		race.setAwayTeamOverride(race.getMatch().getHomeTeam());
		return races.save(race);
	}

	private UUID matchdayOf(UUID raceId) {
		return transactions.execute(status -> races.findById(raceId).orElseThrow().getMatchday().getId());
	}

	private UUID matchup(UUID playoffId, String round, int position) {
		return transactions.execute(status -> playoffs.findById(playoffId).orElseThrow().getRounds().stream()
				.filter(candidate -> candidate.getLabel().equals(round)).flatMap(candidate -> candidate.getMatchups().stream())
				.filter(candidate -> candidate.getBracketPosition() == position).map(PlayoffMatchup::getId).findFirst().orElseThrow());
	}
}
