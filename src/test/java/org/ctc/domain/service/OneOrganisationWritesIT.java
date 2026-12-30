package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.ctc.TestHelper;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceOutcome;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class OneOrganisationWritesIT {

	@Autowired private RaceLineupService raceLineupService;
	@Autowired private RaceService raceService;
	@Autowired private SeasonManagementService seasonManagementService;
	@Autowired private TestHelper testHelper;
	@Autowired private SeasonRepository seasonRepository;
	@Autowired private RaceLineupRepository lineups;
	@Autowired private RaceResultRepository results;
	@Autowired private EntityManager entityManager;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private Season season;
	private Team main;
	private Team subOne;
	private Team subTwo;
	private Team rival;
	private Driver driver;
	private Driver other;
	private Race first;
	private Race second;

	@BeforeEach
	void createSeasonWithTwoRaces() {
		season = testHelper.createSeason("Test_Writes_" + id);
		main = testHelper.createTeam("Test Writes Main " + id, "Test_WM_" + id);
		subOne = testHelper.createSubTeam("Test Writes One " + id, "Test_W1_" + id, main);
		subTwo = testHelper.createSubTeam("Test Writes Two " + id, "Test_W2_" + id, main);
		rival = testHelper.createTeam("Test Writes Rival " + id, "Test_WR_" + id);
		List.of(subOne, subTwo, rival).forEach(season::addTeam);
		season = seasonRepository.save(season);
		driver = testHelper.createDriver("Test_Writes_" + id, "Test Writes Driver");
		other = testHelper.createDriver("Test_Writes_Other_" + id, "Test Writes Other");
		first = createRace(1, subOne);
		second = createRace(2, subOne);
	}

	@Test
	void givenAResult_whenFieldedForAnotherOrganisation_thenRefusedAndNoRowChanges() {
		// given
		start(first, driver, subOne);
		field(second, other, subOne, false);

		// when / then
		assertRefused(() -> raceLineupService.saveLineup(second.getId(), Map.of(driver.getId(), rival.getId())), subOne);
		assertThat(rows(second)).containsExactly(row(other, subOne, false));
	}

	@Test
	void givenAResult_whenFieldedForASisterTeam_thenSaved() {
		// given
		start(first, driver, subTwo);

		// when
		raceLineupService.saveLineup(second.getId(), Map.of(driver.getId(), subOne.getId()));

		// then
		assertThat(rows(second)).containsExactly(row(driver, subOne, false));
	}

	@Test
	void givenAResult_whenFieldedAsAGuestOfAnotherOrganisation_thenSaved() {
		// given
		start(first, driver, subOne);

		// when
		raceLineupService.saveLineup(second.getId(), Map.of(), Map.of(driver.getId(), rival.getId()));

		// then
		assertThat(rows(second)).containsExactly(row(driver, rival, true));
	}

	@Test
	void givenAGuest_whenChangedToRoster_thenRefusedAndHeStaysAGuest() {
		// given
		start(first, driver, subOne);
		field(second, driver, rival, true);
		finish(second, driver);

		// when / then
		assertRefused(() -> raceLineupService.saveLineup(second.getId(), Map.of(driver.getId(), rival.getId())), subOne);
		assertThat(rows(second)).containsExactly(row(driver, rival, true));
	}

	@Test
	void givenTheWrongTeamInHisOnlyRace_whenCorrectedDirectly_thenSaved() {
		// given
		testHelper.createSeasonDriver(season, driver, rival);
		start(first, driver, rival);

		// when
		raceLineupService.saveLineup(first.getId(), Map.of(driver.getId(), subOne.getId()));

		// then
		assertThat(rows(first)).containsExactly(row(driver, subOne, false));
	}

	@Test
	void givenTheWrongTeamInHisOnlyRace_whenUncheckedAndThenSelectedForTheRightTeam_thenSaved() {
		// given
		testHelper.createSeasonDriver(season, driver, subOne);
		start(first, driver, rival);

		// when
		raceLineupService.saveLineup(first.getId(), Map.of());
		assertThat(rows(first)).as("after unchecking him").isEmpty();
		raceLineupService.saveLineup(first.getId(), Map.of(driver.getId(), subOne.getId()));

		// then
		assertThat(rows(first)).containsExactly(row(driver, subOne, false));
	}

	@Test
	void givenAScorerRegisteredElsewhere_whenHisRowIsRemoved_thenRefusedBecauseTheResultWouldChangeItsTeam() {
		// given
		testHelper.createSeasonDriver(season, driver, rival);
		start(first, driver, subOne);
		start(second, driver, subOne);

		// when / then
		assertRefused(() -> raceLineupService.saveLineup(second.getId(), Map.of()), subOne);
		assertThat(rows(second)).containsExactly(row(driver, subOne, false));
	}

	@Test
	void givenADriverRegisteredElsewhereWithoutAScore_whenHisRowIsRemoved_thenSaved() {
		// given
		testHelper.createSeasonDriver(season, driver, rival);
		testHelper.createSeasonDriver(season, other, rival);
		start(first, driver, subOne);
		start(first, other, subOne);
		field(second, driver, subOne, false);
		field(second, other, subOne, false);
		didNotStart(second, other);

		// when
		raceLineupService.saveLineup(second.getId(), Map.of());

		// then
		assertThat(rows(second)).as("neither a missing result nor a DNS counts for a team").isEmpty();
	}

	@Test
	void givenASeasonThatBreaksTheRule_whenRowsStayUnchanged_thenSaved() {
		// given
		breakTheRule();

		// when
		raceLineupService.saveLineup(second.getId(), Map.of(driver.getId(), rival.getId(), other.getId(), subOne.getId()));

		// then
		assertThat(rows(second)).containsExactlyInAnyOrder(row(driver, rival, false), row(other, subOne, false));
	}

	@Test
	void givenASeasonThatBreaksTheRule_whenAStartStaysInItsOrganisation_thenSaved() {
		// given
		start(first, driver, rival);
		var clubRace = createRace(3, main);
		start(clubRace, driver, subOne);

		// when
		raceLineupService.saveLineup(clubRace.getId(), Map.of(driver.getId(), subTwo.getId()));

		// then
		assertThat(rows(clubRace)).as("moved to the sister team").containsExactly(row(driver, subTwo, false));

		// when
		testHelper.createSeasonDriver(season, driver, subOne);
		raceLineupService.saveLineup(clubRace.getId(), Map.of());

		// then
		assertThat(rows(clubRace)).as("the registration keeps the result in the organisation").isEmpty();
	}

	@Test
	void givenAnUnscoredRowForASecondOrganisation_whenMovedToTheSisterTeam_thenRefused() {
		// given
		start(first, driver, rival);
		var clubRace = createRace(3, main);
		field(clubRace, driver, subOne, false);

		// when / then
		assertRefused(() -> raceLineupService.saveLineup(clubRace.getId(), Map.of(driver.getId(), subTwo.getId())), rival);
		assertThat(rows(clubRace)).as("a row without a result breaks no rule yet").containsExactly(row(driver, subOne, false));
	}

	@Test
	void givenAResultForASisterOfAReplacedTeam_whenTheRowOfTheReplacedTeamIsRemoved_thenTheSuccessorIsRefused() {
		// given
		start(first, driver, subTwo);
		start(second, driver, subOne);
		testHelper.createSeasonDriver(season, driver, replace(subOne));

		// when / then
		assertRefused(() -> raceLineupService.saveLineup(second.getId(), Map.of()), subTwo);
		assertThat(rows(second)).containsExactly(row(driver, subOne, false));
	}

	@Test
	void givenAResult_whenAnotherRaceIsScoredForASecondOrganisation_thenRefusedAndNothingIsStored() {
		// given
		start(first, driver, subOne);
		field(second, driver, rival, false);
		start(second, other, subOne);

		// when / then
		assertRefused(() -> raceService.saveResults(second.getId(), List.of(finished(other, 3), finished(driver, 1))), subOne);
		assertThat(positions(second)).containsExactly(Map.entry(other.getId(), 1));
	}

	@Test
	void givenAResult_whenAnotherRaceIsScoredByRegistration_thenRefusedAndNothingIsStored() {
		// given
		testHelper.createSeasonDriver(season, driver, rival);
		start(first, driver, subOne);

		// when / then
		assertRefused(() -> raceService.saveResults(second.getId(), List.of(finished(driver, 1))), subOne);
		assertThat(positions(second)).isEmpty();
	}

	@Test
	void givenAGuestRowOrNoTeam_whenScored_thenSaved() {
		// given
		testHelper.createSeasonDriver(season, driver, rival);
		start(first, driver, subOne);
		start(first, other, subOne);
		field(second, driver, rival, true);

		// when
		raceService.saveResults(second.getId(), List.of(finished(driver, 1), finished(other, 2)));

		// then
		assertThat(positions(second)).containsOnly(Map.entry(driver.getId(), 1), Map.entry(other.getId(), 2));
	}

	@Test
	void givenADriverOfASecondOrganisation_whenHeDidNotStart_thenSavedUntilHeIsScored() {
		// given
		start(first, driver, subOne);
		field(second, driver, rival, false);

		// when
		raceService.saveResults(second.getId(), List.of(new RaceService.RaceResultData(driver.getId(), driver.getPsnId(), null,
				0, 0, false, RaceOutcome.DNS, false, null)));

		// then
		assertThat(positions(second)).containsExactly(Map.entry(driver.getId(), 0));
		assertRefused(() -> raceService.saveResults(second.getId(), List.of(finished(driver, 1))), subOne);
		assertThat(positions(second)).as("still DNS").containsExactly(Map.entry(driver.getId(), 0));
	}

	@Test
	void givenASeasonThatBreaksTheRule_whenAnotherResultIsCorrected_thenSaved() {
		// given
		breakTheRule();

		// when
		raceService.saveResults(second.getId(), List.of(finished(driver, 1), finished(other, 4)));

		// then
		assertThat(positions(second)).containsOnly(Map.entry(driver.getId(), 1), Map.entry(other.getId(), 4));
	}

	@Test
	void givenAReplacedTeam_whenADriverOfTheSuccessorScores_thenHisRowNamesTheReplacedTeam() {
		// given
		start(first, driver, rival);
		testHelper.createSeasonDriver(season, driver, replace(rival));

		// when
		raceService.saveResults(second.getId(), List.of(finished(driver, 1)));

		// then
		assertThat(rows(second)).containsExactly(row(driver, rival, false));
	}

	/** The driver scored for one team in the first race and for its rival in the second. */
	private void breakTheRule() {
		start(first, driver, subOne);
		start(second, driver, rival);
		field(second, other, subOne, false);
		results.save(new RaceResult(second, other, 2, 2, false));
	}

	private Team replace(Team replaced) {
		var successor = testHelper.createTeam("Test Writes Next " + id, "Test_WN_" + id);
		seasonManagementService.replaceTeam(season.getId(), replaced.getId(), successor.getId(), LocalDate.of(2026, 6, 1));
		return successor;
	}

	private Race createRace(int number, Team home) {
		var matchday = testHelper.createMatchdayInRegularPhase(season, "Test_Writes MD" + number + " " + id, number);
		return testHelper.createRace(matchday, testHelper.createMatch(matchday, home, rival));
	}

	private void start(Race race, Driver starter, Team team) {
		field(race, starter, team, false);
		finish(race, starter);
	}

	private void field(Race race, Driver starter, Team team, boolean guest) {
		lineups.save(new RaceLineup(race, starter, team, guest));
	}

	private void finish(Race race, Driver starter) {
		results.save(new RaceResult(race, starter, 1, 1, false));
	}

	private void didNotStart(Race race, Driver absent) {
		var result = new RaceResult(race, absent, 0, 0, false);
		result.setOutcome(RaceOutcome.DNS);
		results.save(result);
	}

	private static RaceService.RaceResultData finished(Driver starter, int position) {
		return new RaceService.RaceResultData(starter.getId(), starter.getPsnId(), null, position, position, false);
	}

	private void assertRefused(ThrowingCallable write, Team bound) {
		entityManager.flush();
		assertThatThrownBy(write).isInstanceOf(BusinessRuleException.class).hasMessage(driver.getPsnId() + " already raced for "
				+ bound.getShortName() + " this season and cannot race for another team. The only option is a guest start in the race lineup");
	}

	private List<List<Object>> rows(Race race) {
		reload();
		return lineups.findByRaceId(race.getId()).stream()
				.map(row -> List.<Object>of(row.getDriver().getId(), row.getTeam().getId(), row.isGuest())).toList();
	}

	private static List<Object> row(Driver starter, Team team, boolean guest) {
		return List.of(starter.getId(), team.getId(), guest);
	}

	private List<Map.Entry<UUID, Integer>> positions(Race race) {
		reload();
		return results.findByRaceId(race.getId()).stream()
				.map(result -> Map.entry(result.getDriver().getId(), result.getPosition())).toList();
	}

	private void reload() {
		entityManager.flush();
		entityManager.clear();
	}
}
