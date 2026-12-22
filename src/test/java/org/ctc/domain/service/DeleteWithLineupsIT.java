package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class DeleteWithLineupsIT {

	@Autowired private MatchdayService matchdayService;
	@Autowired private MatchService matchService;
	@Autowired private RaceService raceService;
	@Autowired private PlayoffService playoffService;
	@Autowired private TestHelper testHelper;
	@Autowired private SeasonRepository seasonRepository;
	@Autowired private MatchdayRepository matchdayRepository;
	@Autowired private MatchRepository matchRepository;
	@Autowired private RaceRepository raceRepository;
	@Autowired private RaceLineupRepository raceLineupRepository;
	@Autowired private PlayoffMatchupRepository playoffMatchupRepository;
	@Autowired private EntityManager entityManager;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private Season season;
	private Team home;
	private Team away;
	private Driver homeDriver;
	private Driver awayDriver;

	@BeforeEach
	void createSeason() {
		season = testHelper.createSeason("Test_DeleteLineup_" + id);
		home = testHelper.createTeam("Test Delete Lineup Home " + id, "Test_DLH_" + id);
		away = testHelper.createTeam("Test Delete Lineup Away " + id, "Test_DLA_" + id);
		season.addTeam(home);
		season.addTeam(away);
		season = seasonRepository.save(season);
		homeDriver = testHelper.createDriver("Test_DL_" + id + "_H", "Test Delete Lineup Home");
		awayDriver = testHelper.createDriver("Test_DL_" + id + "_A", "Test Delete Lineup Away");
	}

	@Test
	void givenASavedLineup_whenTheMatchdayIsDeleted_thenItGoesWithItsMatchesAndLineups() {
		// given
		var matchday = testHelper.createMatchdayInRegularPhase(season, "Test_DeleteLineup MD " + id, 1);
		var race = lineupRace(matchday, testHelper.createMatch(matchday, home, away));
		entityManager.clear();

		// when / then
		assertThatCode(() -> {
			matchdayService.deleteMatchday(matchday.getId());
			entityManager.flush();
		}).as("deletion of a matchday with a lineup").doesNotThrowAnyException();
		assertThat(matchdayRepository.existsById(matchday.getId())).as("matchday").isFalse();
		assertThat(raceLineupRepository.findByRaceId(race.getId())).as("lineups").isEmpty();
	}

	@Test
	void givenASavedLineup_whenTheMatchIsDeleted_thenItGoesWithItsLineups() {
		// given
		var matchday = testHelper.createMatchdayInRegularPhase(season, "Test_DeleteLineup MD " + id, 1);
		var match = testHelper.createMatch(matchday, home, away);
		var race = lineupRace(matchday, match);
		entityManager.clear();

		// when / then
		assertThatCode(() -> {
			matchService.deleteMatch(match.getId());
			entityManager.flush();
		}).as("deletion of a match with a lineup").doesNotThrowAnyException();
		assertThat(matchRepository.existsById(match.getId())).as("match").isFalse();
		assertThat(raceLineupRepository.findByRaceId(race.getId())).as("lineups").isEmpty();
	}

	@Test
	void givenTwoScoredPlayoffLegs_whenTheMatchdayOfOneIsDeleted_thenTheMatchupKeepsOnlyTheOther() {
		// given
		var matchup = createFinal();
		playoffLeg(matchup, 101, false);
		var afterFirstLeg = scores(matchup);
		var second = playoffLeg(matchup, 102, false);

		// when
		matchdayService.deleteMatchday(second.getMatchday().getId());

		// then
		assertThat(scores(matchup)).as("matchup score without the deleted leg").isEqualTo(afterFirstLeg);
	}

	@Test
	void givenTheOnlyScoredPlayoffLegHasAMatch_whenThatMatchIsDeleted_thenTheMatchupIsUnscored() {
		// given
		var matchup = createFinal();
		var leg = playoffLeg(matchup, 101, true);
		assertThat(scores(matchup)).as("fixture: scored matchup").doesNotContainNull();

		// when
		matchService.deleteMatch(leg.getMatch().getId());

		// then
		assertThat(scores(matchup)).as("matchup score without any leg").containsOnlyNulls();
	}

	private PlayoffMatchup createFinal() {
		var playoff = playoffService.createPlayoff(season.getId(), "Test_DeleteLineup PO " + id, 2);
		var matchup = playoffMatchupRepository.findByRoundPlayoffId(playoff.getId()).stream()
				.filter(row -> row.getBracketPosition() == 0).findFirst().orElseThrow();
		matchup.setTeam1(home);
		matchup.setTeam2(away);
		return matchup;
	}

	private Race playoffLeg(PlayoffMatchup matchup, int sortIndex, boolean withMatch) {
		var phase = playoffMatchupRepository.findById(matchup.getId()).orElseThrow().getRound().getPlayoff().getPhase();
		var matchday = matchdayRepository.save(new Matchday(phase, "Test_DeleteLineup PO " + sortIndex + " " + id, sortIndex));
		var race = lineupRace(matchday, withMatch ? testHelper.createMatch(matchday, home, away) : null);
		race.setPlayoffMatchup(playoffMatchupRepository.findById(matchup.getId()).orElseThrow());
		entityManager.flush();
		entityManager.clear();
		raceService.saveResults(race.getId(), List.of(
				new RaceService.RaceResultData(homeDriver.getId(), homeDriver.getPsnId(), null, 1, 1, true),
				new RaceService.RaceResultData(awayDriver.getId(), awayDriver.getPsnId(), null, 2, 2, false)));
		entityManager.flush();
		entityManager.clear();
		return raceRepository.findById(race.getId()).orElseThrow();
	}

	private Race lineupRace(Matchday matchday, Match match) {
		var race = new Race();
		race.setMatchday(matchday);
		race.setMatch(match);
		race = raceRepository.save(race);
		raceLineupRepository.save(new RaceLineup(race, homeDriver, home));
		raceLineupRepository.save(new RaceLineup(race, awayDriver, away));
		entityManager.flush();
		if (match != null) {
			entityManager.refresh(match);
		}
		entityManager.refresh(matchday);
		return race;
	}

	private List<Integer> scores(PlayoffMatchup matchup) {
		entityManager.flush();
		entityManager.clear();
		var stored = playoffMatchupRepository.findById(matchup.getId()).orElseThrow();
		return Arrays.asList(stored.getHomeScore(), stored.getAwayScore());
	}
}
