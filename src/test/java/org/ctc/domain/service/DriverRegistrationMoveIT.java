package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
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
class DriverRegistrationMoveIT {

	@Autowired private DriverService driverService;
	@Autowired private RaceLineupService raceLineupService;
	@Autowired private TestHelper testHelper;
	@Autowired private SeasonRepository seasonRepository;
	@Autowired private SeasonDriverRepository registrations;
	@Autowired private RaceLineupRepository lineups;
	@Autowired private RaceResultRepository results;
	@Autowired private EntityManager entityManager;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private Season season;
	private Team subOne;
	private Team subTwo;
	private Team rival;
	private Driver driver;
	private Race race;

	@BeforeEach
	void createSeasonWithOneRace() {
		season = testHelper.createSeason("Test_Move_" + id);
		var main = testHelper.createTeam("Test Move Main " + id, "Test_MM_" + id);
		subOne = testHelper.createSubTeam("Test Move One " + id, "Test_M1_" + id, main);
		subTwo = testHelper.createSubTeam("Test Move Two " + id, "Test_M2_" + id, main);
		rival = testHelper.createTeam("Test Move Rival " + id, "Test_MR_" + id);
		List.of(subOne, subTwo, rival).forEach(season::addTeam);
		season = seasonRepository.save(season);
		driver = testHelper.createDriver("Test_Move_" + id, "Test Move Driver");
		race = createRace(1);
	}

	@Test
	void givenAScoredDriver_whenHeMovesInsideTheOrganisation_thenNoConfirmationIsNeededAndTheRaceKeepsItsTeam() {
		// given
		register(subOne);
		finish(race);

		// when
		var message = move(subTwo, false);

		// then
		assertThat(registeredTeam()).isEqualTo(subTwo.getId());
		assertThat(lineups.findByRaceIdAndDriverId(race.getId(), driver.getId())).get()
				.extracting(row -> row.getTeam().getId(), RaceLineup::isGuest).as("attribution of the scored race")
				.containsExactly(subOne.getId(), false);
		assertThat(message).endsWith("1 scored race keeps " + subOne.getShortName());
	}

	@Test
	void givenAnOpenStart_whenHeMovesInsideTheOrganisation_thenHeMoves() {
		// given
		register(subOne);
		field(race, subOne, false);

		// when
		move(subTwo, false);

		// then
		assertThat(registeredTeam()).isEqualTo(subTwo.getId());
	}

	@Test
	void givenAnotherOrganisation_whenMovedWithoutConfirmation_thenRefusedAndHeStays() {
		// given
		register(subOne);

		// when / then
		assertRefused(rival, false, "Confirm that " + driver.getPsnId() + " moves from " + subOne.getShortName()
				+ " to " + rival.getShortName());
		assertThat(registeredTeam()).isEqualTo(subOne.getId());
	}

	@Test
	void givenAnotherOrganisation_whenMovedWithConfirmation_thenHeMoves() {
		// given
		register(subOne);

		// when
		var message = move(rival, true);

		// then
		assertThat(registeredTeam()).isEqualTo(rival.getId());
		assertThat(message).isEqualTo(driver.getPsnId() + " assigned to " + rival.getShortName() + " in " + season.getName());
	}

	@Test
	void givenAResult_whenMovedToAnotherOrganisation_thenRefusedEvenWhenConfirmed() {
		// given
		register(subOne);
		finish(race);
		field(createRace(2), subOne, false);

		// when / then
		for (var confirmed : List.of(true, false)) {
			assertRefused(rival, confirmed, boundMessage(subOne));
		}
		assertThat(registeredTeam()).isEqualTo(subOne.getId());
		assertThat(lineups.findByRaceIdAndDriverId(race.getId(), driver.getId())).as("no attribution row is left behind").isEmpty();
	}

	@Test
	void givenOpenStartsForTwoSisterTeams_whenMovedToAnotherOrganisation_thenRefusedWithEachTeamAndItsMatchdays() {
		// given
		register(subOne);
		field(race, subTwo, false);
		var next = createRace(2);
		field(next, subOne, false);
		field(testHelper.createRace(next.getMatchday(), next.getMatch()), subOne, false);
		var last = createRace(3);
		field(last, subTwo, false);

		// when / then
		for (var confirmed : List.of(true, false)) {
			assertRefused(rival, confirmed, driver.getPsnId() + " is in the lineup of " + subTwo.getShortName() + " for "
					+ race.getMatchday().getLabel() + ", " + last.getMatchday().getLabel() + " and of " + subOne.getShortName() + " for "
					+ next.getMatchday().getLabel() + ". Take him out there first");
		}
		assertThat(registeredTeam()).isEqualTo(subOne.getId());
	}

