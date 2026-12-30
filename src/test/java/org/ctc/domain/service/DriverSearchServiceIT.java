package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceOutcome;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class DriverSearchServiceIT {

	@Autowired private DriverSearchService search;
	@Autowired private TestHelper testHelper;
	@Autowired private DriverRepository drivers;
	@Autowired private SeasonRepository seasons;
	@Autowired private RaceLineupRepository lineups;
	@Autowired private RaceResultRepository results;

	private final String id = UUID.randomUUID().toString().substring(0, 6);

	@Test
	void givenAPsnIdOrAnEarlierOne_whenTypedInAnyCase_thenOnlyThatDriverIsReturned() {
		// given
		var driver = testHelper.createDriver("Qx" + id + "_Now", "Test Search");
		driver.addAlias("Qx" + id + "_Before");
		drivers.saveAndFlush(driver);
		testHelper.createDriver("Qx" + id + "_Now2", "Test Search Other");

		// when / then
		for (var typed : new String[]{("qX" + id + "_nOW"), (" QX" + id + "_before ")}) {
			var result = search.search(typed);
			assertThat(result.exact()).as(typed).isNotNull();
			assertThat(result.exact().driverId()).isEqualTo(driver.getId());
			assertThat(result.exact().psnId()).isEqualTo("Qx" + id + "_Now");
			assertThat(result.similar()).isEmpty();
		}
	}

	@Test
	void givenAPartOfAName_whenSearching_thenPrefixComesBeforeContainedBeforeSimilar() {
		// given
		testHelper.createDriver("A_q" + id + "zz", "Test Search 1");
		testHelper.createDriver("B_other" + id, "q" + id + "zz nick");
		var renamed = testHelper.createDriver("C_other" + id, "Test Search 3");
		renamed.addAlias("X_q" + id + "zz");
		drivers.saveAndFlush(renamed);
		testHelper.createDriver("q" + id + "xz", "Test Search 4");
		testHelper.createDriver("q" + id.substring(0, 3) + "#####", "Test Search 5");

		// when
		var result = search.search("Q" + id + "zz");

		// then
		assertThat(result.exact()).isNull();
		assertThat(result.similar()).extracting(DriverSearchService.Hit::psnId)
				.containsExactly("B_other" + id, "A_q" + id + "zz", "C_other" + id, "q" + id + "xz");
	}

	@Test
	void givenADriverWhoChangedHisTeamTag_whenTypingTheNewPsnId_thenHeIsSuggested() {
		// given
		String name = "Quill" + id.replaceAll("[0-9]", "x");
		testHelper.createTeam("Test Search Tag Old " + id, "ZQA");
		testHelper.createTeam("Test Search Tag New " + id, "ZQBC");
		var driver = testHelper.createDriver("ZQA_" + name + "88", "Test Renamed");
		testHelper.createDriver("ZQA_" + name + "77", "Test Other Number");

		// when / then
		assertThat(search.search("ZQBC-" + name + "88").similar()).extracting(DriverSearchService.Hit::driverId).containsExactly(driver.getId());
	}

	@Test
	void givenThirtyMatches_whenSearching_thenTwentyFiveAreReturned() {
		// given
		for (int i = 10; i < 40; i++) testHelper.createDriver("Qm" + id + i, "Test Many " + i);

		// when / then
		assertThat(search.search("qm" + id).similar()).hasSize(25)
				.extracting(DriverSearchService.Hit::psnId).startsWith("Qm" + id + "10", "Qm" + id + "11");
	}

	@Test
	void givenAnInactiveDriver_whenSearching_thenHeIsFound() {
		// given
		var driver = testHelper.createDriver("Qi" + id + "_Back", "Test Inactive");
		driver.setActive(false);
		drivers.saveAndFlush(driver);

		// when / then
		assertThat(search.search("qi" + id).similar()).extracting(DriverSearchService.Hit::driverId).containsExactly(driver.getId());
	}

	@Test
	void givenRegularResults_whenSearching_thenTheLabelNamesTheMainTeamOfTheNewestSeason() {
		// given
		var driver = testHelper.createDriver("Ql" + id, "Test Label");
		var main = testHelper.createTeam("Test Search Main " + id, "TSM" + id);
		var sub = testHelper.createSubTeam("Test Search Sub " + id, "TSS" + id, main);
		var old = testHelper.createTeam("Test Search Old " + id, "TSO" + id);
		start(race(2091, old), driver, old, false, RaceOutcome.FINISHED);
		start(race(2092, sub), driver, sub, false, RaceOutcome.FINISHED);

		// when / then
		assertThat(label(driver)).isEqualTo("Ql" + id + " · last team TSM" + id + " (2092)");
	}

	@Test
	void givenOnlyAGuestStartADnsAndAnOpenLineup_whenSearching_thenNoTeamIsRevealed() {
		// given
		var driver = testHelper.createDriver("Qg" + id, "Test Hidden");
		var team = testHelper.createTeam("Test Search Hidden " + id, "TSH" + id);
		start(race(2093, team), driver, team, true, RaceOutcome.FINISHED);
		start(race(2094, team), driver, team, false, RaceOutcome.DNS);
		var open = race(2095, team);
		lineups.saveAndFlush(new RaceLineup(open, driver, team));
		testHelper.createSeasonDriver(open.getMatchday().getSeason(), driver, team);

		// when / then
		assertThat(label(driver)).isEqualTo("Qg" + id);
	}

	@Test
	void givenAResultWithoutALineupRow_whenSearching_thenTheRegistrationNamesTheTeam() {
		// given
		var driver = testHelper.createDriver("Qr" + id, "Test Registered");
		var team = testHelper.createTeam("Test Search Registered " + id, "TSR" + id);
		var race = race(2096, team);
		testHelper.createSeasonDriver(race.getMatchday().getSeason(), driver, team);
		results.saveAndFlush(new RaceResult(race, driver, 1, 1, false));

		// when / then
		assertThat(label(driver)).isEqualTo("Qr" + id + " · last team TSR" + id + " (2096)");
	}

	private String label(Driver driver) {
		return search.search(driver.getPsnId()).exact().label();
	}

	private Race race(int year, Team team) {
		Season season = testHelper.createSeason("Test_Search_" + year + id, year, 1);
		season.addTeam(team);
		var saved = seasons.save(season);
		var day = testHelper.createMatchday(saved, "Test search MD", 1);
		return testHelper.createRace(day, testHelper.createMatch(day, team, testHelper.createTeam("Test Search Rival " + year + id, "TV" + year + id)));
	}

	private void start(Race race, Driver driver, Team team, boolean guest, RaceOutcome outcome) {
		lineups.save(new RaceLineup(race, driver, team, guest));
		int position = outcome.isPlaced() ? 1 : 0;
		var result = new RaceResult(race, driver, position, position, false);
		result.setOutcome(outcome);
		results.saveAndFlush(result);
	}
}
