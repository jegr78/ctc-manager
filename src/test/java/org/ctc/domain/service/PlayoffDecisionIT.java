package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.dataimport.CsvImportService;
import org.ctc.dataimport.ImportCalls;
import org.ctc.dataimport.exception.ImportRejectedException;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Drives a four-team bracket through the real services: winner rules, the lock on a decided
 * matchup, reopening with its bracket consequences, and the seeding freeze.
 */
@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class PlayoffDecisionIT {

	private static final String DECIDED = "The playoff matchup is decided. Reopen it before changing its results or lineups";

	@Autowired private PlayoffService playoffService;
	@Autowired private PlayoffSeedingService playoffSeedingService;
	@Autowired private RaceService raceService;
	@Autowired private RaceLineupService raceLineupService;
	@Autowired private DriverMergeService driverMergeService;
	@Autowired private MatchService matchService;
	@Autowired private MatchdayService matchdayService;
	@Autowired private CsvImportService csvImportService;
	@Autowired private TestHelper testHelper;
	@Autowired private SeasonRepository seasonRepository;
	@Autowired private PlayoffMatchupRepository playoffMatchupRepository;
	@Autowired private RaceRepository raceRepository;
	@Autowired private RaceLineupRepository raceLineupRepository;
	@Autowired private EntityManager entityManager;
	@Autowired private JdbcTemplate jdbcTemplate;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private Playoff playoff;
	private Team alpha;
	private Team bravo;
	private Team charlie;
	private Team delta;
	private Driver alphaDriver;
	private Driver bravoDriver;
	private PlayoffMatchup semi;
	private PlayoffMatchup otherSemi;
	private PlayoffMatchup finale;

	@BeforeEach
	void createSeededFourTeamBracket() {
		var season = testHelper.createSeason("Test_PoDecision_" + id);
		alpha = testHelper.createTeam("Test PoDecision Alpha " + id, "Test_PDA_" + id);
		bravo = testHelper.createTeam("Test PoDecision Bravo " + id, "Test_PDB_" + id);
		charlie = testHelper.createTeam("Test PoDecision Charlie " + id, "Test_PDC_" + id);
		delta = testHelper.createTeam("Test PoDecision Delta " + id, "Test_PDD_" + id);
		List.of(alpha, bravo, charlie, delta).forEach(season::addTeam);
		seasonRepository.save(season);
		playoff = playoffService.createPlayoff(season.getId(), "Test PoDecision " + id, 4);
		var matchups = playoffMatchupRepository.findByRoundPlayoffId(playoff.getId()).stream()
				.sorted(Comparator.comparing((PlayoffMatchup m) -> m.getRound().getRoundIndex())
						.thenComparing(PlayoffMatchup::getBracketPosition))
				.toList();
		semi = matchups.get(0);
		otherSemi = matchups.get(1);
		finale = matchups.get(2);
		semi.setTeam1(alpha);
		semi.setTeam2(bravo);
		otherSemi.setTeam1(charlie);
		otherSemi.setTeam2(delta);
		playoffService.setRoundLegs(semi.getRound().getId(), 2);
		alphaDriver = testHelper.createDriver("Test_PoDecision_" + id + "_A", "Test PoDecision Alpha Driver");
		bravoDriver = testHelper.createDriver("Test_PoDecision_" + id + "_B", "Test PoDecision Bravo Driver");
		testHelper.createSeasonDriver(season, alphaDriver, alpha);
		testHelper.createSeasonDriver(season, bravoDriver, bravo);
		entityManager.flush();
	}

	@Test
	void givenALegWithoutResults_whenWinnerDetermined_thenRejected() {
		// given
		score(playoffService.addRaceToMatchup(semi.getId(), null, null, null), alphaDriver, bravoDriver);
		playoffService.addRaceToMatchup(semi.getId(), null, null, null);

		// when / then
		assertThatThrownBy(() -> playoffService.determineWinner(semi.getId()))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("Every scheduled race needs results before the winner is determined");
		assertThat(stored(semi).getWinner()).as("winner").isNull();
	}

	@Test
	void givenOneScoredLegInATwoLegRound_whenWinnerDetermined_thenTheWinnerAdvancesAndTheDecisionIsRecorded() {
		// given
		score(playoffService.addRaceToMatchup(semi.getId(), null, null, null), alphaDriver, bravoDriver);
		assertThat(stored(semi).getRound().getBestOfLegs()).as("configured legs of the round").isEqualTo(2);

		// when
		playoffService.determineWinner(semi.getId());

		// then
		assertThat(stored(semi).getWinner().getId()).as("winner once every existing leg is scored").isEqualTo(alpha.getId());
		assertThat(stored(finale).getTeam1().getId()).as("advanced into the final").isEqualTo(alpha.getId());
		assertThat(stored(semi).getDecisionHistory()).as("history").contains("DECIDED " + alpha.getShortName());
	}

	@Test
	void givenDecidedMatchup_whenAWinnerIsSetAgain_thenRejected() {
		// given
		decideSemiForAlpha();

		// when / then
		assertThatThrownBy(() -> playoffService.determineWinner(semi.getId()))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("The matchup is already decided. Reopen it first");
		assertThatThrownBy(() -> playoffService.setWinnerManually(semi.getId(), bravo.getId(), "Protest upheld"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("The matchup is already decided. Reopen it first");
		assertThat(stored(semi).getWinner().getId()).as("winner").isEqualTo(alpha.getId());
	}

	@Test
	void givenDecidedMatchup_whenResultsChangeClearOrTheLegIsDeleted_thenRejected() {
		// given
		var leg = decideSemiForAlpha();

		// when / then
		assertThatThrownBy(() -> raceService.saveResults(leg.getId(), List.of(
				new RaceService.RaceResultData(bravoDriver.getId(), bravoDriver.getPsnId(), null, 1, 1, true))))
				.isInstanceOf(BusinessRuleException.class).hasMessage(DECIDED);
		assertThatThrownBy(() -> raceService.saveResults(leg.getId(), List.of()))
				.isInstanceOf(BusinessRuleException.class).hasMessage(DECIDED);
		assertThatThrownBy(() -> raceService.deleteRace(leg.getId()))
				.isInstanceOf(BusinessRuleException.class).hasMessage(DECIDED);
		assertThatThrownBy(() -> raceLineupService.saveLineup(leg.getId(), Map.of(alphaDriver.getId(), bravo.getId())))
				.isInstanceOf(BusinessRuleException.class).hasMessage(DECIDED);
		assertThatThrownBy(() -> playoffService.addRaceToMatchup(semi.getId(), null, null, null))
				.isInstanceOf(IllegalStateException.class).hasMessage("The matchup is already decided. Reopen it first");
	}

	@Test
	void givenDecidedMatchup_whenUnchangedResultsOrLineupAreSavedAgain_thenStillRejected() {
		// given
		var leg = decideSemiForAlpha();

		// when / then
		assertThatThrownBy(() -> raceService.saveResults(leg.getId(), List.of(
				new RaceService.RaceResultData(alphaDriver.getId(), alphaDriver.getPsnId(), null, 1, 1, true),
				new RaceService.RaceResultData(bravoDriver.getId(), bravoDriver.getPsnId(), null, 2, 2, false))))
				.as("a resave that keeps the totals is still a result change")
				.isInstanceOf(BusinessRuleException.class).hasMessage(DECIDED);
		assertThatThrownBy(() -> raceLineupService.saveLineup(leg.getId(),
				Map.of(alphaDriver.getId(), alpha.getId(), bravoDriver.getId(), bravo.getId())))
				.as("an unchanged lineup is still a lineup change")
				.isInstanceOf(BusinessRuleException.class).hasMessage(DECIDED);
	}

	@Test
	void givenDecidedMatchupWithTwoLegs_whenOnlyThePsnIdChanges_thenBothLegsShowIt() {
		// given
		var leg = decideSemiForAlpha();
		var secondLeg = new Race();
		secondLeg.setMatchday(leg.getMatchday());
		secondLeg.setPlayoffMatchup(playoffMatchupRepository.findById(semi.getId()).orElseThrow());
		raceRepository.save(secondLeg);
		raceLineupRepository.save(new RaceLineup(secondLeg, alphaDriver, alpha));
		entityManager.flush();
		entityManager.clear();
		entityManager.find(Driver.class, alphaDriver.getId()).addAlias("Test_PoDecision_Former_" + id);
		entityManager.flush();

		// when
		raceLineupService.saveLineup(leg.getId(), Map.of(alphaDriver.getId(), alpha.getId(), bravoDriver.getId(), bravo.getId()),
				Map.of(), Map.of(alphaDriver.getId(), java.util.Set.of("Test_PoDecision_Former_" + id)));
		entityManager.flush();
		entityManager.clear();

		// then
		for (var raceId : List.of(leg.getId(), secondLeg.getId())) {
			assertThat(raceLineupRepository.findByRaceIdAndDriverId(raceId, alphaDriver.getId()).orElseThrow().shownPsnId())
					.isEqualTo("Test_PoDecision_Former_" + id);
		}
	}

	@Test
	void givenDecidedMatchup_whenItsMatchOrMatchdayIsDeleted_thenRejected() {
		// given
		var leg = decideSemiForAlpha();
		var match = attachMatch(leg);

		// when / then
		assertThatThrownBy(() -> matchService.deleteMatch(match.getId()))
				.isInstanceOf(BusinessRuleException.class).hasMessage(DECIDED);
		assertThatThrownBy(() -> matchdayService.deleteMatchday(leg.getMatchday().getId()))
				.isInstanceOf(BusinessRuleException.class).hasMessage(DECIDED);
	}

	@Test
	void givenDecidedMatchup_whenACsvImportWouldOverwriteItsLeg_thenRejected() throws Exception {
		// given
		var leg = decideSemiForAlpha();
		attachMatch(leg);
		var csv = """
				Team,PSN ID,Position,Quali,FL
				%s,%s,1,1,true
				%s,%s,2,2,false
				""".formatted(alpha.getShortName(), bravoDriver.getPsnId(), bravo.getShortName(), alphaDriver.getPsnId());
		var metadata = new CsvImportService.ImportMetadata(playoff.getPhase().getSeason().getId(), null, null, null,
				leg.getPlayoffMatchup().getId(), leg.getMatchday().getId());
		var preview = csvImportService.parseAndPreview(
				new java.io.ByteArrayInputStream(csv.getBytes(java.nio.charset.StandardCharsets.UTF_8)), metadata);

		// when / then
		assertThatThrownBy(() -> ImportCalls.execute(csvImportService, List.of(preview), Map.of(), java.util.Set.of(), true))
				.isInstanceOf(ImportRejectedException.class)
				.satisfies(ex -> assertThat(((ImportRejectedException) ex).getErrors()).contains(DECIDED));
	}

	@Test
	void givenReasonWithLineBreaks_whenStored_thenTheHistoryKeepsOneLinePerDecision() {
		// given
		playoffService.addRaceToMatchup(semi.getId(), null, null, null);

		// when
		playoffService.setWinnerManually(semi.getId(), alpha.getId(),
				"Withdrawal\n2026-09-30T12:00:00Z DECIDED " + bravo.getShortName());

		// then
		assertThat(stored(semi).getDecisionHistory().lines()).as("a reason cannot forge a history entry").hasSize(1);
	}

	@Test
	void givenDecidedMatchup_whenAMergeWouldDropAResult_thenRejected() {
		// given
		var club = testHelper.createTeam("Test PoDecision Club " + id, "Test_PDK_" + id);
		alpha.setParentTeam(club);
		bravo.setParentTeam(club);
		decideSemiForAlpha();

		// when / then
		assertThatThrownBy(() -> driverMergeService.merge(bravoDriver.getId(), alphaDriver.getId()))
				.isInstanceOf(BusinessRuleException.class).hasMessage(DECIDED);
	}

	@Test
	void givenWinnerContraryToTheScores_whenSetWithoutReason_thenRejectedAndWithReasonAccepted() {
		// given
		score(playoffService.addRaceToMatchup(semi.getId(), null, null, null), alphaDriver, bravoDriver);

		// when / then
		assertThatThrownBy(() -> playoffService.setWinnerManually(semi.getId(), bravo.getId(), " "))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("A winner that is not the points leader of all scheduled races needs a reason");
		playoffService.setWinnerManually(semi.getId(), bravo.getId(), "Alpha disqualified for an illegal car");
		var stored = stored(semi);
		assertThat(stored.getWinner().getId()).as("winner").isEqualTo(bravo.getId());
		assertThat(stored.getDecisionReason()).as("reason").isEqualTo("Alpha disqualified for an illegal car");
		assertThat(stored.getHomeScore()).as("race points are preserved").isGreaterThan(stored.getAwayScore());
	}

	@Test
	void givenAnUnscoredLeg_whenAWinnerIsSetWithoutReason_thenRejected() {
		// given
		score(playoffService.addRaceToMatchup(semi.getId(), null, null, null), alphaDriver, bravoDriver);
		playoffService.addRaceToMatchup(semi.getId(), null, null, null);

		// when / then
		assertThatThrownBy(() -> playoffService.setWinnerManually(semi.getId(), alpha.getId(), null))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("A winner that is not the points leader of all scheduled races needs a reason");
		playoffService.setWinnerManually(semi.getId(), alpha.getId(), "Bravo withdrew before leg 2");
		assertThat(stored(semi).getWinner().getId()).as("early decision with reason").isEqualTo(alpha.getId());
	}

	@Test
	void givenDecidedMatchupWithAnUnplayedSuccessor_whenReopened_thenAdvancementAndSuccessorLineupsAreRevoked() {
		// given
		decideSemiForAlpha();
		otherSemiDecidedForCharlie();
		var finalLeg = playoffService.addRaceToMatchup(finale.getId(), null, null, null);
		raceLineupRepository.save(new RaceLineup(raceRepository.findById(finalLeg.getId()).orElseThrow(), alphaDriver, alpha));

		// when
		playoffService.reopen(semi.getId(), "Scoring error in leg 1");

		// then
		var reopened = stored(semi);
		assertThat(reopened.getWinner()).as("winner").isNull();
		assertThat(reopened.getDecisionHistory()).as("history keeps the previous decision")
				.contains("DECIDED " + alpha.getShortName())
				.contains("REOPENED " + alpha.getShortName())
				.contains("Scoring error in leg 1");
		assertThat(raceRepository.findByPlayoffMatchupId(semi.getId()).getFirst().getResults())
				.as("the matchup's results are kept").hasSize(2);
		var successor = stored(finale);
		assertThat(successor.getTeam1()).as("obsolete advancement").isNull();
		assertThat(successor.getTeam2().getId()).as("the other semi's advancement stays").isEqualTo(charlie.getId());
		assertThat(raceLineupRepository.findByRaceId(finalLeg.getId())).as("lineups of the revoked team").isEmpty();
		assertThat(raceRepository.findById(finalLeg.getId())).as("the successor's schedule stays").isPresent();
	}

	@Test
	void givenSuccessorWithResults_whenReopened_thenRejected() {
		// given
		decideSemiForAlpha();
		otherSemiDecidedForCharlie();
		var charlieDriver = testHelper.createDriver("Test_PoDecision_" + id + "_C", "Test PoDecision Charlie Driver");
		score(playoffService.addRaceToMatchup(finale.getId(), null, null, null), alphaDriver, charlieDriver);

		// when / then
		assertThatThrownBy(() -> playoffService.reopen(semi.getId(), "Scoring error in leg 1"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("A later matchup already has results or a winner. This needs a bracket correction");
		assertThat(stored(semi).getWinner().getId()).as("winner").isEqualTo(alpha.getId());
	}

	@Test
	void givenDecidedMatchup_whenReopenedWithoutReason_thenRejected() {
		// given
		decideSemiForAlpha();

		// when / then
		assertThatThrownBy(() -> playoffService.reopen(semi.getId(), ""))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("Reopening a matchup needs a reason");
	}

	@Test
	void givenAMatchupWithResults_whenSeedingChanges_thenRejected() {
		// given
		score(playoffService.addRaceToMatchup(semi.getId(), null, null, null), alphaDriver, bravoDriver);

		// when / then
		assertThatThrownBy(() -> playoffSeedingService.seedTeam(otherSemi.getId(), alpha.getId(), 1))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("Seeding is frozen once a playoff matchup has results or a winner");
		assertThatThrownBy(() -> playoffSeedingService.autoSeedBracket(playoff.getId()))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("Seeding is frozen once a playoff matchup has results or a winner");
	}

	@Test
	void givenRoundAlreadySetToOneRace_whenOneOfTwoRacesIsDeleted_thenTheRemainingRaceLosesItsNumber() {
		// given
		var first = playoffService.addRaceToMatchup(semi.getId(), null, null, null);
		var second = playoffService.addRaceToMatchup(semi.getId(), null, null, null);
		entityManager.flush();
		entityManager.clear();
		playoffService.setRoundLegs(semi.getRound().getId(), 1);
		assertThat(label(second)).as("label while both races exist").endsWith(" - Race 2");

		// when
		raceService.deleteRace(first.getId());
		entityManager.flush();
		entityManager.clear();

		// then
		assertThat(label(second)).as("label of the only race").isEqualTo(semi.getRound().getLabel() + " 1");
	}

	@Test
	void givenRoundAlreadySetToOneRace_whenTheMatchdayOfOneRaceIsDeleted_thenTheRemainingRaceLosesItsNumber() {
		// given
		var first = playoffService.addRaceToMatchup(semi.getId(), null, null, null);
		var second = playoffService.addRaceToMatchup(semi.getId(), null, null, null);
		entityManager.flush();
		entityManager.clear();
		playoffService.setRoundLegs(semi.getRound().getId(), 1);

		// when
		matchdayService.deleteMatchday(first.getMatchday().getId());
		entityManager.flush();
		entityManager.clear();

		// then
		assertThat(label(second)).as("label of the only race").isEqualTo(semi.getRound().getLabel() + " 1");
	}

	@Test
	void givenRoundAlreadySetToOneRace_whenTheMatchOfOneRaceIsDeleted_thenTheRemainingRaceLosesItsNumber() {
		// given
		var first = playoffService.addRaceToMatchup(semi.getId(), null, null, null);
		var second = playoffService.addRaceToMatchup(semi.getId(), null, null, null);
		var match = attachMatch(first);
		entityManager.flush();
		entityManager.clear();
		playoffService.setRoundLegs(semi.getRound().getId(), 1);

		// when
		matchService.deleteMatch(match.getId());
		entityManager.flush();
		entityManager.clear();

		// then
		assertThat(label(second)).as("label of the only race").isEqualTo(semi.getRound().getLabel() + " 1");
	}

	@Test
	void givenRoundWithTwoRaces_whenOneOfThemIsDeleted_thenTheRemainingRaceKeepsItsNumber() {
		// given
		var first = playoffService.addRaceToMatchup(semi.getId(), null, null, null);
		var second = playoffService.addRaceToMatchup(semi.getId(), null, null, null);
		entityManager.flush();
		entityManager.clear();

		// when
		raceService.deleteRace(first.getId());
		entityManager.flush();
		entityManager.clear();

		// then
		assertThat(label(second)).as("label while the round plans two races").endsWith(" - Race 2");
	}

	@Test
	void givenMatchdayNamedByHand_whenTheOtherRaceIsDeleted_thenTheNameStays() {
		// given
		var first = playoffService.addRaceToMatchup(semi.getId(), null, null, null);
		var second = playoffService.addRaceToMatchup(semi.getId(), null, null, null);
		second.getMatchday().setLabel("Test Night " + id + " - Race 2");
		entityManager.flush();
		entityManager.clear();
		playoffService.setRoundLegs(semi.getRound().getId(), 1);

		// when
		raceService.deleteRace(first.getId());
		entityManager.flush();
		entityManager.clear();

		// then
		assertThat(label(second)).isEqualTo("Test Night " + id + " - Race 2");
	}

	@Test
	void givenOnlyRaceDecidedByTieBreak_whenTheNumberOfRacesChanges_thenTheStoredReasonFollows() {
		// given
		decideSemiForAlpha();
		var decided = stored(semi);
		decided.setDecidedByTieBreak(true);
		decided.setDecisionReason("Tie-break: winner of race 1");

		// when / then
		playoffService.setRoundLegs(semi.getRound().getId(), 1);
		assertThat(stored(semi).getDecisionReason()).as("one race").isEqualTo("Tie-break: winner of the race");
		playoffService.setRoundLegs(semi.getRound().getId(), 2);
		assertThat(stored(semi).getDecisionReason()).as("two races").isEqualTo("Tie-break: winner of race 1");
	}

	@Test
	void givenReasonGivenByHand_whenTheNumberOfRacesChanges_thenTheReasonStays() {
		// given
		decideSemiForAlpha();
		var decided = stored(semi);
		decided.setDecisionReason("Tie-break: winner of race 1");

		// when
		playoffService.setRoundLegs(semi.getRound().getId(), 1);

		// then
		assertThat(stored(semi).getDecisionReason()).isEqualTo("Tie-break: winner of race 1");
	}

	@Test
	void givenRemainingRaceWithoutNumber_whenRoundGetsTwoRacesAgain_thenBothAreNumberedInOrder() {
		// given
		var first = playoffService.addRaceToMatchup(semi.getId(), null, null, null);
		var second = playoffService.addRaceToMatchup(semi.getId(), null, null, null);
		clear();
		playoffService.setRoundLegs(semi.getRound().getId(), 1);
		raceService.deleteRace(first.getId());
		clear();

		// when
		playoffService.setRoundLegs(semi.getRound().getId(), 2);
		var added = playoffService.addRaceToMatchup(semi.getId(), null, null, null);
		clear();

		// then
		assertThat(label(second)).as("remaining race").isEqualTo(semi.getRound().getLabel() + " 1 - Race 1");
		assertThat(label(added)).as("added race").isEqualTo(semi.getRound().getLabel() + " 1 - Race 2");
		assertThat(sortIndex(second)).as("sort order, which numbers races without a start time").isLessThan(sortIndex(added));
	}

	@Test
	void givenRemainingRaceWithoutNumber_whenItsMatchdayHasASortOrderSetByHand_thenTheSortOrderStays() {
		// given
		var first = playoffService.addRaceToMatchup(semi.getId(), null, null, null);
		var second = playoffService.addRaceToMatchup(semi.getId(), null, null, null);
		second.getMatchday().setSortIndex(555);
		clear();
		playoffService.setRoundLegs(semi.getRound().getId(), 1);

		// when
		raceService.deleteRace(first.getId());
		clear();

		// then
		assertThat(sortIndex(second)).isEqualTo(555);
	}

	@Test
	void givenTwoRaces_whenACsvImportHasOneScorecardWithoutAChosenRace_thenRejectedAndBothRacesStay() throws Exception {
		// given
		var first = playoffService.addRaceToMatchup(semi.getId(), null, null, null);
		var second = playoffService.addRaceToMatchup(semi.getId(), null, null, null);
		var match = attachMatch(first);
		var other = raceRepository.findById(second.getId()).orElseThrow();
		other.setMatchday(raceRepository.findById(first.getId()).orElseThrow().getMatchday());
		other.setMatch(entityManager.find(org.ctc.domain.model.Match.class, match.getId()));
		clear();
		playoffService.setRoundLegs(semi.getRound().getId(), 1);
		clear();
		var csv = """
				Team,PSN ID,Position,Quali,FL
				%s,%s,1,1,true
				%s,%s,2,2,false
				""".formatted(alpha.getShortName(), alphaDriver.getPsnId(), bravo.getShortName(), bravoDriver.getPsnId());
		var matchday = raceRepository.findById(first.getId()).orElseThrow().getMatchday();
		assertThat(matchday.getLabel()).as("before the import").endsWith(" - Race 1");
		var metadata = new CsvImportService.ImportMetadata(playoff.getPhase().getSeason().getId(), null, null, null,
				semi.getId(), matchday.getId());
		var preview = csvImportService.parseAndPreview(
				new java.io.ByteArrayInputStream(csv.getBytes(java.nio.charset.StandardCharsets.UTF_8)), metadata);

		// when
		assertThatThrownBy(() -> ImportCalls.execute(csvImportService, List.of(preview), Map.of(), java.util.Set.of(), true))
				.isInstanceOf(org.ctc.dataimport.exception.ImportRejectedException.class).hasMessageContaining("Choose the race");
		clear();

		// then
		assertThat(raceRepository.findByPlayoffMatchupId(semi.getId())).extracting(Race::getId)
				.containsExactlyInAnyOrder(first.getId(), second.getId());
	}

	@Test
	void givenDecisionByTieBreak_whenTheNumberOfRacesChanges_thenOnlyTheCurrentDecisionInTheHistoryFollows() {
		// given
		decideSemiForAlpha();
		var decided = stored(semi);
		decided.setDecidedByTieBreak(true);
		decided.setDecisionReason("Tie-break: winner of race 1");
		decided.setDecisionHistory("A DECIDED X, reason: Tie-break: winner of race 2\nB DECIDED Y, reason: Tie-break: winner of race 1");

		// when
		playoffService.setRoundLegs(semi.getRound().getId(), 1);

		// then
		assertThat(stored(semi).getDecisionHistory()).isEqualTo(
				"A DECIDED X, reason: Tie-break: winner of race 2\nB DECIDED Y, reason: Tie-break: winner of the race");
	}

	@Test
	void givenPickWindowChangedMeanwhile_whenTheRemainingRaceIsRenamed_thenThePickWindowStays() {
		// given
		var first = playoffService.addRaceToMatchup(semi.getId(), null, null, null);
		var second = playoffService.addRaceToMatchup(semi.getId(), null, null, null);
		raceRepository.findById(second.getId()).orElseThrow().setMatchday(first.getMatchday());
		clear();
		playoffService.setRoundLegs(semi.getRound().getId(), 1);
		clear();
		var matchday = raceRepository.findById(first.getId()).orElseThrow().getMatchday();
		assertThat(matchday.getScheduledWeekend()).as("value read before the change").isNull();
		jdbcTemplate.update("UPDATE matchdays SET scheduled_weekend = 'Weekend 7' WHERE id = ?", matchday.getId());

		// when
		raceService.deleteRace(first.getId());
		clear();

		// then
		assertThat(label(second)).isEqualTo(semi.getRound().getLabel() + " 1");
		assertThat(raceRepository.findById(second.getId()).orElseThrow().getMatchday().getScheduledWeekend()).isEqualTo("Weekend 7");
	}

	private void clear() {
		entityManager.flush();
		entityManager.clear();
	}

	private int sortIndex(Race race) {
		return raceRepository.findById(race.getId()).orElseThrow().getMatchday().getSortIndex();
	}

	private String label(Race race) {
		return raceRepository.findById(race.getId()).orElseThrow().getMatchday().getLabel();
	}

	private Race decideSemiForAlpha() {
		var leg = playoffService.addRaceToMatchup(semi.getId(), null, null, null);
		score(leg, alphaDriver, bravoDriver);
		playoffService.determineWinner(semi.getId());
		entityManager.flush();
		entityManager.clear();
		return leg;
	}

	private org.ctc.domain.model.Match attachMatch(Race leg) {
		var managed = raceRepository.findById(leg.getId()).orElseThrow();
		var match = testHelper.createMatch(managed.getMatchday(), alpha, bravo);
		managed.setMatch(match);
		raceRepository.saveAndFlush(managed);
		entityManager.clear();
		return match;
	}

	private void otherSemiDecidedForCharlie() {
		playoffService.addRaceToMatchup(otherSemi.getId(), null, null, null);
		playoffService.setWinnerManually(otherSemi.getId(), charlie.getId(), "Delta withdrew");
		entityManager.flush();
		entityManager.clear();
	}

	private void score(Race leg, Driver winnerDriver, Driver loserDriver) {
		var managed = raceRepository.findById(leg.getId()).orElseThrow();
		var matchup = playoffMatchupRepository.findById(managed.getPlayoffMatchup().getId()).orElseThrow();
		raceLineupRepository.save(new RaceLineup(managed, winnerDriver, matchup.getTeam1()));
		raceLineupRepository.save(new RaceLineup(managed, loserDriver, matchup.getTeam2()));
		raceService.saveResults(leg.getId(), List.of(
				new RaceService.RaceResultData(winnerDriver.getId(), winnerDriver.getPsnId(), null, 1, 1, true),
				new RaceService.RaceResultData(loserDriver.getId(), loserDriver.getPsnId(), null, 2, 2, false)));
		entityManager.flush();
		entityManager.clear();
	}

	private PlayoffMatchup stored(PlayoffMatchup matchup) {
		entityManager.flush();
		entityManager.clear();
		return playoffMatchupRepository.findById(matchup.getId()).orElseThrow();
	}
}
