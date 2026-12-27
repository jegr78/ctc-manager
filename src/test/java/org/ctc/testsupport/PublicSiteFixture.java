package org.ctc.testsupport;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.TestHelper;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.PlacementMatches;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.PlayoffRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SiteSlugRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.PlayoffSeedingService;
import org.ctc.domain.service.PlayoffService;
import org.ctc.domain.service.SeasonPhaseService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A committed season with dated and undated races and a decided four-team playoff: Alpha is last in the table and wins
 * the title over Charlie, Bravo and Delta share third place because their match was not played.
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
	private final SeasonRepository seasons;
	private final TeamRepository teams;
	private final DriverRepository drivers;
	private final MatchRepository matches;
	private final RaceRepository races;
	private final RaceResultRepository results;
	private final RaceLineupRepository lineups;
	private final PhaseTeamRepository phaseTeams;
	private final PlayoffRepository playoffs;
	private final SiteSlugRepository slugs;

	public record Fixture(String id, Season season, Team alpha, Team bravo, Team charlie, Team delta, Driver first, Driver second,
	                      UUID playoffId, UUID semifinalRaceOne, UUID semifinalRaceTwo) {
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
				playoff.getId(), one, two);
	}

	public void delete(Fixture fixture) {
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
			slugs.deleteAll(slugs.findAll().stream().filter(slug -> slug.getEntityId() != null && teamIds.contains(slug.getEntityId())).toList());
			teams.deleteAllById(teamIds);
		});
	}

	private record League(Season season, Team alpha, Team bravo, Team charlie, Team delta, Driver first, Driver second) {
	}

	private League league(String id, String logoUrl) {
		var season = helper.createSeason("Test_S1-2098_" + id, 2098, 1);
		season.setDescription("Season 1 - 2098");
		var alpha = team("Alpha", id, logoUrl);
		var bravo = team("Bravo", id, logoUrl);
		var charlie = team("Charlie", id, logoUrl);
		var delta = team("Delta", id, logoUrl);
		var regular = phases.findRegularPhase(season.getId());
		for (var team : List.of(alpha, bravo, charlie, delta)) {
			season.addTeam(team);
			phaseTeams.save(new PhaseTeam(regular, team));
		}
		season = seasons.save(season);
		var league = new League(season, alpha, bravo, charlie, delta,
				helper.createDriver("Test_First_" + id, "First"), helper.createDriver("Test_Second_" + id, "Second"));
		helper.createSeasonDriver(season, league.first(), alpha);
		helper.createSeasonDriver(season, league.second(), bravo);
		var day = helper.createMatchday(season, "Matchday 1", 1);
		raced(dated(helper.createRace(day, scored(helper.createMatch(day, alpha, bravo), 10, 30)), FIRST_RACE), league);
		dated(helper.createRace(day, scored(helper.createMatch(day, charlie, delta), 25, 20)), SECOND_RACE);
		var open = helper.createMatchday(season, "Matchday 2", 2);
		helper.createRace(open, helper.createMatch(open, alpha, charlie));
		return league;
	}

	private Team team(String name, String id, String logoUrl) {
		var team = helper.createTeam("Test " + name + " " + id, "Test_" + name + "_" + id);
		team.setLogoUrl(logoUrl);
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

	private UUID matchup(UUID playoffId, String round, int position) {
		return transactions.execute(status -> playoffs.findById(playoffId).orElseThrow().getRounds().stream()
				.filter(candidate -> candidate.getLabel().equals(round)).flatMap(candidate -> candidate.getMatchups().stream())
				.filter(candidate -> candidate.getBracketPosition() == position).map(PlayoffMatchup::getId).findFirst().orElseThrow());
	}
}
