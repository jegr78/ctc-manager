package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.admin.dto.MatchForm;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonPhaseRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Mutates score sources through the real services and reads the stored aggregate back from the
 * database after clearing the persistence context.
 */
@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class ScoreReaggregationIT {

	@Autowired private RaceService raceService;
	@Autowired private DriverMergeService driverMergeService;
	@Autowired private RaceLineupService raceLineupService;
	@Autowired private MatchService matchService;
	@Autowired private TestHelper testHelper;
	@Autowired private SeasonRepository seasonRepository;
	@Autowired private SeasonPhaseRepository seasonPhaseRepository;
	@Autowired private MatchRepository matchRepository;
	@Autowired private RaceRepository raceRepository;
	@Autowired private RaceLineupRepository raceLineupRepository;
	@Autowired private EntityManager entityManager;
	@Autowired private RaceScoringService raceScoringService;
    @Autowired private DriverRankingService driverRankings;
	@Autowired private SeasonPhaseService phaseService;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private Team home;
	private Team away;
	private Driver homeDriver;
	private Driver awayDriver;
	private Match match;

    @Test
    void givenScoredMatch_whenWalkoverIsSetAndCleared_thenRetainEvidenceButExcludeAndRestoreIndividualCredit() {
        var leg = createMatchWithLegs(2).getFirst(); score(leg);
        var original = stored().getHomeScore();
        var ids = raceRepository.findById(leg.getId()).orElseThrow().getResults().stream().map(org.ctc.domain.model.RaceResult::getId).toList();
        matchService.updateWalkover(match.getId(), away.getId());
        var marked = stored();
        assertThat(marked.getHomeScore()).isNull(); assertThat(marked.getAwayScore()).isNull();
        assertThat(marked.getOfficialHomeScore()).isEqualTo(81); assertThat(marked.getOfficialAwayScore()).isZero();
        var phaseId = marked.getMatchday().getPhase().getId();
        assertThat(driverRankings.calculateRankingForPhase(phaseId)).isEmpty();
        assertThat(driverRankings.calculateAlltimeRanking(List.of(marked.getMatchday().getSeason().getId()))).isEmpty();
        assertThatThrownBy(() -> raceService.saveResults(leg.getId(), List.of()))
                .isInstanceOf(BusinessRuleException.class).hasMessageContaining("team-only result");
        assertThat(raceRepository.findById(leg.getId()).orElseThrow().getResults()).extracting(org.ctc.domain.model.RaceResult::getId).containsExactlyElementsOf(ids);
        matchService.updateWalkover(match.getId(), null);
        assertThat(stored().getHomeScore()).isEqualTo(original);
        assertThat(driverRankings.calculateRankingForPhase(phaseId)).hasSize(2);
        assertThat(raceRepository.findById(leg.getId()).orElseThrow().getResults()).extracting(org.ctc.domain.model.RaceResult::getId).containsExactlyElementsOf(ids);
    }

	@Test
	void givenTheOnlyScoredLeg_whenDeleted_thenTheMatchIsUnplayedAgain() {
		// given
		var leg = createMatchWithLegs(1).getFirst();
		score(leg);
		assertThat(stored().getHomeScore()).as("fixture").isPositive();

		// when
		raceService.deleteRace(leg.getId());

		// then
		assertThat(stored().getHomeScore()).as("home score").isNull();
		assertThat(stored().getAwayScore()).as("away score").isNull();
	}

	@Test
	void givenTwoScoredLegs_whenOneIsDeleted_thenTheMatchKeepsOnlyTheSurvivingLeg() {
		// given
		var legs = createMatchWithLegs(2);
		score(legs.get(0));
		var afterFirstLeg = List.of(stored().getHomeScore(), stored().getAwayScore());
		score(legs.get(1));

		// when
		raceService.deleteRace(legs.get(1).getId());

		// then
		assertThat(List.of(stored().getHomeScore(), stored().getAwayScore()))
				.as("home and away after deleting leg 2").isEqualTo(afterFirstLeg);
	}

	@Test
	void givenAllResultsCleared_whenSaved_thenTheMatchIsUnplayedRatherThanADraw() {
		// given
		var leg = createMatchWithLegs(1).getFirst();
		score(leg);

		// when
		raceService.saveResults(leg.getId(), List.of());

		// then
		assertThat(stored().getHomeScore()).as("home score").isNull();
		assertThat(stored().getAwayScore()).as("away score").isNull();
	}

	@Test
	void givenMergedDriversWithResultsInTheSameRace_whenMerged_thenTheDroppedResultLeavesTheAggregate() {
		// given
		var leg = createMatchWithLegs(1).getFirst();
		score(leg);
		var homeBefore = stored().getHomeScore();
		assertThat(raceRepository.findById(leg.getId()).orElseThrow().getResults())
				.as("fixture: the race's results are already loaded when the merge runs").hasSize(2);

		var club = testHelper.createTeam("Test Reagg Club " + id, "Test_RGC_" + id);
		List.of(home, away).forEach(team -> entityManager.find(Team.class, team.getId()).setParentTeam(club));

		// when
		driverMergeService.merge(awayDriver.getId(), homeDriver.getId());

		// then
		assertThat(stored().getHomeScore()).as("home score").isEqualTo(homeBefore);
		assertThat(stored().getAwayScore()).as("the away driver's dropped result no longer counts").isZero();
	}

	@Test
	void givenRosterDriverMovedToTheOtherTeam_whenLineupSaved_thenHisPointsMoveWithHim() {
		// given
		var leg = createMatchWithLegs(1).getFirst();
		score(leg);
		var total = stored().getHomeScore() + stored().getAwayScore();

		// when
		raceLineupService.saveLineup(leg.getId(), Map.of(homeDriver.getId(), away.getId(), awayDriver.getId(), away.getId()));

		// then
		assertThat(stored().getHomeScore()).as("home score").isZero();
		assertThat(stored().getAwayScore()).as("away score").isEqualTo(total);
	}

	@Test
	void givenScoredGuest_whenRemovedFromTheLineup_thenHisPointsLeaveTheAggregate() {
		// given
		var leg = createMatchWithLegs(1).getFirst();
		var managed = raceRepository.findById(leg.getId()).orElseThrow();
		raceLineupRepository.save(new RaceLineup(managed, homeDriver, home));
		raceLineupRepository.save(new RaceLineup(managed, awayDriver, away, true));
		raceService.saveResults(leg.getId(), List.of(
				new RaceService.RaceResultData(homeDriver.getId(), homeDriver.getPsnId(), null, 1, 1, true),
				new RaceService.RaceResultData(awayDriver.getId(), awayDriver.getPsnId(), null, 2, 2, false)));
		var homeBefore = stored().getHomeScore();
		assertThat(raceRepository.findById(leg.getId()).orElseThrow().getResults())
				.as("fixture: the race's results are already loaded when the lineup is saved").hasSize(2);

		// when
		raceLineupService.saveLineup(leg.getId(), Map.of(homeDriver.getId(), home.getId()), Map.of());

		// then
		assertThat(stored()).extracting(Match::getHomeScore, Match::getAwayScore)
				.as("the removed guest's result no longer counts").containsExactly(homeBefore, 0);
	}

	@Test
	void givenQuickScoredMatch_whenAnUnscoredLegIsDeleted_thenTheQuickScoreStays() {
		// given
		var legs = createMatchWithLegs(2);
		raceService.quickScore(legs.get(0).getId(), 3, 1);

		// when
		raceService.deleteRace(legs.get(1).getId());

		// then
		assertThat(stored()).extracting(Match::getHomeScore, Match::getAwayScore)
				.as("a leg without results must not reset a quick score").containsExactly(3, 1);
	}

	@Test
	void givenOnlyTheReversedLegIsLeft_whenQuickScored_thenTheScoreFollowsTheSidesOfTheMatch() {
		// given
		var legs = createMatchWithLegs(2);
		var reversedLeg = legs.get(1);
		var shownHome = reversedLeg.getMatch().getHomeTeam().getId();
		raceService.deleteRace(legs.get(0).getId());

		// when
		raceService.quickScore(reversedLeg.getId(), 3, 1, shownHome);

		// then
		assertThat(stored()).extracting(Match::getHomeScore, Match::getAwayScore)
				.as("the form labels the scores by the teams of the match").containsExactly(3, 1);
	}

	@Test
	void givenAnotherLegWithResults_whenQuickScored_thenRejectedAndTheResultTotalsStay() {
		// given
		var legs = createMatchWithLegs(2);
		score(legs.get(1));
		var totals = List.of(stored().getHomeScore(), stored().getAwayScore());

		// when / then
		assertThatThrownBy(() -> raceService.quickScore(legs.get(0).getId(), 3, 1))
				.isInstanceOf(BusinessRuleException.class)
				.hasMessage("This match has driver results. Correct them instead of entering a quick score");
		assertThat(List.of(stored().getHomeScore(), stored().getAwayScore()))
				.as("the match keeps the totals of its recorded results").isEqualTo(totals);
	}

	@Test
	void givenNegativeScore_whenQuickScored_thenRejectedAndTheMatchStaysUnplayed() {
		// given
		var leg = createMatchWithLegs(1).getFirst();

		// when / then
		assertThatThrownBy(() -> raceService.quickScore(leg.getId(), 3, -1))
				.isInstanceOf(BusinessRuleException.class).hasMessage("Scores must be zero or more");
		assertThat(stored().getHomeScore()).as("home score").isNull();
	}

	@Test
	void givenWalkoverMatch_whenQuickScored_thenRejectedAndTheWalkoverStays() {
		// given
		var leg = createMatchWithLegs(1).getFirst();
		matchService.updateWalkover(match.getId(), away.getId());

		// when / then
		assertThatThrownBy(() -> raceService.quickScore(leg.getId(), 3, 1))
				.isInstanceOf(BusinessRuleException.class)
				.hasMessage("A walkover match has no score");
		assertThat(stored()).extracting(Match::getHomeScore, Match::getAwayScore, m -> m.getWalkoverTeam().getId())
				.as("the walkover keeps null scores").containsExactly(null, null, away.getId());
	}

	@Test
	void givenQuickScoredMatchWithLineupsOnly_whenDriversMerged_thenTheQuickScoreStays() {
		// given
		var leg = createMatchWithLegs(1).getFirst();
		var managed = raceRepository.findById(leg.getId()).orElseThrow();
		raceLineupRepository.save(new RaceLineup(managed, homeDriver, home));
		raceLineupRepository.save(new RaceLineup(managed, awayDriver, away));
		raceService.quickScore(leg.getId(), 3, 1);

		// when
		driverMergeService.merge(awayDriver.getId(), homeDriver.getId());

		// then
		assertThat(stored()).extracting(Match::getHomeScore, Match::getAwayScore)
				.as("a merge touching only lineups must not reset a quick score").containsExactly(3, 1);
	}

	@Test
	void givenQuickScoredMatch_whenOnlyMetadataChanges_thenTheQuickScoreStays() {
		// given
		var leg = createMatchWithLegs(1).getFirst();
		raceService.quickScore(leg.getId(), 3, 1);
		var form = new MatchForm();
		form.setStreamLink("https://example.com/test-stream");
		// when
		matchService.updateMatchEdit(match.getId(), form);
		// then
		assertThat(stored()).extracting(Match::getHomeScore, Match::getAwayScore)
				.containsExactly(3, 1);
	}

	@Test
	void givenScoredRace_whenItsScoringPointsChange_thenRejectWithoutChangingHistory() {
		// given
		var leg = createMatchWithLegs(1).getFirst();
		score(leg);
		var scoring = raceRepository.findById(leg.getId()).orElseThrow().getMatchday().getPhase().getRaceScoring();
		var previous = scoring.getRacePoints();
		// when / then
		assertThatThrownBy(() -> raceScoringService.save(scoring.getId(), scoring.getName(), "100,90,80", null, 0))
				.isInstanceOf(BusinessRuleException.class).hasMessageContaining("results");
		assertThat(scoring.getRacePoints()).isEqualTo(previous);
	}

	@Test
	void givenScoredPhase_whenItsRaceScoringIsReplaced_thenRejectWithoutChangingHistory() {
		// given
		var leg = createMatchWithLegs(1).getFirst();
		score(leg);
		var phase = raceRepository.findById(leg.getId()).orElseThrow().getMatchday().getPhase();
		// when / then
		assertThatThrownBy(() -> phaseService.update(phase.getId(), phase.getLayout(), phase.getFormat(),
				null, null, phase.getStartDate(), phase.getEndDate(), phase.getTotalRounds(), phase.getLegs(),
				phase.getEventDurationMinutes(), phase.getLabel(), phase.getSortIndex()))
				.isInstanceOf(BusinessRuleException.class).hasMessageContaining("results");
	}


    @Test
    void givenUsedScoring_whenOnlyItsNameChanges_thenPreserveThePoints() {
        // given
        var leg = createMatchWithLegs(1).getFirst();
        score(leg);
        var scoring = raceRepository.findById(leg.getId()).orElseThrow().getMatchday().getPhase().getRaceScoring();
        var previousPoints = scoring.getRacePoints();
        // when
        var saved = raceScoringService.save(scoring.getId(), "Test renamed " + id, scoring.getRacePoints(),
                scoring.getQualiPoints(), scoring.getFastestLapPoints());
        // then
        assertThat(saved.getName()).isEqualTo("Test renamed " + id);
        assertThat(saved.getRacePoints()).isEqualTo(previousPoints);
    }

	private List<Race> createMatchWithLegs(int legs) {
		Season season = testHelper.createSeason("Test_Reagg_" + id);
		home = testHelper.createTeam("Test Reagg Home " + id, "Test_RGH_" + id);
		away = testHelper.createTeam("Test Reagg Away " + id, "Test_RGA_" + id);
		season.addTeam(home);
		season.addTeam(away);
		seasonRepository.save(season);
		var regular = seasonPhaseRepository.findById(season.getPhases().getFirst().getId()).orElseThrow();
		regular.setLegs(legs);
		Matchday matchday = testHelper.createMatchdayInRegularPhase(season, "Test_Reagg MD " + id, 1);
		homeDriver = testHelper.createDriver("Test_Reagg_" + id + "_H", "Test Reagg Home Driver");
		awayDriver = testHelper.createDriver("Test_Reagg_" + id + "_A", "Test Reagg Away Driver");
		testHelper.createSeasonDriver(season, homeDriver, home);
		testHelper.createSeasonDriver(season, awayDriver, away);
		match = matchService.createMatchWithLegs(matchday, home, away, false);
		return raceRepository.findByMatchId(match.getId()).stream()
				.sorted(Comparator.comparing(Race::hasTeamOverrides))
				.toList();
	}

	private void score(Race leg) {
		var managed = raceRepository.findById(leg.getId()).orElseThrow();
		raceLineupRepository.save(new RaceLineup(managed, homeDriver, home));
		raceLineupRepository.save(new RaceLineup(managed, awayDriver, away));
		raceService.saveResults(leg.getId(), List.of(
				new RaceService.RaceResultData(homeDriver.getId(), homeDriver.getPsnId(), null, 1, 1, true),
				new RaceService.RaceResultData(awayDriver.getId(), awayDriver.getPsnId(), null, 2, 2, false)));
		entityManager.flush();
		entityManager.clear();
	}

	private Match stored() {
		entityManager.flush();
		entityManager.clear();
		return matchRepository.findById(match.getId()).orElseThrow();
	}
}
