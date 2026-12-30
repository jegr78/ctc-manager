package org.ctc.dataimport;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.TestHelper.SeasonFixture;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.ctc.dataimport.exception.ImportRejectedException;
import org.ctc.domain.service.RaceService;
import org.ctc.domain.service.SeasonCarPoolService;
import org.ctc.live.LiveEntryService;
import org.ctc.live.LiveMode;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Drives the real import controller without a test transaction, so every repository call commits
 * or rolls back exactly as in production.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
class CsvImportTransactionIT {

	@Autowired
	MockMvc mockMvc;

	@Autowired
	TestHelper testHelper;

	@MockitoSpyBean
	RaceRepository raceRepository;

	@MockitoSpyBean
	DriverRepository driverRepository;

	@Autowired
	MatchdayRepository matchdayRepository;

	@Autowired
	TeamRepository teamRepository;

	@Autowired
	JdbcTemplate jdbcTemplate;

    @Autowired SeasonRepository seasons;
    @Autowired CarRepository cars;
    @Autowired TransactionTemplate tx;
    @Autowired SeasonCarPoolService pools;
    @Autowired RaceService raceService;
    @Autowired org.ctc.domain.repository.RaceLineupRepository raceLineupRepository;
    @Autowired CsvImportService imports;
    @Autowired SeasonDriverRepository registrations;
    @Autowired LiveEntryService liveEntries;
    List<UUID> categoryCars = new ArrayList<>();
    List<Team> additionalTeams = new ArrayList<>();
    UUID categoryEntry;
    UUID alternativeEntry;

	private final String id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
	private SeasonFixture fixture;
	private Driver existingDriver;
	private Driver fuzzyDriver;

	@BeforeEach
	void createFixtureWithOneImportedRace() {
		fixture = testHelper.createFullSeasonFixture("Test_CsvTx_" + id);
		existingDriver = testHelper.createDriver("Test_CsvTx_" + id + "_Alpha", "Test CsvTx Alpha");
		fuzzyDriver = testHelper.createDriver("Qx" + id + "Fuzzy", "Test CsvTx Fuzzy");
		Race race = fixture.race();
		race.getResults().add(new RaceResult(race, existingDriver, 1, 1, false));
		raceRepository.save(race);
	}

	@AfterEach
	void removeFixture() {
		liveEntries.clear(fixture.race().getId());
		testHelper.deleteSeasonCascade(fixture.season());
        cars.deleteAllById(categoryCars);
        teamRepository.deleteAll(additionalTeams);
		teamRepository.deleteAll(List.of(fixture.homeTeam(), fixture.awayTeam()));
		driverRepository.findAll().stream()
				.filter(d -> d.getPsnId().contains(id))
				.forEach(driverRepository::delete);
	}

	@Test
	void givenOverwriteAndAnUnassignableDriver_whenImportExecuted_thenDeletedRacesAreRestoredAndNothingIsCreated()
			throws Exception {
		// given
		String newDriverPsn = "zz" + id + "NewcomerWithoutAnyMatch";
		String csv = """
				Team,PSN ID,Position,Quali,FL
				%s,%s,1,1,true
				%s,%s,2,2,false
				%s,Qx%sFuzzi,3,3,false
				""".formatted(home(), existingDriver.getPsnId(), away(), newDriverPsn, home(), id);

		// when
		mockMvc.perform(multipart("/admin/import/execute")
						.file(csvFile(csv)).param("shownState", state(csv))
						.param("seasonId", fixture.season().getId().toString())
						.param("matchdayId", fixture.matchday().getId().toString())
						.param("overwrite", "true"))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attributeCount(1))
				.andExpect(flash().attribute("errorMessage", allOf(
						containsString("Import rejected, nothing was imported"),
						containsString("Driver could not be assigned: Qx" + id + "Fuzzi"))));

