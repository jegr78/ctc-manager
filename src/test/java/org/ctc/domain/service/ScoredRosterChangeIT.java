package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceOutcome;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.stats.StatsPeriod;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class ScoredRosterChangeIT {

	@Autowired private SeasonPhaseService seasonPhaseService;
	@Autowired private SeasonManagementService seasonManagementService;
	@Autowired private StandingsService standingsService;
	@Autowired private DriverService driverService;
	@Autowired private DriverMergeService driverMergeService;
	@Autowired private DriverStatsService driverStatsService;
	@Autowired private RaceService raceService;
	@Autowired private ScoringService scoringService;
	@Autowired private TestHelper testHelper;
	@Autowired private SeasonRepository seasonRepository;
	@Autowired private PhaseTeamRepository phaseTeamRepository;
	@Autowired private MatchRepository matchRepository;
	@Autowired private RaceRepository raceRepository;
	@Autowired private RaceLineupRepository raceLineupRepository;
	@Autowired private SeasonDriverRepository seasonDriverRepository;
	@Autowired private EntityManager entityManager;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private Season season;
	private SeasonPhase regular;
	private Matchday matchday;
	private Team home;
	private Team away;
	private Team idle;
	private Match match;
	private Race race;

	@BeforeEach
	void createSeasonWithOneMatch() {
		season = testHelper.createSeason("Test_ScoredRoster_" + id);
		home = testHelper.createTeam("Test Scored Roster Home " + id, "Test_SRH_" + id);
		away = testHelper.createTeam("Test Scored Roster Away " + id, "Test_SRA_" + id);
		idle = testHelper.createTeam("Test Scored Roster Idle " + id, "Test_SRI_" + id);
		List.of(home, away, idle).forEach(season::addTeam);
		season = seasonRepository.save(season);
		regular = seasonPhaseService.findRegularPhase(season.getId());
		List.of(home, away, idle).forEach(team -> phaseTeamRepository.save(new PhaseTeam(regular, team)));
		matchday = testHelper.createMatchdayInRegularPhase(season, "Test_ScoredRoster MD " + id, 1);
		match = testHelper.createMatch(matchday, home, away);
		race = testHelper.createRace(matchday, match);
	}

	@Test
	void givenAScoredMatch_whenEitherTeamLeavesTheRoster_thenRejectedAndTheStandingsStay() {
		// given
		quickScore();
		var before = table();

		for (var removed : List.of(home, away)) {
			// when / then
			assertThatThrownBy(() -> seasonPhaseService.assignTeamsToPhase(regular.getId(), rosterWithout(removed)))
					.as("removal of %s", removed.getShortName())
					.isInstanceOf(BusinessRuleException.class)
					.hasMessage(removed.getShortName() + " has 1 match in this phase, which the standings would lose. "
							+ "Replace the team in the season, or delete its matches first");
		}
		assertThat(table()).as("standings").isEqualTo(before).hasSize(2);
	}

	@Test
	void givenATeamWithoutMatches_whenItLeavesTheRoster_thenItsPlaceIsRemoved() {
		// given
		quickScore();

		// when
		seasonPhaseService.assignTeamsToPhase(regular.getId(), rosterWithout(idle));

		// then
		entityManager.flush();
		assertThat(phaseTeamRepository.findByPhaseIdAndTeamId(regular.getId(), idle.getId()))
				.as("a team without matches can leave").isEmpty();
	}

	@Test
	void givenASuccessorOfAScoredTeam_whenItLeavesTheRoster_thenRejected() {
		// given
		quickScore();
		var successor = testHelper.createTeam("Test Scored Roster Next " + id, "Test_SRN_" + id);
		seasonManagementService.replaceTeam(season.getId(), home.getId(), successor.getId(), LocalDate.of(2026, 6, 1));
		entityManager.flush();
		entityManager.clear();

		// when / then
		assertThatThrownBy(() -> seasonPhaseService.assignTeamsToPhase(regular.getId(), rosterWithout(successor)))
				.as("the successor's place carries its predecessor's match")
				.isInstanceOf(BusinessRuleException.class)
				.hasMessageStartingWith(successor.getShortName() + " has 1 match in this phase");
	}

	@Test
	void givenAGroupMatch_whenATeamChangesItsGroup_thenRejectedAndItsPlaceStays() {
		// given
		var groups = playInGroups();

		// when / then
		assertThatThrownBy(() -> seasonPhaseService.assignTeamsToPhase(regular.getId(),
				List.of(place(home, groups.getLast()), place(away, groups.getFirst()))))
				.isInstanceOf(BusinessRuleException.class)
				.hasMessage(home.getShortName() + " has 1 match in group 'Test A', which the standings would lose. "
						+ "Move its opponents too, or delete these matches first");
		assertThat(phaseTeamRepository.findByPhaseIdAndTeamId(regular.getId(), home.getId()).orElseThrow().getGroup().getId())
				.as("group of the scored team").isEqualTo(groups.getFirst().getId());
	}

	@Test
	void givenATeamOutsideItsMatchesGroup_whenItMovesIntoThatGroup_thenTheRepairIsSaved() {
		// given
		var groups = playInGroups();
		phaseTeamRepository.findByPhaseIdAndTeamId(regular.getId(), home.getId()).orElseThrow().setGroup(groups.getLast());

		// when
		seasonPhaseService.assignTeamsToPhase(regular.getId(),
				List.of(place(home, groups.getFirst()), place(away, groups.getFirst())));

		// then
		assertThat(phaseTeamRepository.findByPhaseIdAndTeamId(regular.getId(), home.getId()).orElseThrow().getGroup().getId())
				.as("the place follows the team's matches").isEqualTo(groups.getFirst().getId());
	}

	@Test
	void givenResultsWithoutLineup_whenTheDriverMovesToASisterTeam_thenTheScoredRaceKeepsItsTotals() {
		// given
		joinHomeAndAway();
		var driver = scoreWithoutLineup();
		var before = totals();

		// when
		var message = driverService.assignToSeason(driver.getId(), season.getId(), away.getId(), false);

		// then
		entityManager.flush();
		entityManager.clear();
		assertThat(totals()).as("official totals of the scored race").isEqualTo(before);
		scoringService.recomputeMatchScores(matchRepository.findById(match.getId()).orElseThrow());
		assertThat(matchRepository.findById(match.getId()).orElseThrow())
				.extracting(Match::getHomeScore, Match::getAwayScore)
				.as("the match score after the next recalculation").containsExactly(before.getFirst(), before.getLast());
		assertThat(message).as("the admin learns which races keep the old team")
				.endsWith("1 scored race keeps " + home.getShortName());
	}

	@Test
	void givenResultsWithoutLineup_whenTheDriverMovesToTheOpponent_thenRefusedAndTheTotalsStay() {
		// given
		var driver = scoreWithoutLineup();
		var before = totals();

		// when / then
		assertThatThrownBy(() -> driverService.assignToSeason(driver.getId(), season.getId(), away.getId(), true))
				.isInstanceOf(BusinessRuleException.class)
				.hasMessageStartingWith(driver.getPsnId() + " already raced for " + home.getShortName());
		reload();
		assertThat(totals()).as("official totals of the scored race").isEqualTo(before);
	}

	@Test
	void givenResultsWithoutLineup_whenTheDriverIsMergedIntoOneOfASisterTeam_thenTheScoredRaceKeepsItsTotals() {
		// given
		joinHomeAndAway();
		var driver = scoreWithoutLineup();
		var target = testHelper.createDriver("Test_SR_" + id + "_T", "Test Scored Roster Target");
		testHelper.createSeasonDriver(season, target, away);
		entityManager.flush();
		entityManager.clear();
		var before = totals();

		// when
		driverMergeService.merge(driver.getId(), target.getId());

		// then
		entityManager.flush();
		entityManager.clear();
		assertThat(totals()).as("official totals of the scored race").isEqualTo(before);
		assertThat(raceLineupRepository.findByRaceIdAndDriverId(race.getId(), target.getId()).orElseThrow().getTeam().getId())
				.as("team of the merged driver in the scored race").isEqualTo(home.getId());
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void givenDriversOfTwoOrganisations_whenMerged_thenRefusedAndNothingChanges(boolean bothScored) {
		// given
		var driver = scoreWithoutLineup();
		var target = testHelper.createDriver("Test_SR_" + id + "_T", "Test Scored Roster Target");
		testHelper.createSeasonDriver(season, target, away);
		if (bothScored) result(addRace(2), target);
		reload();
		var before = totals();

		// when / then
		assertThatThrownBy(() -> driverMergeService.merge(driver.getId(), target.getId()))
				.isInstanceOf(BusinessRuleException.class)
				.hasMessage(bothScored
						? driver.getPsnId() + " raced for " + home.getShortName() + " and " + target.getPsnId() + " for " + away.getShortName()
						+ " in " + season.getName() + ". A driver races for one organisation per season"
						: target.getPsnId() + " is registered for " + away.getShortName() + ", but " + driver.getPsnId() + " raced for "
						+ home.getShortName() + " in " + season.getName() + ". A driver races for one organisation per season");
		reload();
		assertThat(totals()).as("official totals of the scored race").isEqualTo(before);
		assertThat(raceLineupRepository.findByRaceId(race.getId())).as("lineup rows").isEmpty();
		assertThat(seasonDriverRepository.findBySeasonIdAndDriverId(season.getId(), driver.getId())).as("registration of the source").isPresent();
	}

	@Test
	void givenOnlyTheSourceIsRegistered_whenTheTargetRacedForAnotherOrganisation_thenRefused() {
		// given
		var source = scoreWithoutLineup();
		raceRepository.findById(race.getId()).orElseThrow().getResults().removeIf(row -> row.getDriver().getId().equals(source.getId()));
		var target = testHelper.createDriver("Test_SR_" + id + "_T", "Test Scored Roster Target");
		var other = addRace(2);
		raceLineupRepository.save(new RaceLineup(other, target, away));
		result(other, target);
		reload();

		// when / then
		assertThatThrownBy(() -> driverMergeService.merge(source.getId(), target.getId()))
				.isInstanceOf(BusinessRuleException.class)
				.hasMessageStartingWith(source.getPsnId() + " is registered for " + home.getShortName() + ", but " + target.getPsnId()
						+ " raced for " + away.getShortName());
	}

	@Test
	void givenAGuestStartForTheOpponent_whenMergedWithADriverOfTheOtherTeam_thenAccepted() {
		// given
		var driver = scoreWithoutLineup();
		var guest = testHelper.createDriver("Test_SR_" + id + "_G", "Test Scored Roster Guest");
		var other = addRace(2);
		raceLineupRepository.save(new RaceLineup(other, guest, away, true));
		result(other, guest);
		reload();

		// when
		driverMergeService.merge(guest.getId(), driver.getId());

		// then
		reload();
		assertThat(raceLineupRepository.findByRaceIdAndDriverId(other.getId(), driver.getId()).orElseThrow().isGuest()).isTrue();
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void givenASourceThatAlreadyBreaksTheRule_whenTheMergeAddsNoOrganisation_thenAccepted(boolean targetScored) {
		// given
		var driver = scoreWithoutLineup();
		field(driver, home, false);
		var second = addRace(2);
		raceLineupRepository.save(new RaceLineup(second, driver, away));
		result(second, driver);
		var target = testHelper.createDriver("Test_SR_" + id + "_T", "Test Scored Roster Target");
		if (targetScored) {
			testHelper.createSeasonDriver(season, target, away);
			result(addRace(3), target);
		}
		reload();
		var before = totals();

		// when
		driverMergeService.merge(driver.getId(), target.getId());

		// then
		reload();
		assertThat(totals()).as("official totals of the scored race").isEqualTo(before);
		assertThat(raceLineupRepository.findByRaceIdAndDriverId(second.getId(), target.getId()).orElseThrow().getTeam().getId())
				.isEqualTo(away.getId());
	}

	@ParameterizedTest
	@CsvSource({"true, OPEN", "false, OPEN", "true, FINISHED", "false, FINISHED", "true, DNS", "false, DNS"})
	void givenALineupRowForAnotherOrganisation_whenMergedWithAScorer_thenRefusedAndNothingChanges(boolean rowIsSource, String kind) {
		// given
		var scorer = scoreWithoutLineup();
		var fielded = testHelper.createDriver("Test_SR_" + id + "_F", "Test Scored Roster Fielded");
		var other = addRace(2);
		raceLineupRepository.save(new RaceLineup(other, fielded, away));
		if (kind.equals("FINISHED")) other.getMatch().setWalkoverTeam(home);
		if (kind.equals("DNS")) didNotStart(other, fielded);
		reload();

		// when / then
		assertThatThrownBy(() -> mergeInto(rowIsSource ? fielded : scorer, rowIsSource ? scorer : fielded))
				.isInstanceOf(BusinessRuleException.class)
				.hasMessage(fielded.getPsnId() + " is in the lineup of " + away.getShortName() + " for Test_ScoredRoster MD2 " + id + ", but "
						+ scorer.getPsnId() + " raced for " + home.getShortName() + " in " + season.getName()
						+ ". Take " + fielded.getPsnId() + " out there first");
		reload();
		assertThat(raceLineupRepository.findByRaceId(other.getId())).singleElement()
				.extracting(row -> row.getDriver().getId(), row -> row.getTeam().getId()).containsExactly(fielded.getId(), away.getId());
		assertThat(raceLineupRepository.findByRaceId(race.getId())).as("rows of the scored race").isEmpty();
		assertThat(seasonDriverRepository.findBySeasonIdAndDriverId(season.getId(), scorer.getId())).as("registration").isPresent();
	}

	@Test
	void givenADnsResultThatOnlyTheRegistrationAttributes_whenMergedIntoAScorerOfAnotherOrganisation_thenRefused() {
		// given
		var scorer = scoreWithoutLineup();
		var absent = testHelper.createDriver("Test_SR_" + id + "_F", "Test Scored Roster Fielded");
		testHelper.createSeasonDriver(season, absent, away);
		didNotStart(addRace(2), absent);
		reload();

		// when / then
		assertThatThrownBy(() -> mergeInto(absent, scorer)).isInstanceOf(BusinessRuleException.class)
				.hasMessageStartingWith(absent.getPsnId() + " is in the lineup of " + away.getShortName());
	}

	@ParameterizedTest
	@CsvSource({"true, GUEST", "false, GUEST", "true, SAME", "false, SAME", "true, SISTER", "false, SISTER"})
	void givenALineupRowTheRuleAllows_whenMergedWithAScorer_thenItIsKept(boolean rowIsSource, String kind) {
		// given
		if (kind.equals("SISTER")) joinHomeAndAway();
		var scorer = scoreWithoutLineup();
		var fielded = testHelper.createDriver("Test_SR_" + id + "_F", "Test Scored Roster Fielded");
		var other = addRace(2);
		raceLineupRepository.save(new RaceLineup(other, fielded, kind.equals("SAME") ? home : away, kind.equals("GUEST")));
		reload();
		var kept = rowIsSource ? scorer : fielded;

		// when
		mergeInto(rowIsSource ? fielded : scorer, kept);

		// then
		reload();
		assertThat(raceLineupRepository.findByRaceIdAndDriverId(other.getId(), kept.getId()).orElseThrow().getTeam().getId())
				.isEqualTo(kind.equals("SAME") ? home.getId() : away.getId());
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void givenAScorerWithARowForAnotherOrganisation_whenTheMergeAddsNoOrganisation_thenAccepted(boolean bothFielded) {
		// given
		var scorer = scoreWithoutLineup();
		var source = testHelper.createDriver("Test_SR_" + id + "_F", "Test Scored Roster Fielded");
		raceLineupRepository.save(new RaceLineup(addRace(2), scorer, away));
		if (bothFielded) raceLineupRepository.save(new RaceLineup(addRace(3), source, away));
		reload();

		// when
		mergeInto(source, scorer);

		// then
		reload();
		assertThat(raceLineupRepository.findByDriverId(scorer.getId())).hasSize(bothFielded ? 2 : 1);
	}

	@Test
	void givenAKeptRegistrationThatNeverMatchedItsResults_whenTheMergeAddsNothing_thenAccepted() {
		// given
		var source = testHelper.createDriver("Test_SR_" + id + "_S", "Test Scored Roster Source");
		var target = scoreWithoutLineup();
		field(target, home, false);
		seasonDriverRepository.findBySeasonIdAndDriverId(season.getId(), target.getId()).orElseThrow().setTeam(idle);
		reload();

		// when
		driverMergeService.merge(source.getId(), target.getId());

		// then
		reload();
		assertThat(seasonDriverRepository.findBySeasonIdAndDriverId(season.getId(), target.getId()).orElseThrow().getTeam().getId())
				.isEqualTo(idle.getId());
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void givenATargetFieldedByTheOpponentWithoutResult_whenTheScorerIsMergedIntoHim_thenTheScorersTeamStays(boolean scorerHasRow) {
		// given
		var driver = scoreWithoutLineup();
		var target = testHelper.createDriver("Test_SR_" + id + "_T", "Test Scored Roster Target");
		if (scorerHasRow) field(driver, home, false);
		field(target, away, true);
		reload();
		var before = totals();

		// when
		driverMergeService.merge(driver.getId(), target.getId());

		// then
		reload();
		assertThat(totals()).as("official totals of the scored race").isEqualTo(before);
		assertThat(raceLineupRepository.findByRaceIdAndDriverId(race.getId(), target.getId()).orElseThrow())
				.as("team and guest marker of the merged driver").extracting(row -> row.getTeam().getId(), RaceLineup::isGuest)
				.containsExactly(home.getId(), false);
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void givenAScorerWithoutTeam_whenMergedWithADriverOfTheHomeTeam_thenRejectedAndTheTotalsStay(boolean scorerIsSource) {
		// given
		var scorer = scoreWithoutLineup();
		seasonDriverRepository.delete(seasonDriverRepository.findBySeasonIdAndDriverId(season.getId(), scorer.getId()).orElseThrow());
		var other = testHelper.createDriver("Test_SR_" + id + "_T", "Test Scored Roster Target");
		testHelper.createSeasonDriver(season, other, home);
		reload();
		var before = totals();

		// when / then
		assertThatThrownBy(() -> driverMergeService.merge((scorerIsSource ? scorer : other).getId(), (scorerIsSource ? other : scorer).getId()))
				.isInstanceOf(BusinessRuleException.class)
				.hasMessage(scorer.getPsnId() + " has a result without a team in " + season.getName() + ", which would count for the team of "
						+ other.getPsnId() + ". Assign " + scorer.getPsnId() + " to a team of this season first");
		reload();
		assertThat(totals()).as("official totals of the scored race").isEqualTo(before);
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void givenARegularScorerAndAGuestRowOfTheSameTeam_whenMerged_thenTheScorerStaysRegular(boolean scorerIsSource) {
		// given
		var scorer = scoreWithoutLineup();
		var guest = testHelper.createDriver("Test_SR_" + id + "_G", "Test Scored Roster Guest");
		field(guest, home, true);
		reload();
		var before = totals();

		// when
		var kept = scorerIsSource ? guest : scorer;
		driverMergeService.merge((scorerIsSource ? scorer : guest).getId(), kept.getId());

		// then
		reload();
		assertThat(totals()).as("official totals of the scored race").isEqualTo(before);
		assertThat(raceLineupRepository.findByRaceIdAndDriverId(race.getId(), kept.getId()).filter(RaceLineup::isGuest))
				.as("guest marker of the merged driver").isEmpty();
	}

	@Test
	void givenBothDriversOfSisterTeamsScored_whenMerged_thenTheKeptResultStaysWithItsOwnTeam() {
		// given
		joinHomeAndAway();
		var driver = scoreWithoutLineup();
		var rival = seasonDriverRepository.findBySeasonIdAndTeamId(season.getId(), away.getId()).getFirst().getDriver();
		field(driver, home, false);
		reload();
		var before = totals();

		// when
		driverMergeService.merge(driver.getId(), rival.getId());

		// then
		reload();
		assertThat(totals()).as("only the dropped result leaves the totals").containsExactly(0, before.getLast());
	}

	@Test
	void givenResultsWithoutLineup_whenTheSameTeamIsAssignedAgain_thenNoLineupIsWritten() {
		// given
		var driver = scoreWithoutLineup();

		// when
		driverService.assignToSeason(driver.getId(), season.getId(), home.getId(), false);

		// then
		assertThat(raceLineupRepository.findByRaceId(race.getId())).as("lineup rows").isEmpty();
	}

	@Test
	void givenATransferredDriver_whenHeScoresForTheNewTeamWithoutLineup_thenHisSeasonTeamIsTheNewOne() {
		// given
		joinHomeAndAway();
		var driver = scoreWithoutLineup();
		driverService.assignToSeason(driver.getId(), season.getId(), away.getId(), false);
		var stored = seasonRepository.findById(season.getId()).orElseThrow();
		var period = StatsPeriod.of(stored, List.of(stored), false);
		assertThat(driverStatsService.stats(driver.getPsnId(), period).teams()).as("team before the next race")
				.containsExactly(home.getName());
		var later = testHelper.createMatchdayInRegularPhase(stored, "Test_ScoredRoster MD2 " + id, 2);
		var next = testHelper.createRace(later, testHelper.createMatch(later, home, away));
		entityManager.flush();
		entityManager.clear();

		// when
		raceService.saveResults(next.getId(), List.of(
				new RaceService.RaceResultData(driver.getId(), driver.getPsnId(), null, 1, 1, true)));

		// then
		assertThat(driverStatsService.stats(driver.getPsnId(), period).teams()).as("team after the next race")
				.containsExactly(away.getName());
	}

	private void joinHomeAndAway() {
		var club = testHelper.createTeam("Test Scored Roster Club " + id, "Test_SRC_" + id);
		home.setParentTeam(club);
		away.setParentTeam(club);
	}

	private Race addRace(int number) {
		var stored = seasonRepository.findById(season.getId()).orElseThrow();
		var day = testHelper.createMatchdayInRegularPhase(stored, "Test_ScoredRoster MD" + number + " " + id, number);
		return testHelper.createRace(day, testHelper.createMatch(day, home, away));
	}

	private void result(Race scored, Driver driver) {
		entityManager.persist(new RaceResult(scored, driver, 1, 1, false));
	}

	private void didNotStart(Race scored, Driver driver) {
		var result = new RaceResult(scored, driver, 0, 0, false);
		result.setOutcome(RaceOutcome.DNS);
		entityManager.persist(result);
	}

	private void mergeInto(Driver source, Driver target) {
		driverMergeService.merge(source.getId(), target.getId());
	}

	private void field(Driver driver, Team team, boolean guest) {
		raceLineupRepository.save(new RaceLineup(raceRepository.findById(race.getId()).orElseThrow(), driver, team, guest));
	}

	private void reload() {
		entityManager.flush();
		entityManager.clear();
	}

	private void quickScore() {
		match.setHomeScore(30);
		match.setAwayScore(10);
		matchRepository.saveAndFlush(match);
	}

	private Driver scoreWithoutLineup() {
		var driver = testHelper.createDriver("Test_SR_" + id + "_H", "Test Scored Roster Driver");
		var rival = testHelper.createDriver("Test_SR_" + id + "_A", "Test Scored Roster Rival");
		testHelper.createSeasonDriver(season, driver, home);
		testHelper.createSeasonDriver(season, rival, away);
		entityManager.flush();
		entityManager.clear();
		raceService.saveResults(race.getId(), List.of(
				new RaceService.RaceResultData(driver.getId(), driver.getPsnId(), null, 1, 1, true),
				new RaceService.RaceResultData(rival.getId(), rival.getPsnId(), null, 2, 2, false)));
		entityManager.flush();
		entityManager.clear();
		return driver;
	}

	private List<Integer> totals() {
		var scored = scoringService.calculateRaceTotals(raceRepository.findById(race.getId()).orElseThrow(), home.getId());
		return List.of(scored.home().official(), scored.away().official());
	}

	private List<SeasonPhaseGroup> playInGroups() {
		regular.setLayout(PhaseLayout.GROUPS);
		var first = seasonPhaseService.createGroup(regular.getId(), "Test A", 0);
		var second = seasonPhaseService.createGroup(regular.getId(), "Test B", 1);
		matchday.setGroup(first);
		phaseTeamRepository.findByPhaseId(regular.getId()).forEach(row -> row.setGroup(first));
		quickScore();
		return List.of(first, second);
	}

	private List<SeasonPhaseService.Assignment> rosterWithout(Team removed) {
		return phaseTeamRepository.findByPhaseId(regular.getId()).stream()
				.map(row -> new SeasonPhaseService.Assignment(row.getTeam().getId(),
						!row.getTeam().getId().equals(removed.getId()), null))
				.toList();
	}

	private static SeasonPhaseService.Assignment place(Team team, SeasonPhaseGroup group) {
		return new SeasonPhaseService.Assignment(team.getId(), true, group.getId());
	}

	private List<String> table() {
		return standingsService.calculateStandings(regular.getId(), null).stream()
				.map(row -> row.getTeam().getShortName() + " " + row.getPoints() + " " + row.getPointsRatio()).toList();
	}
}
