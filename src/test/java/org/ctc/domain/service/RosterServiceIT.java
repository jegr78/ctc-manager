package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.LineupActorKind;
import org.ctc.domain.model.LineupPayload;
import org.ctc.domain.model.LineupPayload.Entry;
import org.ctc.domain.model.LineupSubmission;
import org.ctc.domain.model.LineupSubmissionRevision;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceOutcome;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.LineupSubmissionRepository;
import org.ctc.domain.repository.LineupSubmissionRevisionRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.service.RosterService.Removal;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class RosterServiceIT {

	@Autowired private RosterService roster;
	@Autowired private DriverService driverService;
	@Autowired private TestHelper testHelper;
	@Autowired private SeasonRepository seasonRepository;
	@Autowired private SeasonDriverRepository registrations;
	@Autowired private RaceLineupRepository lineups;
	@Autowired private RaceResultRepository results;
	@Autowired private LineupSubmissionRepository submissions;
	@Autowired private LineupSubmissionRevisionRepository revisions;
	@Autowired private EntityManager entityManager;

	private enum Naming {
		DRIVER, ALIAS, CURRENT_PSN_ID
	}

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private final String alias = "T-old-" + id;
	private Season season;
	private Team main;
	private Team subOne;
	private Team subTwo;
	private Team rival;
	private Driver driver;
	private Driver other;
	private Race race;

	@BeforeEach
	void createSeasonWithOneRace() {
		season = testHelper.createSeason("Test_Roster_" + id);
		main = testHelper.createTeam("Test Roster Main " + id, "Test_RM_" + id);
		subOne = testHelper.createSubTeam("Test Roster One " + id, "Test_R1_" + id, main);
		subTwo = testHelper.createSubTeam("Test Roster Two " + id, "Test_R2_" + id, main);
		rival = testHelper.createTeam("Test Roster Rival " + id, "Test_RR_" + id);
		List.of(subOne, subTwo, rival).forEach(season::addTeam);
		season = seasonRepository.save(season);
		driver = testHelper.createDriver("T-now-" + id, "Test Roster Driver");
		driver.addAlias(alias);
		other = testHelper.createDriver("Test_Roster_Other_" + id, "Test Roster Other");
		race = createRace(1);
	}

	@Test
	void givenNoResult_whenRemoved_thenDeregisteredAndFreeForAnotherOrganisation() {
		// given
		register(main);
		assertThat(roster.removal(season, driver.getId())).isEqualTo(Removal.DEREGISTER);

		// when
		var message = remove(Removal.DEREGISTER);

		// then
		assertThat(message).isEqualTo(driver.getPsnId() + " left " + season.getDisplayLabel());
		assertThat(registration()).isEmpty();
		driverService.assignToSeason(driver.getId(), season.getId(), rival.getId(), false);
		assertThat(registration()).get().extracting(row -> row.getTeam().getId()).isEqualTo(rival.getId());
	}

	@Test
	void givenOnlyADnsWithoutRow_whenRemoved_thenDeregisteredAndTheRaceKeepsHisTeam() {
		// given
		register(subOne);
		finish(race, driver, RaceOutcome.DNS);

		// when
		remove(Removal.DEREGISTER);

		// then
		assertThat(registration()).isEmpty();
		assertThat(lineups.findByRaceIdAndDriverId(race.getId(), driver.getId())).get()
				.extracting(row -> row.getTeam().getId(), RaceLineup::isGuest).containsExactly(subOne.getId(), false);
	}

	@Test
	void givenOnlyAGuestStartForAnotherTeam_whenRemoved_thenDeregistered() {
		// given
		register(main);
		lineups.save(new RaceLineup(race, driver, rival, true));
		finish(race, driver, RaceOutcome.FINISHED);

		// when
		remove(Removal.DEREGISTER);

		// then
		assertThat(registration()).isEmpty();
	}

	@Test
	void givenADnf_whenRemoved_thenDeactivatedAndStillBoundToHisOrganisation() {
		// given
		register(main);
		finish(race, driver, RaceOutcome.DNF);
		assertThat(roster.removal(season, driver.getId())).isEqualTo(Removal.DEACTIVATE);

		// when
		var message = remove(Removal.DEACTIVATE);

		// then
		assertThat(message).isEqualTo(driver.getPsnId() + " is no longer active in " + season.getDisplayLabel());
		assertThat(registration()).get().extracting(SeasonDriver::isInRoster).isEqualTo(false);
		assertThatThrownBy(() -> driverService.assignToSeason(driver.getId(), season.getId(), rival.getId(), true))
				.isInstanceOf(BusinessRuleException.class)
				.hasMessageStartingWith(driver.getPsnId() + " already raced for " + main.getShortName());
		assertThat(registration()).get().extracting(SeasonDriver::isInRoster)
				.as("a refused move does not bring him back").isEqualTo(false);
	}

	@Test
	void givenALineupRowInAnUnfinishedRace_whenRemoved_thenRefusedAndNothingChanges() {
		// given
		register(main);
		lineups.save(new RaceLineup(race, driver, subOne));

		// when / then
		assertRefusedForLineupOf(subOne, Removal.DEREGISTER);
		assertThat(lineups.findByRaceIdAndDriverId(race.getId(), driver.getId())).isPresent();
	}

	@Test
	void givenABoundDriverInAnUnfinishedRace_whenRemoved_thenRefusedAndHeStaysInTheRoster() {
		// given
		register(main);
		finish(race, driver, RaceOutcome.FINISHED);
		race = createRace(2);
		lineups.save(new RaceLineup(race, driver, subOne));

		// when / then
		assertRefusedForLineupOf(subOne, Removal.DEACTIVATE);
	}

	@ParameterizedTest
	@EnumSource(Naming.class)
	void givenOnlyTheLatestSubmittedLineupOfASisterTeam_whenRemoved_thenRefused(Naming naming) {
		// given
		register(subOne);
		submit(subTwo, Entry.known(other));
		submit(subTwo, switch (naming) {
			case DRIVER -> Entry.known(driver);
			case ALIAS -> Entry.proposal(alias.toUpperCase(), null);
			case CURRENT_PSN_ID -> Entry.proposal(driver.getPsnId().toUpperCase(), null);
		});

		// when / then
		assertRefused(" is in the submitted lineup of " + subTwo.getShortName() + " for " + race.getMatchday().getLabel()
				+ ". Correct it first", Removal.DEREGISTER);
	}

	@Test
	void givenAStoredRowAndASubmittedLineupOfASisterTeam_whenRemoved_thenTheRefusalNamesBothTeams() {
		// given
		register(main);
		lineups.save(new RaceLineup(race, driver, subOne));
		submit(subTwo, Entry.known(driver));

		// when / then
		var matchday = race.getMatchday().getLabel();
		assertRefused(" is in the lineup of " + subOne.getShortName() + " for " + matchday + " and of " + subTwo.getShortName()
				+ " for " + matchday + ". Take him out there first", Removal.DEREGISTER);
	}

	@Test
	void givenOnlyAnOlderRevision_whenRemoved_thenDeregistered() {
		// given
		register(main);
		submit(subOne, Entry.known(driver));
		submit(subOne, Entry.known(other));

		// when
		remove(Removal.DEREGISTER);

		// then
		assertThat(registration()).isEmpty();
	}

	@Test
	void givenOnlyLineupsOfAFinishedRace_whenRemoved_thenDeregistered() {
		// given
		register(main);
		lineups.save(new RaceLineup(race, driver, subOne));
		submit(subOne, Entry.known(driver));
		finish(race, other, RaceOutcome.FINISHED);

		// when
		remove(Removal.DEREGISTER);

		// then
		assertThat(registration()).isEmpty();
	}

	@Test
	void givenASubmittedLineupOfAnotherOrganisation_whenRemoved_thenDeregistered() {
		// given
		register(main);
		submit(rival, Entry.known(driver));

		// when
		remove(Removal.DEREGISTER);

		// then
		assertThat(registration()).isEmpty();
	}

	@Test
	void givenAResultSinceThePageWasShown_whenRemoved_thenRefusedAndNothingChanges() {
		// given
		register(main);
		finish(race, driver, RaceOutcome.FINISHED);

		// when / then
		assertThatThrownBy(() -> remove(Removal.DEREGISTER)).isInstanceOf(BusinessRuleException.class)
				.hasMessage("The situation of " + driver.getPsnId() + " changed. Check again what a removal does");
		assertThat(registration()).get().extracting(SeasonDriver::isInRoster).isEqualTo(true);
	}

	@Test
	void givenNoBindingResult_whenRemovedAsDeactivation_thenRefusedAndNothingChanges() {
		// given
		register(main);

		// when / then
		assertThatThrownBy(() -> remove(Removal.DEACTIVATE)).isInstanceOf(BusinessRuleException.class)
				.hasMessage("The situation of " + driver.getPsnId() + " changed. Check again what a removal does");
		assertThat(registration()).get().extracting(SeasonDriver::isInRoster).isEqualTo(true);
	}

	@Test
	void givenADeactivatedDriver_whenBroughtBack_thenHeIsInTheRoster() {
		// given
		register(subOne).setInRoster(false);
		reload();

		// when
		var message = roster.bringBack(driver.getId(), season.getId());

		// then
		assertThat(message).isEqualTo(driver.getPsnId() + " is in the roster of " + subOne.getShortName() + " again");
		assertThat(registration()).get().extracting(SeasonDriver::isInRoster).isEqualTo(true);
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void givenADeactivatedDriver_whenAssignedInsideHisOrganisation_thenHeIsInTheRoster(boolean sameTeam) {
		// given
		register(subOne).setInRoster(false);
		var team = sameTeam ? subOne : subTwo;
		reload();

		// when
		driverService.assignToSeason(driver.getId(), season.getId(), team.getId(), false);

		// then
		assertThat(registration()).get().extracting(row -> row.getTeam().getId(), SeasonDriver::isInRoster)
				.containsExactly(team.getId(), true);
	}

	@Test
	void givenNoRegistration_whenRemovedOrBroughtBack_thenRefused() {
		// given
		var message = driver.getPsnId() + " is not registered in " + season.getDisplayLabel();

		// when / then
		assertThatThrownBy(() -> remove(Removal.DEREGISTER)).isInstanceOf(BusinessRuleException.class).hasMessage(message);
		assertThatThrownBy(() -> roster.bringBack(driver.getId(), season.getId()))
				.isInstanceOf(BusinessRuleException.class).hasMessage(message);
	}

	private void assertRefusedForLineupOf(Team team, Removal shown) {
		assertRefused(" is in the lineup of " + team.getShortName() + " for " + race.getMatchday().getLabel()
				+ ". Take him out there first", shown);
	}

	private void assertRefused(String reason, Removal shown) {
		var message = driver.getPsnId() + reason;
		assertThatThrownBy(() -> remove(shown)).isInstanceOf(BusinessRuleException.class).hasMessage(message);
		var registration = registration().orElseThrow();
		assertThat(registration.isInRoster()).isTrue();
		assertThat(roster.removalRefusal(registration)).contains(message);
	}

	private String remove(Removal shown) {
		reload();
		return roster.removeFromSeason(driver.getId(), season.getId(), shown);
	}

	private Optional<SeasonDriver> registration() {
		reload();
		return registrations.findBySeasonIdAndDriverId(season.getId(), driver.getId());
	}

	private SeasonDriver register(Team team) {
		return registrations.save(new SeasonDriver(season, driver, team));
	}

	private void submit(Team team, Entry entry) {
		var submission = submissions.findByRaceIdAndTeamId(race.getId(), team.getId())
				.orElseGet(() -> new LineupSubmission(race, team));
		int number = submission.submit();
		submission = submissions.save(submission);
		revisions.save(new LineupSubmissionRevision(submission, number, new LineupPayload(6, List.of(entry)), Instant.EPOCH,
				LineupActorKind.TEAM, "1", null, UUID.randomUUID()));
	}

	private void finish(Race finished, Driver scorer, RaceOutcome outcome) {
		int place = outcome.isPlaced() ? 1 : 0;
		var result = new RaceResult(finished, scorer, place, place, false);
		result.setOutcome(outcome);
		results.save(result);
	}

	private Race createRace(int number) {
		var matchday = testHelper.createMatchdayInRegularPhase(season, "Test_Roster MD" + number + " " + id, number);
		return testHelper.createRace(matchday, testHelper.createMatch(matchday, subOne, subTwo));
	}

	private void reload() {
		entityManager.flush();
		entityManager.clear();
	}
}