		// then
		assertThat(raceRepository.findByMatchId(fixture.match().getId()))
				.as("the overwritten race must survive the rejected import")
				.extracting(Race::getId).containsExactly(fixture.race().getId());
		assertThat(resultCount(fixture.race().getId())).as("its result must survive too").isEqualTo(1);
		assertThat(driverRepository.findByPsnId(newDriverPsn)).as("no driver may be created").isEmpty();
	}

	@Test
	void givenOverwriteWithValidRows_whenImportExecuted_thenTheScheduledLegKeepsItsIdentityWithTheImportedResults() throws Exception {
		// given
		String csv = """
				Team,PSN ID,Position,Quali,FL
				%s,%s,2,1,false
				%s,%s,1,2,true
				""".formatted(home(), existingDriver.getPsnId(), away(), fuzzyDriver.getPsnId());

		// when
		mockMvc.perform(multipart("/admin/import/execute")
						.file(csvFile(csv)).param("shownState", state(csv))
						.param("seasonId", fixture.season().getId().toString())
						.param("matchdayId", fixture.matchday().getId().toString())
						.param("overwrite", "true"))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attribute("successMessage", containsString("Import successful: 1 races")));

		// then
		List<Race> races = raceRepository.findByMatchId(fixture.match().getId());
		assertThat(races).as("overwrite keeps the scheduled race and its setup").singleElement()
				.extracting(Race::getId).isEqualTo(fixture.race().getId());
		assertThat(resultCount(races.getFirst().getId())).isEqualTo(2);
	}

	@Test
	void givenAFormerPsnIdInTheFile_whenImportedAndCorrected_thenTheLineupShowsTheIdOfTheFile() throws Exception {
		// given
		var former = "Test_CsvTx_" + id + "_Former";
		existingDriver.addAlias(former);
		existingDriver = driverRepository.save(existingDriver);

		for (var name : List.of(former, existingDriver.getPsnId())) {
			// when
			mockMvc.perform(multipart("/admin/import/execute")
							.file(csvFile(scorecard(home(), name, away(), fuzzyDriver.getPsnId()))).param("shownState", state(scorecard(home(), name, away(), fuzzyDriver.getPsnId())))
							.param("seasonId", fixture.season().getId().toString())
							.param("matchdayId", fixture.matchday().getId().toString())
							.param("overwrite", "true"))
					.andExpect(flash().attribute("successMessage", containsString("Import successful: 1 races")));

			// then
			var shown = tx.execute(status -> raceLineupRepository.findByRaceId(fixture.race().getId()).stream()
					.map(org.ctc.domain.model.RaceLineup::shownPsnId).toList());
			assertThat(shown).containsExactlyInAnyOrder(name, fuzzyDriver.getPsnId());
		}
	}

	@Test
	void givenAChosenPsnId_whenAnOverwriteNamesTheDriverByASimilarName_thenTheChoiceStays() throws Exception {
		// given
		var former = "Test_CsvTx_" + id + "_Former";
		existingDriver.addAlias(former);
		existingDriver = driverRepository.save(existingDriver);
		var typo = existingDriver.getPsnId() + "x";

		// when
		for (var name : List.of(former, typo)) {
			mockMvc.perform(multipart("/admin/import/execute")
							.file(csvFile(scorecard(home(), name, away(), fuzzyDriver.getPsnId()))).param("shownState", state(scorecard(home(), name, away(), fuzzyDriver.getPsnId())))
							.param("seasonId", fixture.season().getId().toString())
							.param("matchdayId", fixture.matchday().getId().toString())
							.param("confirm_" + typo, existingDriver.getId().toString())
							.param("overwrite", "true"))
					.andExpect(flash().attribute("successMessage", containsString("Import successful: 1 races")));
		}

		// then
		var shown = tx.execute(status -> raceLineupRepository.findByRaceId(fixture.race().getId()).stream()
				.map(org.ctc.domain.model.RaceLineup::shownPsnId).toList());
		assertThat(shown).containsExactlyInAnyOrder(former, fuzzyDriver.getPsnId());
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void givenAnIdChosenInTheFirstLeg_whenAnOverwriteAddsTheDriverToTheSecondOneByASimilarName_thenBothShowIt(boolean legsKept) throws Exception {
		// given
		var former = "Test_CsvTx_" + id + "_Former";
		existingDriver.addAlias(former);
		existingDriver = driverRepository.save(existingDriver);
		tx.executeWithoutResult(status -> {
			var race = raceRepository.findById(fixture.race().getId()).orElseThrow();
			var row = new RaceLineup(race, existingDriver, fixture.homeTeam());
			row.setPsnId(former);
			raceLineupRepository.save(row);
		});
		var secondLeg = createAdditionalLeg(legsKept);
		var typo = existingDriver.getPsnId() + "x";
		var first = preview(scorecard(home(), typo, away(), fuzzyDriver.getPsnId()));
		var second = preview(legsKept ? scorecard(away(), fuzzyDriver.getPsnId(), home(), typo) : scorecard(home(), typo, away(), fuzzyDriver.getPsnId()));

		// when
		ImportCalls.execute(imports, List.of(first, second), Map.of(typo, existingDriver.getId()), Set.of(), true);

		// then
		var legs = raceRepository.findByMatchId(fixture.match().getId()).stream().map(Race::getId).toList();
		assertThat(legs).hasSize(2);
		assertThat(legs.contains(secondLeg)).as("legs with distinct home teams are kept").isEqualTo(legsKept);
		for (var leg : legs) {
			assertThat(raceLineupRepository.findByRaceIdAndDriverId(leg, existingDriver.getId()).orElseThrow().getPsnId()).isEqualTo(former);
		}
	}

	@Test
	void givenLegWithLiveState_whenImportWritesItsResults_thenLiveStateDeleted() throws Exception {
		// given
		jdbcTemplate.update("DELETE FROM race_results WHERE race_id = ?", fixture.race().getId());
		liveEntries.save(fixture.race().getId(), 0, LiveMode.TELEMETRY, List.of());
		String csv = """
				Team,PSN ID,Position,Quali,FL
				%s,%s,2,1,false
				%s,%s,1,2,true
				""".formatted(home(), existingDriver.getPsnId(), away(), fuzzyDriver.getPsnId());

		// when
		mockMvc.perform(multipart("/admin/import/execute")
						.file(csvFile(csv)).param("shownState", state(csv))
						.param("seasonId", fixture.season().getId().toString())
						.param("matchdayId", fixture.matchday().getId().toString())
						.param("overwrite", "true"))
				.andExpect(flash().attribute("successMessage", containsString("Import successful: 1 races")));

		// then
		assertThat(liveEntries.stored(fixture.race().getId()))
				.as("importing results deletes the leg's live state like saving them in the editor").isEmpty();
	}

    @Test
    void givenConfiguredCategoryRace_whenOverwritingSingleReversedScorecard_thenKeepIdSettingsAndOwnership() throws Exception {
        // given
        prepareCategoryPool(false);
        configureCategory(fixture.race().getId(), categoryEntry, categoryCars.get(0));
        String csv = scorecard(away(), fuzzyDriver.getPsnId(), home(), existingDriver.getPsnId());
        // when
        mockMvc.perform(multipart("/admin/import/execute").file(csvFile(csv)).param("shownState", state(csv))
                        .param("seasonId", fixture.season().getId().toString())
                        .param("matchdayId", fixture.matchday().getId().toString()).param("overwrite", "true"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("successMessage", containsString("Import successful: 1 races")));
        // then
        assertConfigured(fixture.race().getId(), fixture.homeTeam().getId(), categoryEntry, categoryCars.get(0));
        assertThat(resultCount(fixture.race().getId())).isEqualTo(2);
    }

    @Test
    void givenConfiguredHomeAndReturnLeg_whenImportingInRaceOrder_thenPreserveEachStableRaceAndSelection() throws Exception {
        // given
        prepareCategoryPool(false);
        configureCategory(fixture.race().getId(), categoryEntry, categoryCars.get(0));
        UUID reverse = createAdditionalLeg(true);
        configureCategory(reverse, categoryEntry, categoryCars.get(1));
        var returning = preview(scorecard(away(), fuzzyDriver.getPsnId(), home(), existingDriver.getPsnId()));
        var outbound = preview(scorecard(home(), existingDriver.getPsnId(), away(), fuzzyDriver.getPsnId()));
        // when
        var result = ImportCalls.execute(imports, List.of(outbound, returning), Map.of(), Set.of(), true);
        // then
        assertThat(result.getImportedRaces()).hasSize(2);
        assertThat(raceRepository.findByMatchId(fixture.match().getId())).extracting(Race::getId)
                .containsExactlyInAnyOrder(fixture.race().getId(), reverse);
        assertConfigured(fixture.race().getId(), fixture.homeTeam().getId(), categoryEntry, categoryCars.get(0));
        assertConfigured(reverse, fixture.awayTeam().getId(), categoryEntry, categoryCars.get(1));
        assertThat(resultCount(fixture.race().getId())).isEqualTo(2);
        assertThat(resultCount(reverse)).isEqualTo(2);
    }

    @Test
    void givenEarlierBlankPairingAndAmbiguousConfiguredLegs_whenImportingAll_thenPreflightBeforeAnyDeletionOrDriverCreation() throws Exception {
        // given
        prepareCategoryPool(true);
        configureCategory(fixture.race().getId(), categoryEntry, categoryCars.get(0));
        UUID ambiguous = createAdditionalLeg(false);
        configureCategory(ambiguous, alternativeEntry, categoryCars.get(2));
        UUID blank = tx.execute(status -> {
            var season = seasons.findById(fixture.season().getId()).orElseThrow();
            var c = testHelper.createTeam("Test CsvTx C " + id, "TC" + id);
            var d = testHelper.createTeam("Test CsvTx D " + id, "TD" + id);
            additionalTeams.addAll(List.of(c, d));
            season.addTeam(c);
            season.addTeam(d);
            var md = matchdayRepository.findById(fixture.matchday().getId()).orElseThrow();
            var match = testHelper.createMatch(md, c, d);
            return testHelper.createRace(md, match).getId();
        });
        String newPsn = "zz" + id + "PreflightOnly";
        var earlier = preview(scorecard(additionalTeams.get(0).getShortName(), newPsn,
                additionalTeams.get(1).getShortName(), fuzzyDriver.getPsnId()));
        var repeated = preview(scorecard(home(), existingDriver.getPsnId(), away(), fuzzyDriver.getPsnId()));
        // when / then
        assertThatThrownBy(() -> ImportCalls.execute(imports, List.of(earlier, repeated, repeated), Map.of(), Set.of(), true))
                .isInstanceOf(ImportRejectedException.class).hasMessageContaining("ambiguous");
        verify(raceRepository, never()).delete(argThat(race -> blank.equals(race.getId())));
        verify(driverRepository, never()).save(argThat(driver -> newPsn.equals(driver.getPsnId())));
        assertThat(driverRepository.findByPsnId(newPsn)).isEmpty();
        assertThat(raceRepository.findByMatchId(fixture.match().getId())).extracting(Race::getId)
                .containsExactlyInAnyOrder(fixture.race().getId(), ambiguous);
        assertThat(resultCount(fixture.race().getId())).isEqualTo(1);
        assertThat(resultCount(ambiguous)).isEqualTo(1);
        assertConfigured(fixture.race().getId(), fixture.homeTeam().getId(), categoryEntry, categoryCars.get(0));
        assertConfigured(ambiguous, fixture.homeTeam().getId(), alternativeEntry, categoryCars.get(2));
    }

    private void prepareCategoryPool(boolean withAlternative) {
        tx.executeWithoutResult(status -> {
            var season = seasons.findById(fixture.season().getId()).orElseThrow();
            for (String name : withAlternative ? List.of("MR", "RR", "FR") : List.of("MR", "RR")) {
                var car = new Car("Test CSV category " + id, name);
                car.setCategory(CarCategory.GR_3);
                car.setDrivetrain(Drivetrain.valueOf(name));
                car.setModelYear(9897);
                car.setModelYearOverride(true);
                car.setModelYearSource("Test fixture");
                car.setModelYearEvidence("Test accepted local year");
                categoryCars.add(cars.saveAndFlush(car).getId());
            }
            pools.changeMode(season.getId(), CarPoolMode.CATEGORY_POOL);
            categoryEntry = pools.saveEntry(season.getId(), null, "Test CSV MR/RR", List.of(
                    new SeasonCarPoolService.ClauseInput(CarCategory.GR_3, Drivetrain.MR, 9897),
                    new SeasonCarPoolService.ClauseInput(CarCategory.GR_3, Drivetrain.RR, 9897)));
            if (withAlternative) alternativeEntry = pools.saveEntry(season.getId(), null, "Test CSV FR", List.of(
                    new SeasonCarPoolService.ClauseInput(CarCategory.GR_3, Drivetrain.FR, 9897)));
            pools.freeze(season.getId());
        });
    }

    private void configureCategory(UUID raceId, UUID entry, UUID car) {
        var context = tx.execute(status -> {
            var race = raceRepository.findById(raceId).orElseThrow();
            return List.of(race.getHomeTeam().getId(), race.getAwayTeam().getId());
        });
        assertThat(raceService.saveRace(raceId, fixture.matchday().getId(), context.get(0), context.get(1), null, car, null,
                17, null, null, null, null, null, TimeProgressionMode.MULTIPLIER, 0, null, null, null, null, entry).success()).isTrue();
    }

    private UUID createAdditionalLeg(boolean reverse) {
        return tx.execute(status -> {
            var original = raceRepository.findById(fixture.race().getId()).orElseThrow();
            var race = new Race();
            race.setMatch(original.getMatch());
            race.setMatchday(original.getMatchday());
            if (reverse) {
                race.setHomeTeamOverride(original.getAwayTeam());
                race.setAwayTeamOverride(original.getHomeTeam());
            }
            race.getResults().add(new RaceResult(race, existingDriver, 1, 1, false));
            return raceRepository.saveAndFlush(race).getId();
        });
    }

    private CsvImportService.ImportPreview preview(String csv) throws Exception {
        return tx.execute(status -> {
            try {
                return imports.parseAndPreview(new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)),
                        new CsvImportService.ImportMetadata(fixture.season().getId(), null, null, null, null, fixture.matchday().getId()));
            } catch (java.io.IOException ex) {
                throw new java.io.UncheckedIOException(ex);
            }
        });
    }

    private static String scorecard(String firstTeam, String firstDriver, String secondTeam, String secondDriver) {
        return "Team,PSN ID,Position,Quali,FL\n%s,%s,1,1,true\n%s,%s,2,2,false\n"
                .formatted(firstTeam, firstDriver, secondTeam, secondDriver);
    }

    private void assertConfigured(UUID raceId, UUID home, UUID entry, UUID car) {
        tx.executeWithoutResult(status -> {
            var saved = raceRepository.findById(raceId).orElseThrow();
            assertThat(saved.getHomeTeam().getId()).isEqualTo(home);
            assertThat(saved.getCarPoolEntry().getId()).isEqualTo(entry);
            assertThat(saved.getCar().getId()).isEqualTo(car);
            assertThat(saved.getSettings().getNumberOfLaps()).isEqualTo(17);
        });
    }

	@Test
	void givenMalformedRows_whenImportExecuted_thenEveryRowErrorIsReportedAndNothingIsCreated() throws Exception {
		// given
		String newMatchdayLabel = "Test_CsvTx_" + id + " New MD";
		String csv = """
				Team,PSN ID,Position,Quali,FL
				%s,%s,1,1,true
				%s,too-few-columns
				%s,zz%sRowWithBadPosition,first,2,false
				""".formatted(home(), existingDriver.getPsnId(), away(), away(), id);

		// when
		mockMvc.perform(multipart("/admin/import/execute")
						.file(csvFile(csv)).param("shownState", state(csv))
						.param("seasonId", fixture.season().getId().toString())
						.param("matchdayLabel", newMatchdayLabel))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attribute("errorMessage", allOf(
						containsString("Import rejected, nothing was imported"),
						containsString("Row 3: Too few columns"),
						containsString("Row 4: Invalid value for Position"))));

		// then
		assertThat(matchdayRepository.findBySeasonIdOrderBySortIndexAsc(fixture.season().getId()))
				.as("no matchday may be created").hasSize(1);
		assertThat(raceRepository.findByMatchId(fixture.match().getId())).hasSize(1);
	}

	@Test
	void givenMatchdayOfAnotherSeason_whenImportExecuted_thenRejectedAndNothingIsCreated() throws Exception {
		// given
		var other = testHelper.createSeason("Test_CsvTx_Other_" + id);
		var foreignMatchday = testHelper.createMatchdayInRegularPhase(other, "Test_CsvTx_" + id + " Foreign", 1);
		String csv = """
				Team,PSN ID,Position,Quali,FL
				%s,%s,1,1,true
				%s,%s,2,2,false
				""".formatted(home(), existingDriver.getPsnId(), away(), fuzzyDriver.getPsnId());

		// when
		mockMvc.perform(multipart("/admin/import/execute")
						.file(csvFile(csv)).param("shownState", state(csv))
						.param("seasonId", fixture.season().getId().toString())
						.param("matchdayId", foreignMatchday.getId().toString()))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attribute("errorMessage", allOf(
						containsString("Import rejected, nothing was imported"),
						containsString("The matchday does not belong to the selected season"))));

		// then
		assertThat(raceRepository.findByMatchdayId(foreignMatchday.getId()))
				.as("no race may land in the other season's matchday").isEmpty();
		testHelper.deleteSeasonCascade(other);
	}

	@org.junit.jupiter.params.ParameterizedTest
	@org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
	void givenABlankPsnIdOrOneDriverNamedTwice_whenImportExecuted_thenTheRowIsNamedAndNothingImported(boolean blank) throws Exception {
		// given
		String second = blank ? " " : "Qx" + id + "Fuzzi";
		String csv = "Team,PSN ID,Position,Quali,FL\n%s,%s,1,1,true\n%s,%s,2,2,false\n"
				.formatted(home(), existingDriver.getPsnId(), away(), second);

		// when / then
		mockMvc.perform(multipart("/admin/import/execute").file(csvFile(csv)).param("shownState", state(csv))
						.param("seasonId", fixture.season().getId().toString())
						.param("matchdayId", fixture.matchday().getId().toString())
						.param("confirm_Qx" + id + "Fuzzi", existingDriver.getId().toString())
						.param("overwrite", "true"))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attribute("errorMessage", "Import rejected, nothing was imported: " + (blank
						? "Row 3: PSN ID is empty"
						: second + " and " + existingDriver.getPsnId() + " are the same driver: " + existingDriver.getPsnId())));
		Integer stored = tx.execute(status -> raceRepository.findById(fixture.race().getId()).orElseThrow().getResults().size());
		assertThat(stored).as("results before the import").isEqualTo(1);
	}

	@Test
	void givenADriverWithoutRegistrationWhoRacedForAnotherTeam_whenImported_thenEveryErrorIsNamedAndNothingIsStored() throws Exception {
		// given
		start(raceOnAnotherMatchday(), fuzzyDriver, fixture.homeTeam());
		String csv = "Team,PSN ID,Position,Quali,FL\n%s,%s,1,1,true\n%s,%s,2,2,false\n%s,Qx%sFuzzi,3,3,false\n"
				.formatted(home(), existingDriver.getPsnId(), away(), fuzzyDriver.getPsnId(), away(), id);

		// when / then
		mockMvc.perform(multipart("/admin/import/execute").file(csvFile(csv)).param("shownState", state(csv))
						.param("seasonId", fixture.season().getId().toString())
						.param("matchdayId", fixture.matchday().getId().toString())
						.param("overwrite", "true"))
				.andExpect(flash().attribute("errorMessage", allOf(containsString(refusal()),
						containsString("Driver could not be assigned: Qx" + id + "Fuzzi"))));
		assertThat(resultCount(fixture.race().getId())).as("results before the import").isEqualTo(1);
		assertThat(registeredTeam(fuzzyDriver)).as("no registration").isNull();
	}

	@Test
	void givenADriverWhoRacedForAnotherTeam_whenTwoRacesAreImported_thenBothStartsAreRefused() throws Exception {
		// given
		start(raceOnAnotherMatchday(), fuzzyDriver, fixture.homeTeam());
		createAdditionalLeg(true);
		var outbound = preview(scorecard(home(), existingDriver.getPsnId(), away(), fuzzyDriver.getPsnId()));
		var returning = preview(scorecard(away(), fuzzyDriver.getPsnId(), home(), existingDriver.getPsnId()));

		// when / then
		assertThatThrownBy(() -> ImportCalls.execute(imports, List.of(outbound, returning), Map.of(), Set.of(), true))
				.isInstanceOfSatisfying(ImportRejectedException.class, rejected -> assertThat(rejected.getErrors())
						.containsExactly("Race 1: " + refusal(), "Race 2: " + refusal()));
	}

	@Test
	void givenBothRacesStoredForTheWrongTeam_whenTheImportCorrectsThem_thenTheReplacedResultsDoNotBind() throws Exception {
		// given
		var second = createAdditionalLeg(true);
		register(fuzzyDriver, fixture.awayTeam());
		start(fixture.race().getId(), fuzzyDriver, fixture.homeTeam());
		start(second, fuzzyDriver, fixture.homeTeam());
		var outbound = preview(scorecard(home(), existingDriver.getPsnId(), away(), fuzzyDriver.getPsnId()));
		var returning = preview(scorecard(away(), fuzzyDriver.getPsnId(), home(), existingDriver.getPsnId()));

		// when
		ImportCalls.execute(imports, List.of(outbound, returning), Map.of(), Set.of(), true);

		// then
		for (var race : List.of(fixture.race().getId(), second)) {
			assertThat(raceLineupRepository.findByRaceIdAndDriverId(race, fuzzyDriver.getId()).orElseThrow())
					.extracting(row -> row.getTeam().getId(), RaceLineup::isGuest).containsExactly(fixture.awayTeam().getId(), false);
		}
	}

	@Test
	void givenASeasonThatBreaksTheRule_whenTheSameStartIsImportedAgain_thenAccepted() throws Exception {
		// given
		start(raceOnAnotherMatchday(), fuzzyDriver, fixture.homeTeam());
		register(fuzzyDriver, fixture.awayTeam());
		start(fixture.race().getId(), fuzzyDriver, fixture.awayTeam());
		var scorecard = preview(scorecard(home(), existingDriver.getPsnId(), away(), fuzzyDriver.getPsnId()));

		// when
		ImportCalls.execute(imports, List.of(scorecard), Map.of(), Set.of(), true);

		// then
		assertThat(raceLineupRepository.findByRaceIdAndDriverId(fixture.race().getId(), fuzzyDriver.getId()).orElseThrow().isGuest()).isFalse();
		assertThat(resultCount(fixture.race().getId())).isEqualTo(2);
	}

	private String refusal() {
		return fuzzyDriver.getPsnId() + " already raced for " + home()
				+ " this season and cannot race for another team. The only option is a guest start in the race lineup";
	}

	private UUID raceOnAnotherMatchday() {
		return tx.execute(status -> {
			var matchday = testHelper.createMatchday(seasons.findById(fixture.season().getId()).orElseThrow(), "Test_CsvTx MD9 " + id, 9);
			return testHelper.createRace(matchday, testHelper.createMatch(matchday, fixture.homeTeam(), fixture.awayTeam())).getId();
		});
	}

	private void start(UUID raceId, Driver driver, Team team) {
		tx.executeWithoutResult(status -> {
			var race = raceRepository.findById(raceId).orElseThrow();
			raceLineupRepository.save(new RaceLineup(race, driver, team));
			race.getResults().add(new RaceResult(race, driver, 5, 5, false));
		});
	}

	private void register(Driver driver, Team team) {
		testHelper.createSeasonDriver(fixture.season(), driver, team);
	}

	private UUID registeredTeam(Driver driver) {
		return tx.execute(status -> registrations.findBySeasonIdAndDriverId(fixture.season().getId(), driver.getId())
				.map(row -> row.getTeam().getId()).orElse(null));
	}

	private String home() {
		return fixture.homeTeam().getShortName();
	}

	private String away() {
		return fixture.awayTeam().getShortName();
	}

	private long resultCount(UUID raceId) {
		Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM race_results WHERE race_id = ?", Long.class,
				raceId);
		return count == null ? 0 : count;
	}

	private String state(String csv) throws Exception {
		return ImportCalls.state(imports, List.of(preview(csv)));
	}

	private static MockMultipartFile csvFile(String csv) {
		return new MockMultipartFile("file", "scorecard.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
	}
}
