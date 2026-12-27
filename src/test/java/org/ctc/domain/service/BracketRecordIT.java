package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PlacementMatches;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/** Five teams from place 9 on: the first three have a bye, the last two meet in the first round. Each lost its regular match but the first. */
@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class BracketRecordIT {

	@Autowired private StandingsService standings;
	@Autowired private PlayoffService playoffs;
	@Autowired private SeasonPhaseService phases;
	@Autowired private SeasonRepository seasons;
	@Autowired private TestHelper helper;
	@Autowired private EntityManager entities;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private final List<Team> teams = new ArrayList<>();
	private Season season;
	private Playoff bracket;
	private PlayoffMatchup opening;

	@BeforeEach
	void seatFiveTeamsAfterTheRegularSeason() {
		season = helper.createSeason("Test_BracketRecord_" + id);
		for (int i = 0; i < 6; i++) {
			var team = helper.createTeam("Test Bracket Record " + i + " " + id, "Test_BR" + i + "_" + id);
			teams.add(team);
			season.addTeam(team);
		}
		seasons.save(season);
		var regular = phases.findRegularPhase(season.getId());
		teams.forEach(team -> entities.persist(new PhaseTeam(regular, team)));
		var day = helper.createMatchdayInRegularPhase(season, "MD 1", 1);
		for (int i = 1; i < 5; i++) {
			var match = helper.createMatch(day, teams.getFirst(), teams.get(i));
			match.setHomeScore(100);
			match.setAwayScore(50);
		}
		bracket = playoffs.createBracket(season.getId(), new PlayoffService.BracketSetup(PhaseType.PLACEMENT, "Test Placement " + id, 8, 9,
				PlacementMatches.ALL, 2, null, null, null, null, null, null, false));
		var first = bracket.getRounds().getFirst().getMatchups();
		first.get(0).setTeam1(teams.get(0));
		first.get(1).setTeam1(teams.get(3));
		first.get(1).setTeam2(teams.get(4));
		first.get(2).setTeam1(teams.get(1));
		first.get(3).setTeam1(teams.get(2));
		entities.flush();
		for (int position : new int[] {0, 2, 3}) playoffs.declareBye(first.get(position).getId());
		opening = first.get(1);
	}

	@Test
	void givenByeAndWonFirstMatch_whenReadingTheNextMatch_thenOnlyTheMatchCounts() {
		// given
		var earlier = race(opening, "2026-06-01T20:00:00Z");
		race(opening, "2026-06-01T21:00:00Z");
		assertThat(record(earlier, 3, false)).as("before its first match").isEqualTo("0 - 1 - 0");
		decide(opening, 3);

		// when
		var next = race(bracket.getRounds().get(1).getMatchups().getFirst(), "2026-05-01T20:00:00Z");

		// then
		assertThat(record(next, 0, false)).as("a bye is no match").isEqualTo("4 - 0 - 0");
		assertThat(record(next, 3, false)).as("the bracket decides what came before, not the dates; two races are one match").isEqualTo("1 - 1 - 0");
		assertThat(record(earlier, 3, false)).as("the match itself").isEqualTo("0 - 1 - 0");
		assertThat(record(earlier, 3, true)).isEqualTo("1 - 1 - 0");
		assertThat(record(earlier, 4, true)).isEqualTo("0 - 2 - 0");
		assertThat(standings.standingAt(next.getMatchday(), teams.getFirst(), false).orElseThrow().getPoints()).as("points stay those of the table")
				.isEqualTo(standings.officialStandings(phases.findRegularPhase(season.getId()).getId(), null).getFirst().getPoints());
	}

	@Test
	void givenWalkoverAndTieBreak_whenReadingTheLastMatches_thenBothCountAsWinAndLoss() {
		// given
		playoffs.declareWalkover(opening.getId(), teams.get(4).getId(), null);
		var semifinals = bracket.getRounds().get(1).getMatchups();
		decide(semifinals.get(0), 0);
		semifinals.get(1).setHomeScore(70);
		semifinals.get(1).setAwayScore(70);
		decide(semifinals.get(1), 2);
		semifinals.get(1).setDecidedByTieBreak(true);
		var finale = race(bracket.getRounds().get(2).getMatchups().getFirst(), null);
		var eleventh = race(bracket.getRounds().get(3).getMatchups().getFirst(), null);

		// when / then
		assertThat(record(finale, 0, false)).isEqualTo("5 - 0 - 0");
		assertThat(record(finale, 2, false)).as("won by tie-break").isEqualTo("1 - 1 - 0");
		assertThat(record(eleventh, 3, false)).as("won by walkover, then beaten").isEqualTo("1 - 2 - 0");
		assertThat(record(eleventh, 1, false)).as("lost by tie-break").isEqualTo("0 - 2 - 0");
	}

	@Test
	void givenMatchNotPlayed_whenReadingItsMatchday_thenItCountsForNobody() {
		// given
		decide(opening, 3);
		var semifinals = bracket.getRounds().get(1).getMatchups();
		decide(semifinals.get(0), 0);
		decide(semifinals.get(1), 1);
		var eleventh = bracket.getRounds().get(3).getMatchups().getFirst();
		var race = race(eleventh, null);
		eleventh.setNotPlayed(true);

		// when / then
		assertThat(record(race, 3, true)).isEqualTo("1 - 2 - 0");
		assertThat(record(race, 2, true)).isEqualTo("0 - 2 - 0");
	}

	@Test
	void givenReplacedTeam_whenReadingEitherOne_thenTheResultsCountForTheSuccessor() {
		// given
		decide(opening, 3);
		var next = race(bracket.getRounds().get(1).getMatchups().getFirst(), null);
		var places = season.getSeasonTeams();
		var place = entities.createQuery("select p from PhaseTeam p where p.team.id = :team", PhaseTeam.class)
				.setParameter("team", teams.get(3).getId()).getResultList();
		place.forEach(entities::remove);
		places.get(3).setSuccessor(places.get(5));
		entities.flush();

		// when / then
		assertThat(List.of(record(next, 3, false), record(next, 5, false))).containsOnly("1 - 1 - 0");
	}

	@Test
	void givenMatchesInTheMainPlayoffsBefore_whenReadingAPlacementMatch_thenTheyCount() {
		// given
		var main = playoffs.createPlayoff(season.getId(), "Test Main " + id, 2);
		var finale = main.getRounds().getFirst().getMatchups().getFirst();
		finale.setTeam1(teams.get(3));
		finale.setTeam2(teams.get(5));
		decide(finale, 5);

		// when / then
		assertThat(record(race(opening, null), 3, false)).isEqualTo("0 - 2 - 0");
		assertThat(record(race(finale, null), 3, false)).as("placement matches come later").isEqualTo("0 - 1 - 0");
	}

	private String record(Race race, int team, boolean including) {
		return standings.standingAt(race.getMatchday(), teams.get(team), including).orElseThrow().getMatchRecord();
	}

	private void decide(PlayoffMatchup matchup, int winner) {
		playoffs.setWinnerManually(matchup.getId(), teams.get(winner).getId(), "Test");
	}

	/** Adds a race, also to a matchup that is decided already. */
	private Race race(PlayoffMatchup matchup, String start) {
		var winner = matchup.getWinner();
		matchup.setWinner(null);
		var race = playoffs.addRaceToMatchup(matchup.getId(), null, null, start == null ? null : Instant.parse(start));
		matchup.setWinner(winner);
		entities.flush();
		return race;
	}
}