	@Test
	void givenARegistrationForTheMainTeam_whenAnOpenStartNamesTheSubTeam_thenTheRefusalNamesTheSubTeam() {
		// given
		register(subOne.getParentTeam());
		field(race, subOne, false);

		// when / then
		assertRefused(rival, true, driver.getPsnId() + " is in the lineup of " + subOne.getShortName() + " for "
				+ race.getMatchday().getLabel() + ". Take him out there first");
	}

	@Test
	void givenAnOpenStart_whenHeIsTakenOutFirst_thenHeMoves() {
		// given
		register(subOne);
		field(race, subOne, false);
		assertRefused(rival, true, driver.getPsnId() + " is in the lineup of " + subOne.getShortName() + " for "
				+ race.getMatchday().getLabel() + ". Take him out there first");

		// when
		raceLineupService.saveLineup(race.getId(), Map.of());
		move(rival, true);

		// then
		assertThat(registeredTeam()).isEqualTo(rival.getId());
	}

	@Test
	void givenAnOpenGuestStart_whenMovedToAnotherOrganisation_thenHeMoves() {
		// given
		register(subOne);
		field(race, subOne, true);

		// when
		move(rival, true);

		// then
		assertThat(registeredTeam()).isEqualTo(rival.getId());
	}

	@Test
	void givenAWrongTeamInHisOnlyRace_whenTheLineupIsCorrectedFirst_thenTheRegistrationFollows() {
		// given
		register(subOne);
		field(race, subOne, false);
		finish(race);
		assertRefused(rival, true, boundMessage(subOne));

		// when
		raceLineupService.saveLineup(race.getId(), Map.of(driver.getId(), rival.getId()));

		// then
		assertRefused(rival, false, "Confirm that " + driver.getPsnId() + " moves from " + subOne.getShortName()
				+ " to " + rival.getShortName());
		move(rival, true);
		assertThat(registeredTeam()).isEqualTo(rival.getId());
		assertThat(results.findByRaceIdAndDriverId(race.getId(), driver.getId())).as("his result").isPresent();
	}

	@Test
	void givenAResultWithoutRegistration_whenRegistered_thenOnlyHisOrganisationIsAccepted() {
		// given
		field(race, subOne, false);
		finish(race);

		// when / then
		assertRefused(rival, true, boundMessage(subOne));
		assertThat(registrations.findBySeasonIdAndDriverId(season.getId(), driver.getId())).isEmpty();
		move(subTwo, false);
		assertThat(registeredTeam()).isEqualTo(subTwo.getId());
	}

	private String boundMessage(Team team) {
		return driver.getPsnId() + " already raced for " + team.getShortName()
				+ " this season and cannot race for another team. The only option is a guest start in the race lineup";
	}

	private void assertRefused(Team team, boolean confirmed, String message) {
		assertThatThrownBy(() -> move(team, confirmed)).as("confirmed: %s", confirmed)
				.isInstanceOf(BusinessRuleException.class).hasMessage(message);
	}

	private String move(Team team, boolean confirmed) {
		reload();
		return driverService.assignToSeason(driver.getId(), season.getId(), team.getId(), confirmed);
	}

	private UUID registeredTeam() {
		reload();
		return registrations.findBySeasonIdAndDriverId(season.getId(), driver.getId()).orElseThrow().getTeam().getId();
	}

	private void reload() {
		entityManager.flush();
		entityManager.clear();
	}

	private void register(Team team) {
		registrations.save(new SeasonDriver(season, driver, team));
	}

	private void field(Race start, Team team, boolean guest) {
		lineups.save(new RaceLineup(start, driver, team, guest));
	}

	private void finish(Race start) {
		results.save(new RaceResult(start, driver, 1, 1, false));
	}

	private Race createRace(int number) {
		var matchday = testHelper.createMatchdayInRegularPhase(season, "Test_Move MD" + number + " " + id, number);
		return testHelper.createRace(matchday, testHelper.createMatch(matchday, subOne, rival));
	}
}
