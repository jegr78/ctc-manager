package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.PsnAlias;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class DriverRenameIT {

	@Autowired private DriverService driverService;
	@Autowired private TestHelper testHelper;
	@Autowired private DriverRepository drivers;
	@Autowired private RaceLineupRepository lineups;
	@Autowired private EntityManager entityManager;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private final String current = "T-now-" + id;
	private final String earlier = "T-old-" + id;
	private final String wanted = "T-new-" + id;
	private Driver driver;

	@BeforeEach
	void createDriverWithAnEarlierId() {
		driver = testHelper.createDriver(current, "Test Rename Driver");
		driver.addAlias(earlier);
		reload();
	}

	@Test
	void givenAFreeId_whenRenamed_thenItIsCurrentAndTheOldIdAnAlias() {
		// when
		rename("  " + wanted + " ");

		// then
		assertStored(wanted, "Test Rename Driver", earlier, current);
	}

	@Test
	void givenTheCurrentId_whenRenamed_thenNothingChanges() {
		// when
		rename(" " + current + " ");

		// then
		assertStored(current, "Test Rename Driver", earlier);
	}

	@Test
	void givenThePsnIdOfAnotherDriver_whenRenamed_thenRefusedAndNothingChanges() {
		// given
		var other = testHelper.createDriver("T-other-" + id, "Test Rename Other");

		// when / then
		assertThatThrownBy(() -> rename(other.getPsnId().toUpperCase())).isInstanceOf(BusinessRuleException.class)
				.hasMessage("PSN ID '" + other.getPsnId().toUpperCase() + "' is already used by " + other.getPsnId());
		assertStored(current, "Test Rename Driver", earlier);
	}

	@Test
	void givenAnAliasOfAnotherDriver_whenRenamed_thenRefusedAndNothingChanges() {
		// given
		var other = testHelper.createDriver("T-other-" + id, "Test Rename Other");
		other.addAlias("T-taken-" + id);

		// when / then
		assertThatThrownBy(() -> rename("T-taken-" + id)).isInstanceOf(BusinessRuleException.class)
				.hasMessage("PSN ID 'T-taken-" + id + "' is already an alias of " + other.getPsnId());
		assertStored(current, "Test Rename Driver", earlier);
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void givenAnEarlierId_whenRenamedBackToIt_thenItAndTheCurrentIdSwapPlaces(boolean upperCase) {
		// given
		var back = upperCase ? earlier.toUpperCase() : earlier;

		// when
		rename(back);

		// then
		assertStored(back, "Test Rename Driver", current);
	}

	@Test
	void givenAnotherSpellingOfTheCurrentId_whenRenamed_thenNoAliasIsAdded() {
		// when
		rename(current.toUpperCase());

		// then
		assertStored(current.toUpperCase(), "Test Rename Driver", earlier);
	}

	@Test
	void givenTheOldIdAsNickname_whenRenamed_thenTheNicknameFollows() {
		// given
		drivers.findById(driver.getId()).orElseThrow().setNickname(current);
		reload();

		// when
		rename(wanted);

		// then
		assertStored(wanted, wanted, earlier, current);
	}

	@Test
	void givenPastStarts_whenRenamed_thenTheirPsnIdsStay() {
		// given
		var season = testHelper.createSeason("Test_Rename_" + id);
		var team = testHelper.createTeam("Test Rename Team " + id, "Test_RN_" + id);
		var rival = testHelper.createTeam("Test Rename Rival " + id, "Test_RV_" + id);
		var matchday = testHelper.createMatchdayInRegularPhase(season, "Test_Rename MD " + id, 1);
		var race = testHelper.createRace(matchday, testHelper.createMatch(matchday, team, rival));
		var next = testHelper.createRace(matchday, testHelper.createMatch(matchday, rival, team));
		var chosen = new RaceLineup(race, driver, team);
		chosen.setPsnId(earlier);
		lineups.save(chosen);
		lineups.save(new RaceLineup(next, driver, team));

		// when
		rename(wanted);

		// then
		reload();
		assertThat(lineups.findByRaceIdAndDriverId(race.getId(), driver.getId())).get()
				.extracting(RaceLineup::getPsnId).isEqualTo(earlier);
		assertThat(lineups.findByRaceIdAndDriverId(next.getId(), driver.getId())).get()
				.extracting(RaceLineup::getPsnId).isNull();
	}

	private void rename(String psnId) {
		driverService.rename(drivers.findById(driver.getId()).orElseThrow(), psnId);
	}

	private void assertStored(String psnId, String nickname, String... aliases) {
		reload();
		var stored = drivers.findById(driver.getId()).orElseThrow();
		assertThat(stored.getPsnId()).isEqualTo(psnId);
		assertThat(stored.getNickname()).isEqualTo(nickname);
		assertThat(stored.getAliases()).extracting(PsnAlias::getAlias).containsExactlyInAnyOrder(aliases);
	}

	private void reload() {
		entityManager.flush();
		entityManager.clear();
	}
}
