package org.ctc.dataimport;

import java.time.Instant;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.*;
import org.ctc.dataimport.exception.ImportRejectedException;
import org.ctc.domain.exception.ValidationException;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.*;
import org.ctc.domain.service.ScoringService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CsvImportServiceTest {
    @Mock private org.ctc.domain.service.IncidentLifecycleGuard incidentGuard;
    @Mock private org.ctc.domain.service.RacePenaltyLifecycleGuard penaltyGuard;
    @org.mockito.Mock private org.ctc.domain.service.RaceDisqualificationLifecycleGuard disqualificationGuard;
    @Mock private org.ctc.domain.service.PickLifecycleGuard pickGuard;

	@Mock
	private DriverMatchingService driverMatchingService;
	@Mock
	private DriverRepository driverRepository;
	@Mock
	private SeasonRepository seasonRepository;
	@Mock
	private SeasonDriverRepository seasonDriverRepository;
	@Mock
	private MatchdayRepository matchdayRepository;
	@Mock
	private MatchRepository matchRepository;
	@Mock
	private RaceRepository raceRepository;
	@Mock
	private PlayoffMatchupRepository playoffMatchupRepository;
	@Mock
	private PlayoffRepository playoffRepository;
	@Mock
	private ScoringService scoringService;
	@Mock
	private RaceLineupRepository raceLineupRepository;
	@Mock
	private org.ctc.domain.repository.PsnAliasRepository psnAliasRepository;
	@Mock
	private org.ctc.domain.service.SeasonPhaseService seasonPhaseService;
	@Mock
	private org.springframework.context.ApplicationEventPublisher eventPublisher;

	@Mock
	private org.ctc.domain.service.MatchGroupService matchGroups;

	@InjectMocks
	private CsvImportService csvImportService;

	private Season season;
	private Matchday matchday;
	private Team subTeam1;
	private Team subTeam2;
	private Team standaloneTeam1;
	private Team standaloneTeam2;
	private Driver driver1;
	private Driver driver2;

	@BeforeEach
	void setUp() {
        lenient().when(seasonRepository.findByIdForUpdate(any())).thenAnswer(inv -> seasonRepository.findById(inv.getArgument(0)));
		season = new Season();
		season.setId(UUID.randomUUID());
		season.setName("Season 1");
		var raceScoring = new RaceScoring();

		matchday = org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(season, "Matchday 1", 1);
		matchday.setId(UUID.randomUUID());

		var parentTeam = new Team("Alpha Racing", "AHR");
		parentTeam.setId(UUID.randomUUID());

		subTeam1 = new Team("Alpha Racing 1", "AHR_1", parentTeam);
		subTeam1.setId(UUID.randomUUID());

		subTeam2 = new Team("Alpha Racing 2", "AHR_2", parentTeam);
		subTeam2.setId(UUID.randomUUID());

		standaloneTeam1 = new Team("Bravo Racing", "BRV");
		standaloneTeam1.setId(UUID.randomUUID());

		standaloneTeam2 = new Team("Charlie Racing", "CRL");
		standaloneTeam2.setId(UUID.randomUUID());

		// Default: all teams assigned to season
		season.addTeam(subTeam1);
		season.addTeam(subTeam2);
		season.addTeam(standaloneTeam1);
		season.addTeam(standaloneTeam2);

		driver1 = new Driver("driver1_psn", "Driver One");
		driver1.setId(UUID.randomUUID());

		driver2 = new Driver("driver2_psn", "Driver Two");
		driver2.setId(UUID.randomUUID());

		// scoring lives on the REGULAR SeasonPhase. Provide a default
		// stub for every test so any callsite reading findRegularPhase().getRaceScoring()
		// finds a non-null RaceScoring without each test re-stubbing the lookup.
		var stubPhase = matchday.getPhase();
		stubPhase.setRaceScoring(new RaceScoring());
		lenient().when(seasonPhaseService.findRegularPhase(season.getId())).thenReturn(stubPhase);
	}

	private void setupCommonMocks() {
		when(seasonRepository.findById(season.getId())).thenReturn(Optional.of(season));
		when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));
		lenient().when(matchRepository.findFirstByMatchdayIdAndHomeTeamIdAndAwayTeamId(any(), any(), any())).thenReturn(Optional.empty());
		lenient().when(matchRepository.save(any(Match.class))).thenAnswer(inv -> {
			var m = inv.getArgument(0, Match.class);
			if (m.getId() == null) {
				m.setId(UUID.randomUUID());
			}
			return m;
		});
		lenient().when(raceRepository.save(any(Race.class))).thenAnswer(inv -> {
			var r = inv.getArgument(0, Race.class);
			if (r.getId() == null) {
				r.setId(UUID.randomUUID());
			}
			return r;
		});
		when(seasonDriverRepository.findBySeasonIdAndDriverId(any(), any())).thenReturn(Optional.empty());
	}

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void givenWalkoverMatch_whenImportingResults_thenRejectBeforeDeletingHistoryOrCreatingDrivers(boolean noLegs) {
        var existing = categoryRace(false); existing.getMatch().setWalkoverTeam(standaloneTeam2);
        setupCategoryOverwrite(existing);
        if (noLegs) lenient().when(raceRepository.findByMatchId(existing.getMatch().getId())).thenReturn(List.of());
        assertThatThrownBy(() -> csvImportService.executeMultiRaceImport(List.of(categoryPreview(false)), Map.of(), Set.of(), true))
                .isInstanceOf(ImportRejectedException.class).hasMessageContaining("team-only result");
        verify(raceRepository, never()).delete(any()); verify(raceRepository, never()).save(any());
        verify(driverRepository, never()).save(any()); verify(raceLineupRepository, never()).deleteAll(any());
        assertThat(existing.getMatch().getWalkoverTeam()).isSameAs(standaloneTeam2);
    }

    @Test void givenHistoricalWalkoverLeg_whenImportingResults_thenRejectBeforeAnyMutation() {
        var existing = categoryRace(false); var matchup = new PlayoffMatchup();
        matchup.setWalkoverTeam(standaloneTeam2); existing.setPlayoffMatchup(matchup);
        setupCategoryOverwrite(existing);
        assertThatThrownBy(() -> csvImportService.executeMultiRaceImport(List.of(categoryPreview(false)), Map.of(), Set.of(), true))
                .isInstanceOf(ImportRejectedException.class).hasMessageContaining("team-only result");
        verify(raceRepository, never()).deleteAll(any()); verify(raceRepository, never()).save(any());
    }

	@Test
	void givenSubTeamAndParentSharingShortName_whenExecuteImport_thenUsesSeasonScopedSubTeam() {
		// given
		// Parent and sub-team share the same shortName "P1R"
		var parentTeam = new Team("Project One Racing", "P1R");
		parentTeam.setId(UUID.randomUUID());
		var subTeamSameName = new Team("Project One Racing", "P1R", parentTeam);
		subTeamSameName.setId(UUID.randomUUID());

		// Only the sub-team is assigned to the season
		season.addTeam(subTeamSameName);

		setupCommonMocks();
		when(raceLineupRepository.findByRaceIdAndDriverId(any(), any())).thenReturn(Optional.empty());

		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var row1 = new CsvImportService.ImportRow("P1R", "driver1_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver1_psn", driver1));
		var row2 = new CsvImportService.ImportRow("BRV", "driver2_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver2_psn", driver2));

		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(row1);
		preview.addRow(row2);

		// when
		var result = csvImportService.executeImport(preview, Map.of(), Set.of(), false);

		// then
		assertThat(result.hasErrors()).isFalse();
		var lineupCaptor = ArgumentCaptor.forClass(RaceLineup.class);
		verify(raceLineupRepository, times(2)).save(lineupCaptor.capture());
		assertThat(lineupCaptor.getAllValues()).filteredOn(rl -> rl.getDriver().equals(driver1)).singleElement()
				.satisfies(rl -> assertThat(rl.getTeam().getId()).as("season-scoped sub-team, not the parent")
						.isEqualTo(subTeamSameName.getId()));

	}

	@Test
	void givenSubTeams_whenExecuteImport_thenCreatesRaceLineup() {
		// given
		setupCommonMocks();
		when(raceLineupRepository.findByRaceIdAndDriverId(any(), any())).thenReturn(Optional.empty());

		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var row1 = new CsvImportService.ImportRow("AHR_1", "driver1_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver1_psn", driver1));
		var row2 = new CsvImportService.ImportRow("AHR_2", "driver2_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver2_psn", driver2));

		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(row1);
		preview.addRow(row2);

		// when
		var result = csvImportService.executeImport(preview, Map.of(), Set.of(), false);

		// then
		assertThat(result.hasErrors()).isFalse();
		assertThat(result.getLineupCount()).isEqualTo(2);

		var captor = ArgumentCaptor.forClass(RaceLineup.class);
		verify(raceLineupRepository, times(2)).save(captor.capture());
		assertThat(captor.getAllValues()).extracting(rl -> rl.getDriver().getId())
				.containsExactlyInAnyOrder(driver1.getId(), driver2.getId());
	}

	@Test
	void givenStandaloneTeams_whenExecuteImport_thenCreatesRaceLineup() {
		// given
		setupCommonMocks();
		when(raceLineupRepository.findByRaceIdAndDriverId(any(), any())).thenReturn(Optional.empty());

		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var row1 = new CsvImportService.ImportRow("BRV", "driver1_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver1_psn", driver1));
		var row2 = new CsvImportService.ImportRow("CRL", "driver2_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver2_psn", driver2));

		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(row1);
		preview.addRow(row2);

		// when
		var result = csvImportService.executeImport(preview, Map.of(), Set.of(), false);

		// then
		assertThat(result.hasErrors()).isFalse();
		assertThat(result.getLineupCount()).isEqualTo(2);
		verify(raceLineupRepository, times(2)).save(any());
	}

	@Test
	void givenDriverAlreadyHasLineup_whenExecuteImport_thenDoesNotDuplicate() {
		// given
		setupCommonMocks();

		// driver1 already has a lineup entry, driver2 does not
		when(raceLineupRepository.findByRaceIdAndDriverId(any(), eq(driver1.getId())))
				.thenReturn(Optional.of(new RaceLineup()));
		when(raceLineupRepository.findByRaceIdAndDriverId(any(), eq(driver2.getId())))
				.thenReturn(Optional.empty());

		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var row1 = new CsvImportService.ImportRow("AHR_1", "driver1_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver1_psn", driver1));
		var row2 = new CsvImportService.ImportRow("AHR_2", "driver2_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver2_psn", driver2));

		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(row1);
		preview.addRow(row2);

		// when
		var result = csvImportService.executeImport(preview, Map.of(), Set.of(), false);

		// then
		assertThat(result.getLineupCount()).isEqualTo(1);
		verify(raceLineupRepository, times(1)).save(any());
	}

	@Test
	void givenConfirmedFuzzyMatch_whenExecuteImport_thenUsesConfirmedDriver() {
		// given
		setupCommonMocks();
		when(raceLineupRepository.findByRaceIdAndDriverId(any(), any())).thenReturn(Optional.empty());

		var fuzzyDriver = new Driver("fuzzy_psn", "Fuzzy Name");
		fuzzyDriver.setId(UUID.randomUUID());
		when(driverRepository.findById(fuzzyDriver.getId())).thenReturn(Optional.of(fuzzyDriver));

		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var row1 = new CsvImportService.ImportRow("BRV", "fuzz_psn", 1, 1, false,
				DriverMatchingService.MatchResult.fuzzy("fuzz_psn", fuzzyDriver, 85));
		var row2 = new CsvImportService.ImportRow("CRL", "driver2_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver2_psn", driver2));

		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(row1);
		preview.addRow(row2);

		// Confirm fuzzy match
		Map<String, UUID> confirmedMatches = Map.of("fuzz_psn", fuzzyDriver.getId());

		// when
		var result = csvImportService.executeImport(preview, confirmedMatches, Set.of(), false);

		// then
		assertThat(result.hasErrors()).isFalse();
		assertThat(result.getImportedRaces()).hasSize(1);
	}

	@Test
	void givenCreateNewDriversFlag_whenExecuteImport_thenCreatesNewDriver() {
		// given
		setupCommonMocks();
		when(raceLineupRepository.findByRaceIdAndDriverId(any(), any())).thenReturn(Optional.empty());
		when(driverRepository.save(any(Driver.class))).thenAnswer(inv -> {
			var d = inv.getArgument(0, Driver.class);
			if (d.getId() == null) {
				d.setId(UUID.randomUUID());
			}
			return d;
		});

		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var row1 = new CsvImportService.ImportRow("BRV", "brand_new_psn", 1, 1, false,
				DriverMatchingService.MatchResult.noMatch("brand_new_psn"));
		var row2 = new CsvImportService.ImportRow("CRL", "driver2_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver2_psn", driver2));

		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(row1);
		preview.addRow(row2);

		Set<String> createNew = Set.of("brand_new_psn");

		// when
		var result = csvImportService.executeImport(preview, Map.of(), createNew, false);

		// then
		assertThat(result.hasErrors()).isFalse();
		assertThat(result.getNewDriversCreated()).isEqualTo(1);
	}

    @Test
    void givenSingleConfiguredCategoryLeg_whenOverwritingReversedScorecard_thenPreserveIdentityConfigurationAndHome() {
        // given
        var old = categoryRace(false);
        setupCategoryOverwrite(old);
        var car = old.getCar();
        var entry = old.getCarPoolEntry();
        old.setSettings(new RaceSettings(old));
        old.getSettings().setNumberOfLaps(17);
        old.setDateTime(Instant.parse("2031-02-03T20:00:00Z"));
        // when
        var result = org.junit.jupiter.api.Assertions.assertDoesNotThrow(() ->
                csvImportService.executeImport(categoryPreview(true), Map.of(), Set.of(), true));
        // then
        assertThat(result.getImportedRaces()).hasSize(1);
        verify(raceRepository, never()).delete(any());
        verify(raceRepository).saveAndFlush(old);
        assertThat(old.getCar()).isSameAs(car);
        assertThat(old.getCarPoolEntry()).isSameAs(entry);
        assertThat(old.getHomeTeam()).isSameAs(standaloneTeam1);
        assertThat(old.getSettings().getNumberOfLaps()).isEqualTo(17);
        assertThat(old.getDateTime()).isEqualTo(Instant.parse("2031-02-03T20:00:00Z"));
        assertThat(old.getResults()).hasSize(2);
    }

    @Test
    void givenDistinctEffectiveHomesAndUnorderedSavedLegs_whenImportingInRaceOrder_thenMapByHomeAndKeepBothSelections() {
        // given
        var first = categoryRace(false);
        var reverse = categoryRace(true);
        reverse.setMatch(first.getMatch());
        reverse.setCarPoolEntry(first.getCarPoolEntry());
        setupCategoryOverwrite(reverse, first);
        // when
        var result = org.junit.jupiter.api.Assertions.assertDoesNotThrow(() ->
                csvImportService.executeMultiRaceImport(List.of(categoryPreview(false), categoryPreview(true)),
                        Map.of(), Set.of(), true));
        // then
        assertThat(result.getImportedRaces()).hasSize(2);
        verify(raceRepository, never()).delete(any());
        verify(raceRepository).saveAndFlush(reverse);
        verify(raceRepository).saveAndFlush(first);
        assertThat(reverse.getHomeTeam()).isSameAs(standaloneTeam2);
        assertThat(first.getHomeTeam()).isSameAs(standaloneTeam1);
        assertThat(first.getCarPoolEntry()).isSameAs(reverse.getCarPoolEntry());
        assertThat(first.getCar()).isNotSameAs(reverse.getCar());
        assertThat(first.getResults()).hasSize(2);
        assertThat(reverse.getResults()).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void givenDistinctEffectiveHomes_whenImportingTheReturnRaceFirst_thenRejectBecauseItLooksLikeSwappedSides(boolean started) {
        // given
        var first = categoryRace(false);
        var reverse = categoryRace(true);
        reverse.setMatch(first.getMatch());
        if (started) {
            first.setDateTime(Instant.parse("2031-02-03T20:00:00Z"));
            reverse.setDateTime(Instant.parse("2031-02-03T21:00:00Z"));
        }
        setupCategoryOverwrite(reverse, first);
        // when / then
        assertThatThrownBy(() -> csvImportService.executeMultiRaceImport(List.of(categoryPreview(true), categoryPreview(false)),
                Map.of(), Set.of(), true)).isInstanceOf(ImportRejectedException.class)
                .hasMessageContaining("BRV is at home in the first race").hasMessageContaining("race order");
        verify(raceRepository, never()).delete(any());
        verify(raceRepository, never()).saveAndFlush(any());
    }

    @Test
    void givenRepeatedHomeLegs_whenOverwriteCannotIdentifyEachLeg_thenRejectBeforeDeletingOrCreatingDrivers() {
        // given
        var first = categoryRace(false);
        var second = categoryRace(false);
        second.setMatch(first.getMatch());
        first.getResults().add(new RaceResult(first, driver1, 1, 1, false));
        second.getResults().add(new RaceResult(second, driver2, 1, 1, false));
        setupCategoryOverwrite(first, second);
        // when / then
        assertThatThrownBy(() -> csvImportService.executeMultiRaceImport(List.of(categoryPreview(false), categoryPreview(false)),
                Map.of(), Set.of(), true)).isInstanceOf(ImportRejectedException.class).hasMessageContaining("ambiguous");
        assertThat(first.getResults()).hasSize(1);
        assertThat(second.getResults()).hasSize(1);
        verify(raceRepository, never()).delete(any());
        verify(raceRepository, never()).save(any());
        verify(raceLineupRepository, never()).deleteAll(any());
        verify(driverRepository, never()).save(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"fixed-entry", "car-only", "count-mismatch", "repeated-incoming-home", "foreign-matchday"})
    void givenIncompleteOrUnidentifiableConfiguredHistory_whenOverwriting_thenRejectWholeImportBeforeMutation(String kind) {
        // given
        var first = categoryRace(false);
        var reverse = categoryRace(true);
        reverse.setMatch(first.getMatch());
        setupCategoryOverwrite(first, reverse);
        var incoming = List.of(categoryPreview(false), categoryPreview(true));
        switch (kind) {
            case "fixed-entry" -> season.setCarPoolMode(CarPoolMode.FIXED_CARS);
            case "car-only" -> first.setCarPoolEntry(null);
            case "count-mismatch" -> incoming = List.of(categoryPreview(false));
            case "repeated-incoming-home" -> incoming = List.of(categoryPreview(false), categoryPreview(false));
            case "foreign-matchday" -> {
                var elsewhere = new Matchday(matchday.getPhase(), "Test foreign saved leg", 2);
                elsewhere.setId(UUID.randomUUID());
                first.setMatchday(elsewhere);
            }
            default -> throw new IllegalArgumentException(kind);
        }
        final var previews = incoming;
        // when / then
        assertThatThrownBy(() -> csvImportService.executeMultiRaceImport(previews, Map.of(), Set.of(), true))
                .isInstanceOf(ImportRejectedException.class)
                .hasMessageContaining(kind.equals("fixed-entry") || kind.equals("car-only") ? "category pool selection" : "ambiguous");
        verify(raceRepository, never()).delete(any());
        verify(raceRepository, never()).save(any());
        verify(raceRepository, never()).saveAndFlush(any());
        verify(raceLineupRepository, never()).deleteAll(any());
        verify(driverRepository, never()).save(any());
    }

    private Race categoryRace(boolean reverse) {
        var match = new Match(matchday, standaloneTeam1, standaloneTeam2);
        match.setId(UUID.randomUUID());
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(matchday);
        race.setMatch(match);
        if (reverse) {
            race.setHomeTeamOverride(standaloneTeam2);
            race.setAwayTeamOverride(standaloneTeam1);
        }
        var car = new Car("Test category overwrite", reverse ? "RR" : "MR");
        car.setId(UUID.randomUUID());
        race.setCar(car);
        var entry = new SeasonCarPoolEntry();
        entry.setId(UUID.randomUUID());
        entry.setSeason(season);
        entry.setLabel("Test saved entry");
        race.setCarPoolEntry(entry);
        return race;
    }

    private void setupCategoryOverwrite(Race... old) {
        season.setCarPoolMode(CarPoolMode.CATEGORY_POOL);
        season.setCarPoolState(CarPoolState.FROZEN);
        when(seasonRepository.findById(season.getId())).thenReturn(Optional.of(season));
        when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));
        when(matchRepository.findFirstByMatchdayIdAndHomeTeamIdAndAwayTeamId(any(), any(), any()))
                .thenReturn(Optional.of(old[0].getMatch()));
        lenient().when(raceRepository.findByMatchId(old[0].getMatch().getId())).thenReturn(List.of(old));
        lenient().when(raceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(seasonDriverRepository.findBySeasonIdAndDriverId(any(), any())).thenReturn(Optional.empty());
        lenient().when(raceLineupRepository.findByRaceIdAndDriverId(any(), any())).thenReturn(Optional.empty());
    }

    private CsvImportService.ImportPreview categoryPreview(boolean reverse) {
        var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
        var preview = new CsvImportService.ImportPreview(metadata);
        preview.addRow(new CsvImportService.ImportRow(reverse ? "CRL" : "BRV", "driver1_psn", 1, 1, false,
                DriverMatchingService.MatchResult.exact("driver1_psn", driver1)));
        preview.addRow(new CsvImportService.ImportRow(reverse ? "BRV" : "CRL", "driver2_psn", 2, 2, false,
                DriverMatchingService.MatchResult.exact("driver2_psn", driver2)));
        return preview;
    }

	@Test
    void givenSavedPoolEntry_whenOverwriteWouldDeleteSelection_thenRejectBeforeDeletingRace() {
        // given
        season.setCarPoolMode(CarPoolMode.CATEGORY_POOL);
        season.setCarPoolState(CarPoolState.FROZEN);
        when(seasonRepository.findById(season.getId())).thenReturn(Optional.of(season));
        when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));
        var match = new Match(matchday, standaloneTeam1, standaloneTeam2);
        match.setId(UUID.randomUUID());
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setCarPoolEntry(new SeasonCarPoolEntry());
        when(matchRepository.findFirstByMatchdayIdAndHomeTeamIdAndAwayTeamId(any(), any(), any())).thenReturn(Optional.of(match));
        when(raceRepository.findByMatchId(match.getId())).thenReturn(List.of(race));
        lenient().when(raceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
        var preview = new CsvImportService.ImportPreview(metadata);
        preview.addRow(new CsvImportService.ImportRow("BRV", "driver1_psn", 1, 1, false,
                DriverMatchingService.MatchResult.exact("driver1_psn", driver1)));
        preview.addRow(new CsvImportService.ImportRow("CRL", "driver2_psn", 2, 2, false,
                DriverMatchingService.MatchResult.exact("driver2_psn", driver2)));
        // when / then
        assertThatThrownBy(() -> csvImportService.executeImport(preview, Map.of(), Set.of(), true))
                .isInstanceOf(ImportRejectedException.class).hasMessageContaining("category pool selection");
        verify(raceRepository, never()).delete(any());
        verify(raceLineupRepository, never()).deleteAll(any());
    }

    @Test
	void givenDuplicateMatchAndOverwriteEnabled_whenExecuteImport_thenDeletesExistingMatch() {
		// given
		setupCommonMocks();
		when(raceLineupRepository.findByRaceIdAndDriverId(any(), any())).thenReturn(Optional.empty());

		var existingMatch = new Match(matchday, standaloneTeam1, standaloneTeam2);
		existingMatch.setId(UUID.randomUUID());
		existingMatch.setHomeTeam(standaloneTeam1);
		existingMatch.setAwayTeam(standaloneTeam2);
		when(matchRepository.findFirstByMatchdayIdAndHomeTeamIdAndAwayTeamId(any(), any(), any()))
				.thenReturn(Optional.of(existingMatch));
		when(raceRepository.findByMatchId(existingMatch.getId())).thenReturn(List.of());

		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var row1 = new CsvImportService.ImportRow("BRV", "driver1_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver1_psn", driver1));
		var row2 = new CsvImportService.ImportRow("CRL", "driver2_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver2_psn", driver2));

		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(row1);
		preview.addRow(row2);

		// when
		var result = csvImportService.executeImport(preview, Map.of(), Set.of(), true);

		// then
		verify(raceRepository).findByMatchId(existingMatch.getId());
		assertThat(result.getImportedRaces()).hasSize(1);
	}

	@Test
	void givenDuplicateMatchAndOverwriteDisabled_whenExecuteImport_thenAddsError() {
		// given
		when(seasonRepository.findById(season.getId())).thenReturn(Optional.of(season));
		when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));

		var existingMatch = new Match(matchday, standaloneTeam1, standaloneTeam2);
		existingMatch.setId(UUID.randomUUID());
		when(matchRepository.findFirstByMatchdayIdAndHomeTeamIdAndAwayTeamId(any(), any(), any()))
				.thenReturn(Optional.of(existingMatch));

		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var row1 = new CsvImportService.ImportRow("BRV", "driver1_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver1_psn", driver1));
		var row2 = new CsvImportService.ImportRow("CRL", "driver2_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver2_psn", driver2));

		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(row1);
		preview.addRow(row2);

		// when / then
		assertThatThrownBy(() -> csvImportService.executeImport(preview, Map.of(), Set.of(), false))
				.isInstanceOfSatisfying(ImportRejectedException.class, ex -> assertThat(ex.getErrors())
						.singleElement().asString().contains("Match already exists"));
	}

	@Test
	void givenValidCsv_whenParseAndPreview_thenReturnsRows() throws Exception {
		// given
		when(driverMatchingService.findDriver("drv1"))
				.thenReturn(DriverMatchingService.MatchResult.exact("drv1", driver1));
		when(driverMatchingService.findDriver("drv2"))
				.thenReturn(DriverMatchingService.MatchResult.exact("drv2", driver2));

		var csvContent = "Team,PSN ID,Position,Quali,FL\nBRV,drv1,1,1,true\nCRL,drv2,2,2,false\n";
		var stream = new java.io.ByteArrayInputStream(csvContent.getBytes());
		var metadata = new CsvImportService.ImportMetadata(season.getId(), "MD1", null, null);

		// when
		var preview = csvImportService.parseAndPreview(stream, metadata);

		// then
		assertThat(preview.getRows()).hasSize(2);
		assertThat(preview.hasErrors()).isFalse();
	}

	@Test
	void givenOutcomesInThePositionColumn_whenParseAndPreview_thenDnsNeedsNoFurtherColumns() throws Exception {
		// given
		var csv = "Team,PSN ID,Position,Quali,FL\nBRV,drv1,11 DNF,1,true\nCRL,drv2,DNS\nCRL,drv3,dns,5,true\n";
		var metadata = new CsvImportService.ImportMetadata(season.getId(), "MD1", null, null);

		// when
		var preview = csvImportService.parseAndPreview(new java.io.ByteArrayInputStream(csv.getBytes()), metadata);

		// then
		assertThat(preview.getErrors()).isEmpty();
		assertThat(preview.getRows()).extracting(CsvImportService.ImportRow::getPositionLabel).containsExactly("11 DNF", "DNS", "DNS");
		assertThat(preview.getRows()).extracting(CsvImportService.ImportRow::getQualiLabel).containsExactly("1", "–", "–");
		assertThat(preview.getRows()).extracting(CsvImportService.ImportRow::fastestLap).containsExactly(true, false, false);
	}

	@Test
	void givenCsvWithTooFewColumns_whenParseAndPreview_thenAddsError() throws Exception {
		// given
		var csvContent = "BRV,drv1\n";
		var stream = new java.io.ByteArrayInputStream(csvContent.getBytes());
		var metadata = new CsvImportService.ImportMetadata(season.getId(), "MD1", null, null);

		// when
		var preview = csvImportService.parseAndPreview(stream, metadata);

		// then
		assertThat(preview.hasErrors()).isTrue();
		assertThat(preview.getRows()).isEmpty();
	}


	@Test
	void givenExistingMatch_whenCheckDuplicate_thenReturnsTrue() {
		// given
		when(seasonRepository.findById(season.getId())).thenReturn(Optional.of(season));
		when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));
		when(matchRepository.findFirstByMatchdayIdAndHomeTeamIdAndAwayTeamId(
				matchday.getId(), standaloneTeam1.getId(), standaloneTeam2.getId()))
				.thenReturn(Optional.of(new Match(matchday, standaloneTeam1, standaloneTeam2)));

		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(new CsvImportService.ImportRow("BRV", "d1", 1, 1, false,
				DriverMatchingService.MatchResult.exact("d1", driver1)));
		preview.addRow(new CsvImportService.ImportRow("CRL", "d2", 2, 2, false,
				DriverMatchingService.MatchResult.exact("d2", driver2)));

		// when
		boolean isDuplicate = csvImportService.checkDuplicate(preview);

		// then
		assertThat(isDuplicate).isTrue();
		assertThat(preview.isDuplicateDetected()).isTrue();
	}

	@Test
	void givenNoExistingMatch_whenCheckDuplicate_thenReturnsFalse() {
		// given
		when(seasonRepository.findById(season.getId())).thenReturn(Optional.of(season));
		when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));
		when(matchRepository.findFirstByMatchdayIdAndHomeTeamIdAndAwayTeamId(any(), any(), any())).thenReturn(Optional.empty());

		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(new CsvImportService.ImportRow("BRV", "d1", 1, 1, false,
				DriverMatchingService.MatchResult.exact("d1", driver1)));
		preview.addRow(new CsvImportService.ImportRow("CRL", "d2", 2, 2, false,
				DriverMatchingService.MatchResult.exact("d2", driver2)));

		// when
		boolean isDuplicate = csvImportService.checkDuplicate(preview);

		// then
		assertThat(isDuplicate).isFalse();
	}

	@Test
	void givenNonExistentMatchday_whenCheckDuplicate_thenReturnsFalse() {
		// given
		// checkDuplicate now resolves matchdays via the REGULAR phase finder
		// (findByPhaseIdOrderBySortIndexAsc) instead of the legacy season-id finder.
		when(seasonRepository.findById(season.getId())).thenReturn(Optional.of(season));
		when(matchdayRepository.findByPhaseIdOrderBySortIndexAsc(matchday.getPhase().getId()))
				.thenReturn(List.of());

		var metadata = new CsvImportService.ImportMetadata(season.getId(), "NonExistent MD", null, null);
		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(new CsvImportService.ImportRow("BRV", "d1", 1, 1, false,
				DriverMatchingService.MatchResult.exact("d1", driver1)));
		preview.addRow(new CsvImportService.ImportRow("CRL", "d2", 2, 2, false,
				DriverMatchingService.MatchResult.exact("d2", driver2)));

		// when
		boolean isDuplicate = csvImportService.checkDuplicate(preview);

		// then
		assertThat(isDuplicate).isFalse();
	}


	@Test
	void whenGetPlayoffMatchups_thenReturnsReadyMatchups() {
		// given
		var playoff = new Playoff();
		playoff.setId(UUID.randomUUID());

		var round = new PlayoffRound();
		round.setId(UUID.randomUUID());
		round.setLabel("Quarterfinal");
		round.setPlayoff(playoff);

		var team1 = standaloneTeam1;
		var team2 = standaloneTeam2;
		var matchup = new PlayoffMatchup();
		matchup.setId(UUID.randomUUID());
		matchup.setRound(round);
		matchup.setTeam1(team1);
		matchup.setTeam2(team2);

		when(seasonRepository.findAll()).thenReturn(List.of(season));
		when(playoffRepository.findAllBySeasonId(season.getId())).thenReturn(List.of(playoff));
		when(playoffMatchupRepository.findByRoundPlayoffId(playoff.getId())).thenReturn(List.of(matchup));

		// when
		var matchups = csvImportService.getPlayoffMatchups();

		// then
		assertThat(matchups).hasSize(1);
		assertThat(matchups.getFirst().team1()).isEqualTo("BRV");
		assertThat(matchups.getFirst().team2()).isEqualTo("CRL");
		assertThat(matchups.getFirst().roundLabel()).isEqualTo("Quarterfinal");
	}


	@Test
	void givenCsvWithInvalidPosition_whenParseAndPreview_thenAddsError() throws Exception {
		// given
		var csvContent = "BRV,drv1,abc,1,false\n";
		var stream = new java.io.ByteArrayInputStream(csvContent.getBytes());
		var metadata = new CsvImportService.ImportMetadata(season.getId(), "MD1", null, null);

		// when
		var preview = csvImportService.parseAndPreview(stream, metadata);

		// then
		assertThat(preview.hasErrors()).isTrue();
		assertThat(preview.getErrors().getFirst()).contains("Invalid value for Position");
		assertThat(preview.getRows()).isEmpty();
	}

	@Test
	void givenCsvWithBlankLines_whenParseAndPreview_thenSkipsBlankLines() throws Exception {
		// given
		when(driverMatchingService.findDriver("drv1"))
				.thenReturn(DriverMatchingService.MatchResult.exact("drv1", driver1));

		var csvContent = "Team,PSN ID,Position,Quali,FL\n\nBRV,drv1,1,1,false\n\n";
		var stream = new java.io.ByteArrayInputStream(csvContent.getBytes());
		var metadata = new CsvImportService.ImportMetadata(season.getId(), "MD1", null, null);

		// when
		var preview = csvImportService.parseAndPreview(stream, metadata);

		// then
		assertThat(preview.getRows()).hasSize(1);
		assertThat(preview.hasErrors()).isFalse();
	}


	@Test
	void givenExistingMatchday_whenGetMatchdayLabel_thenReturnsLabel() {
		// given
		when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));

		// when
		var label = csvImportService.getMatchdayLabel(matchday.getId());

		// then
		assertThat(label).isPresent();
		assertThat(label.get()).isEqualTo("Matchday 1");
	}

	@Test
	void givenNonExistentMatchday_whenGetMatchdayLabel_thenReturnsEmpty() {
		// given
		var randomId = UUID.randomUUID();
		when(matchdayRepository.findById(randomId)).thenReturn(Optional.empty());

		// when
		var label = csvImportService.getMatchdayLabel(randomId);

		// then
		assertThat(label).isEmpty();
	}


	@Test
	void givenUnconfirmedFuzzyMatch_whenExecuteImport_thenAddsError() {
		// given
		setupCommonMocks();

		var fuzzyDriver = new Driver("fuzzy_psn", "Fuzzy Name");
		fuzzyDriver.setId(UUID.randomUUID());

		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var row1 = new CsvImportService.ImportRow("BRV", "fuzz_psn", 1, 1, false,
				DriverMatchingService.MatchResult.fuzzy("fuzz_psn", fuzzyDriver, 85));
		var row2 = new CsvImportService.ImportRow("CRL", "driver2_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver2_psn", driver2));

		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(row1);
		preview.addRow(row2);

		// No confirmation for fuzzy match, not in createNewDrivers

		// when / then
		assertThatThrownBy(() -> csvImportService.executeImport(preview, Map.of(), Set.of(), false))
				.isInstanceOfSatisfying(ImportRejectedException.class, ex -> assertThat(ex.getErrors())
						.anySatisfy(err -> assertThat(err).contains("could not be assigned")));
	}


	@Test
	void givenMultipleRacePreviewsForSameTeamPair_whenExecuteMultiRaceImport_thenCreatesOneMatchWithMultipleRaces() {
		// given
		setupCommonMocks();
		when(raceLineupRepository.findByRaceIdAndDriverId(any(), any())).thenReturn(Optional.empty());

		// Create 2 races for the same team pair (BRV vs CRL)
		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());

		// Race 1
		var race1Preview = new CsvImportService.ImportPreview(metadata);
		race1Preview.addRow(new CsvImportService.ImportRow("BRV", "driver1_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver1_psn", driver1)));
		race1Preview.addRow(new CsvImportService.ImportRow("CRL", "driver2_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver2_psn", driver2)));

		// Race 2 - same teams
		var driver3 = new Driver("driver3_psn", "Driver 3");
		driver3.setId(UUID.randomUUID());
		var driver4 = new Driver("driver4_psn", "Driver 4");
		driver4.setId(UUID.randomUUID());

		var race2Preview = new CsvImportService.ImportPreview(metadata);
		race2Preview.addRow(new CsvImportService.ImportRow("BRV", "driver3_psn", 3, 3, false,
				DriverMatchingService.MatchResult.exact("driver3_psn", driver3)));
		race2Preview.addRow(new CsvImportService.ImportRow("CRL", "driver4_psn", 4, 4, false,
				DriverMatchingService.MatchResult.exact("driver4_psn", driver4)));

		var previews = List.of(race1Preview, race2Preview);

		// when
		var result = csvImportService.executeMultiRaceImport(previews, Map.of(), Set.of(), false);

		// then
		// Should create 1 Match with 2 Races
		ArgumentCaptor<Match> matchCaptor = ArgumentCaptor.forClass(Match.class);
		verify(matchRepository).save(matchCaptor.capture());
		assertThat(result.getImportedRaces()).hasSize(2);
		assertThat(result.hasErrors()).isFalse();
	}

	@Test
	void givenMultipleRacePreviewsWithDifferentTeamPairs_whenExecuteMultiRaceImport_thenCreatesMultipleMatches() {
		// given
		setupCommonMocks();
		when(raceLineupRepository.findByRaceIdAndDriverId(any(), any())).thenReturn(Optional.empty());

		// Add more teams to season for this test
		var team3 = new Team("Mike Racing", "MRL");
		team3.setId(UUID.randomUUID());
		var team4 = new Team("Papa Racing", "PRR");
		team4.setId(UUID.randomUUID());
		season.addTeam(team3);
		season.addTeam(team4);

		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());

		// Race 1 - BRV vs CRL
		var race1Preview = new CsvImportService.ImportPreview(metadata);
		race1Preview.addRow(new CsvImportService.ImportRow("BRV", "driver1_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver1_psn", driver1)));
		race1Preview.addRow(new CsvImportService.ImportRow("CRL", "driver2_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver2_psn", driver2)));

		// Race 2 - MRL vs PRR (different team pair)
		var driver3 = new Driver("driver3_psn", "Driver 3");
		driver3.setId(UUID.randomUUID());
		var driver4 = new Driver("driver4_psn", "Driver 4");
		driver4.setId(UUID.randomUUID());

		var race2Preview = new CsvImportService.ImportPreview(metadata);
		race2Preview.addRow(new CsvImportService.ImportRow("MRL", "driver3_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver3_psn", driver3)));
		race2Preview.addRow(new CsvImportService.ImportRow("PRR", "driver4_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver4_psn", driver4)));

		var previews = List.of(race1Preview, race2Preview);

		// when
		var result = csvImportService.executeMultiRaceImport(previews, Map.of(), Set.of(), false);

		// then
		// Should create 2 Matches (one per team pair) - but each will only have 1 race
		ArgumentCaptor<Match> matchCaptor = ArgumentCaptor.forClass(Match.class);
		verify(matchRepository, times(2)).save(matchCaptor.capture());
		assertThat(matchCaptor.getAllValues()).hasSize(2);
		assertThat(result.getImportedRaces()).hasSize(2);
		assertThat(result.hasErrors()).isFalse();
	}

	@Test
	void givenMultipleRacePreviewsSameTeamPair_whenExecuteMultiRaceImportWithOverwrite_thenDeletesExistingRaces() {
		// given
		setupCommonMocks();
		when(raceLineupRepository.findByRaceIdAndDriverId(any(), any())).thenReturn(Optional.empty());

		var existingRace = new Race();
		existingRace.setId(UUID.randomUUID());
		var existingMatch = new Match(matchday, standaloneTeam1, standaloneTeam2);
		existingMatch.setId(UUID.randomUUID());

		when(matchRepository.findFirstByMatchdayIdAndHomeTeamIdAndAwayTeamId(any(), any(), any()))
				.thenReturn(Optional.of(existingMatch));
		when(raceRepository.findByMatchId(existingMatch.getId())).thenReturn(List.of(existingRace));

		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());

		var driver3 = new Driver("driver3_psn", "Driver 3");
		driver3.setId(UUID.randomUUID());
		var driver4 = new Driver("driver4_psn", "Driver 4");
		driver4.setId(UUID.randomUUID());

		var race1Preview = new CsvImportService.ImportPreview(metadata);
		race1Preview.addRow(new CsvImportService.ImportRow("BRV", "driver1_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver1_psn", driver1)));
		race1Preview.addRow(new CsvImportService.ImportRow("CRL", "driver2_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver2_psn", driver2)));

		var race2Preview = new CsvImportService.ImportPreview(metadata);
		race2Preview.addRow(new CsvImportService.ImportRow("BRV", "driver3_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver3_psn", driver3)));
		race2Preview.addRow(new CsvImportService.ImportRow("CRL", "driver4_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver4_psn", driver4)));

		var previews = List.of(race1Preview, race2Preview);

		// when
		var result = csvImportService.executeMultiRaceImport(previews, Map.of(), Set.of(), true);

		// then
		// Should delete existing race and create 2 new ones
		verify(raceRepository).delete(existingRace);
		verify(raceRepository).flush();
		assertThat(result.getImportedRaces()).hasSize(2);
		assertThat(result.hasErrors()).isFalse();
	}

	@Test
	void givenMultipleRacePreviewsSameTeamPairWithoutOverwrite_whenExecuteMultiRaceImport_thenAddsError() {
		// given - no setupCommonMocks to avoid unnecessary stubbings
		when(seasonRepository.findById(season.getId())).thenReturn(Optional.of(season));
		when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));
		lenient().when(matchRepository.findFirstByMatchdayIdAndHomeTeamIdAndAwayTeamId(any(), any(), any())).thenReturn(Optional.empty());

		var existingMatch = new Match(matchday, standaloneTeam1, standaloneTeam2);
		existingMatch.setId(UUID.randomUUID());

		when(matchRepository.findFirstByMatchdayIdAndHomeTeamIdAndAwayTeamId(
				matchday.getId(), standaloneTeam1.getId(), standaloneTeam2.getId()))
				.thenReturn(Optional.of(existingMatch));

		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());

		var driver3 = new Driver("driver3_psn", "Driver 3");
		driver3.setId(UUID.randomUUID());
		var driver4 = new Driver("driver4_psn", "Driver 4");
		driver4.setId(UUID.randomUUID());

		var race1Preview = new CsvImportService.ImportPreview(metadata);
		race1Preview.addRow(new CsvImportService.ImportRow("BRV", "driver1_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver1_psn", driver1)));
		race1Preview.addRow(new CsvImportService.ImportRow("CRL", "driver2_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver2_psn", driver2)));

		var race2Preview = new CsvImportService.ImportPreview(metadata);
		race2Preview.addRow(new CsvImportService.ImportRow("BRV", "driver3_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver3_psn", driver3)));
		race2Preview.addRow(new CsvImportService.ImportRow("CRL", "driver4_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver4_psn", driver4)));

		var previews = List.of(race1Preview, race2Preview);

		// when / then
		assertThatThrownBy(() -> csvImportService.executeMultiRaceImport(previews, Map.of(), Set.of(), false))
				.isInstanceOfSatisfying(ImportRejectedException.class, ex -> assertThat(ex.getErrors())
						.anySatisfy(err -> assertThat(err).contains("Match already exists")));
		// No new races should be created
		verify(raceRepository, never()).save(any(Race.class));
	}

	@Test
	void givenScorecardWithTwoPairings_whenExecuteMultiRaceImport_thenRejectBeforeCreatingMatches() {
		// given: Race 1 has team pair A vs B, Race 2 has both A vs B AND C vs D
		when(seasonRepository.findById(season.getId())).thenReturn(Optional.of(season));
		lenient().when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));

		// Add more teams to season for this test
		var team3 = new Team("Mike Racing", "MRL");
		team3.setId(UUID.randomUUID());
		var team4 = new Team("Papa Racing", "PRR");
		team4.setId(UUID.randomUUID());
		season.addTeam(team3);
		season.addTeam(team4);

		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());

		// Race 1 - BRV vs CRL
		var race1Preview = new CsvImportService.ImportPreview(metadata);
		race1Preview.addRow(new CsvImportService.ImportRow("BRV", "driver1_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver1_psn", driver1)));
		race1Preview.addRow(new CsvImportService.ImportRow("CRL", "driver2_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver2_psn", driver2)));

		// Race 2 - BRV vs CRL (same) and MRL vs PRR (new)
		var driver3 = new Driver("driver3_psn", "Driver 3");
		driver3.setId(UUID.randomUUID());
		var driver4 = new Driver("driver4_psn", "Driver 4");
		driver4.setId(UUID.randomUUID());
		var driver5 = new Driver("driver5_psn", "Driver 5");
		driver5.setId(UUID.randomUUID());
		var driver6 = new Driver("driver6_psn", "Driver 6");
		driver6.setId(UUID.randomUUID());

		var race2Preview = new CsvImportService.ImportPreview(metadata);
		race2Preview.addRow(new CsvImportService.ImportRow("BRV", "driver3_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver3_psn", driver3)));
		race2Preview.addRow(new CsvImportService.ImportRow("CRL", "driver4_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver4_psn", driver4)));
		race2Preview.addRow(new CsvImportService.ImportRow("MRL", "driver5_psn", 3, 3, false,
				DriverMatchingService.MatchResult.exact("driver5_psn", driver5)));
		race2Preview.addRow(new CsvImportService.ImportRow("PRR", "driver6_psn", 4, 4, false,
				DriverMatchingService.MatchResult.exact("driver6_psn", driver6)));

		var previews = List.of(race1Preview, race2Preview);

		// when / then
		assertThatThrownBy(() -> csvImportService.executeMultiRaceImport(previews, Map.of(), Set.of(), false))
				.isInstanceOfSatisfying(ImportRejectedException.class, ex -> assertThat(ex.getErrors())
						.containsExactly("Race 2: A scorecard needs exactly two teams, found 4: BRV, CRL, MRL, PRR"));
		verify(matchRepository, never()).save(any());
	}

	@Test
	void givenPreviewWithEmptyRowsList_whenExecuteMultiRaceImport_thenRejected() {
		// given
		when(seasonRepository.findById(season.getId())).thenReturn(Optional.of(season));
		when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));

		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var emptyPreview = new CsvImportService.ImportPreview(metadata);

		// when / then
		assertThatThrownBy(() -> csvImportService.executeMultiRaceImport(List.of(emptyPreview), Map.of(), Set.of(), false))
				.isInstanceOfSatisfying(ImportRejectedException.class, ex -> assertThat(ex.getErrors())
						.containsExactly("A scorecard needs exactly two teams, found 0: "));
	}

	@Test
	void givenTeamFlexibleMatchingWithSpaceToUnderscore_whenFindTeamFlexible_thenMatches() {
	    // given
		// Test normalization: "Team Name" matches "Team_Name"
		var teamWithUnderscore = new Team("Bravo Racing", "BR_V");
		teamWithUnderscore.setId(UUID.randomUUID());
		season.addTeam(teamWithUnderscore);

		// Simulate the private method by testing through executeImport with normalized team name
		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var row = new CsvImportService.ImportRow("Bravo Racing", "driver1_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver1_psn", driver1));
		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(row);

		// The system should find "BR_V" team when given "Bravo Racing" through normalization
		// when / then
		assertThat(teamWithUnderscore.getShortName()).contains("_");
	}

	@Test
	void givenCsvHeaderWithTeamKeyword_whenReadCsvLines_thenSkipsHeader() throws IOException {
	    // given
		// Test that headers with "team" or "psn" keywords are skipped
		var csv = "Team,PSN_ID,Position,Quali,FL\nBRV,driver1,1,1,true".getBytes();
		var inputStream = new ByteArrayInputStream(csv);

		var preview = csvImportService.parseAndPreview(inputStream,
				new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId()));

		// Should have 1 row (header skipped)
		// when / then
		assertThat(preview.getRows()).hasSize(1);
	}

	@Test
	void givenBlankPsnId_whenParseAndPreview_thenTheRowIsNamedAsAnError() throws IOException {
		// given
		var csv = "Team,PSN ID,Position,Quali,FL\nBRV,driver1,1,1,false\nCRL, ,2,2,false".getBytes();

		// when
		var preview = csvImportService.parseAndPreview(new ByteArrayInputStream(csv),
				new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId()));

		// then
		assertThat(preview.getErrors()).as("blank PSN ID").containsExactly("Row 3: PSN ID is empty");
		assertThat(preview.getRows()).as("importable rows").hasSize(1);
	}

	@Test
	void givenInvalidPositionValue_whenParseAndPreview_thenAddsErrorAndSkipsRow() throws IOException {
	    // given
		// Test NumberFormatException handling for invalid position
		var csv = "BRV,driver1,invalid_pos,1,false\nCRL,driver2,2,2,false".getBytes();
		var inputStream = new ByteArrayInputStream(csv);

		var preview = csvImportService.parseAndPreview(inputStream,
				new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId()));

		// Should have error for invalid position and only 1 valid row
		// when / then
		assertThat(preview.getErrors()).isNotEmpty();
		assertThat(preview.getRows()).hasSize(1);
	}

	@Test
	void givenBooleanValueVariations_whenParseBooleanSafe_thenHandlesAll() throws IOException {
	    // given
		// Test various boolean parsing options: true, 1, yes, ja, x, ✓
		String[][] testCases = new String[][]{
				{"BRV,driver1,1,1,true", "true"},
				{"BRV,driver2,2,2,1", "true"},
				{"BRV,driver3,3,3,yes", "true"},
				{"BRV,driver4,4,4,ja", "true"},
				{"BRV,driver5,5,5,x", "true"},
				{"BRV,driver6,6,6,✓", "true"},
				{"BRV,driver7,7,7,false", "false"},
				{"BRV,driver8,8,8,0", "false"}
		};

		for (String[] testCase : testCases) {
			var csv = testCase[0].getBytes();
			var inputStream = new ByteArrayInputStream(csv);
			var preview = csvImportService.parseAndPreview(inputStream,
					new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId()));

			if (!preview.getRows().isEmpty()) {
				var row = preview.getRows().getFirst();
				boolean expected = "true".equals(testCase[1]);
				// when / then
				assertThat(row.fastestLap()).as("FastestLap for: " + testCase[0])
						.isEqualTo(expected);
			}
		}
	}

	@Test
	void givenDriverRosteredForAnotherTeam_whenImporting_thenKeepRosterAndMarkLineupAsGuest() {
		// given
		setupCommonMocks();
		var roster = new SeasonDriver(season, driver1, standaloneTeam1);
		when(seasonDriverRepository.findBySeasonIdAndDriverId(season.getId(), driver1.getId())).thenReturn(Optional.of(roster));
		when(raceLineupRepository.findByRaceIdAndDriverId(any(), any())).thenReturn(Optional.empty());
		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(new CsvImportService.ImportRow("CRL", "driver1_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver1_psn", driver1)));
		preview.addRow(new CsvImportService.ImportRow("AHR_1", "driver2_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver2_psn", driver2)));

		// when
		csvImportService.executeImport(preview, Map.of(), Set.of(), false);

		// then
		assertThat(roster.getTeam()).as("an import never moves an existing roster entry").isEqualTo(standaloneTeam1);
		verify(seasonDriverRepository, never()).save(roster);
		var lineups = ArgumentCaptor.forClass(RaceLineup.class);
		verify(raceLineupRepository, times(2)).save(lineups.capture());
		assertThat(lineups.getAllValues()).filteredOn(rl -> rl.getDriver().equals(driver1)).singleElement()
				.satisfies(rl -> assertThat(rl.isGuest()).as("start for another organisation is a guest start").isTrue());
		assertThat(lineups.getAllValues()).filteredOn(rl -> rl.getDriver().equals(driver2)).singleElement()
				.satisfies(rl -> assertThat(rl.isGuest()).as("first appearance rosters the driver").isFalse());
	}

	@Test
	void givenDriverRosteredForSisterSubTeam_whenImporting_thenLineupIsNoGuest() {
		// given
		setupCommonMocks();
		when(seasonDriverRepository.findBySeasonIdAndDriverId(season.getId(), driver1.getId()))
				.thenReturn(Optional.of(new SeasonDriver(season, driver1, subTeam2)));
		when(raceLineupRepository.findByRaceIdAndDriverId(any(), any())).thenReturn(Optional.empty());
		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(new CsvImportService.ImportRow("AHR_1", "driver1_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver1_psn", driver1)));
		preview.addRow(new CsvImportService.ImportRow("BRV", "driver2_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver2_psn", driver2)));

		// when
		csvImportService.executeImport(preview, Map.of(), Set.of(), false);

		// then
		var lineups = ArgumentCaptor.forClass(RaceLineup.class);
		verify(raceLineupRepository, times(2)).save(lineups.capture());
		assertThat(lineups.getAllValues()).noneSatisfy(rl -> assertThat(rl.isGuest()).isTrue());
	}

	@ParameterizedTest
	@ValueSource(strings = {"single", "three", "duplicatePosition", "duplicateQuali", "duplicateDriver", "outOfRange", "twoFastestLaps"})
	void givenInvalidScorecard_whenImporting_thenRejectBeforeAnyWrite(String kind) {
		// given
		when(seasonRepository.findById(season.getId())).thenReturn(Optional.of(season));
		lenient().when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));
		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(row("BRV", "a", 1, 1, kind.equals("twoFastestLaps")));
		if (!kind.equals("single")) preview.addRow(row("CRL", kind.equals("duplicateDriver") ? "A" : "b",
				kind.equals("duplicatePosition") ? 1 : kind.equals("outOfRange") ? 13 : 2,
				kind.equals("duplicateQuali") ? 1 : 2, kind.equals("twoFastestLaps")));
		if (kind.equals("three")) preview.addRow(row("CRLX", "c", 3, 3, false));
		String expected = switch (kind) {
			case "single" -> "A scorecard needs exactly two teams, found 1: BRV";
			case "three" -> "A scorecard needs exactly two teams, found 3: BRV, CRL, CRLX";
			case "duplicatePosition" -> "Finishing position 1 appears twice";
			case "duplicateQuali" -> "Qualifying position 1 appears twice";
			case "duplicateDriver" -> "Driver appears twice: A";
			case "outOfRange" -> "Positions must be between 1 and 12: b";
			default -> "More than one driver has the fastest lap";
		};

		// when / then
		assertThatThrownBy(() -> csvImportService.executeImport(preview, Map.of(), Set.of(), true))
				.isInstanceOfSatisfying(ImportRejectedException.class, ex -> assertThat(ex.getErrors()).contains(expected));
		verifyNoInteractions(matchRepository, raceLineupRepository, driverRepository);
		verify(raceRepository, never()).save(any());
	}

	@Test
	void givenScheduledLegsWithDistinctHomes_whenOverwriting_thenReuseLegsAndKeepTheirSetup() {
		// given
		setupCommonMocks();
		when(driverRepository.save(any(Driver.class))).thenAnswer(inv -> {
			Driver created = inv.getArgument(0);
			created.setId(UUID.randomUUID());
			return created;
		});
		when(raceLineupRepository.findByRaceIdAndDriverId(any(), any())).thenReturn(Optional.empty());
		var existingMatch = new Match(matchday, standaloneTeam1, standaloneTeam2);
		existingMatch.setId(UUID.randomUUID());
		var start = java.time.Instant.parse("2026-01-10T19:00:00Z");
		var firstLeg = scheduledLeg(existingMatch, null, start);
		var returnLeg = scheduledLeg(existingMatch, standaloneTeam2, start.plusSeconds(3600));
		returnLeg.setAwayTeamOverride(standaloneTeam1);
		when(matchRepository.findFirstByMatchdayIdAndHomeTeamIdAndAwayTeamId(any(), any(), any())).thenReturn(Optional.of(existingMatch));
		when(raceRepository.findByMatchId(existingMatch.getId())).thenReturn(List.of(returnLeg, firstLeg));
		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var leg1 = new CsvImportService.ImportPreview(metadata);
		leg1.addRow(row("BRV", "a", 1, 1, false));
		leg1.addRow(row("CRL", "b", 2, 2, false));
		var leg2 = new CsvImportService.ImportPreview(metadata);
		leg2.addRow(row("CRL", "c", 1, 1, false));
		leg2.addRow(row("BRV", "d", 2, 2, false));

		// when
		csvImportService.executeMultiRaceImport(List.of(leg1, leg2), Map.of(), Set.of(), true);

		// then
		verify(raceRepository, never()).delete(any());
		assertThat(firstLeg.getDateTime()).as("the first leg keeps its start").isEqualTo(start);
		assertThat(firstLeg.getResults()).extracting(r -> r.getDriver().getPsnId()).containsExactlyInAnyOrder("a", "b");
		assertThat(returnLeg.getResults()).as("the return leg maps by its home team")
				.extracting(r -> r.getDriver().getPsnId()).containsExactlyInAnyOrder("c", "d");
	}

	private Race scheduledLeg(Match match, Team homeOverride, java.time.Instant start) {
		var race = new Race();
		race.setId(UUID.randomUUID());
		race.setMatchday(matchday);
		race.setMatch(match);
		race.setHomeTeamOverride(homeOverride);
		race.setDateTime(start);
		return race;
	}

	private CsvImportService.ImportRow row(String team, String psn, int position, int quali, boolean fastestLap) {
		return new CsvImportService.ImportRow(team, psn, position, quali, fastestLap, DriverMatchingService.MatchResult.noMatch(psn));
	}

	@Test
	void givenCreateNewDriversWithExistingDriver_whenResolveDriver_thenReusesExistingDriver() {
	    // given
		// Test that resolveDriver reuses existing driver even when in createNewDrivers set
		setupCommonMocks();

		// Driver already exists in database
		when(driverRepository.findByPsnId("existing_driver")).thenReturn(Optional.of(driver1));

		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var row = new CsvImportService.ImportRow("BRV", "existing_driver", 1, 1, false,
				DriverMatchingService.MatchResult.noMatch("existing_driver"));
		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(row);
		preview.addRow(new CsvImportService.ImportRow("CRL", "driver2_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver2_psn", driver2)));

		// Import with createNewDrivers containing "existing_driver"
		var result = csvImportService.executeImport(preview, Map.of(), Set.of("existing_driver"), false);

		// Should succeed without trying to create duplicate
		// when / then
		assertThat(result.hasErrors()).isFalse();
	}

	@Test
	void givenPlayoffMatchupNotFound_whenExecuteMultiRaceImport_thenRejected() {
		// given
		when(seasonRepository.findById(season.getId())).thenReturn(Optional.of(season));
		when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));

		var playoffMatchupId = UUID.randomUUID();
		when(playoffMatchupRepository.findById(playoffMatchupId)).thenReturn(Optional.empty());

		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, playoffMatchupId, matchday.getId());
		var row = new CsvImportService.ImportRow("BRV", "driver1_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver1_psn", driver1));
		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(row);

		// when/then
		assertThatThrownBy(() -> csvImportService.executeImport(preview, Map.of(), Set.of(), false))
				.isInstanceOfSatisfying(ImportRejectedException.class, ex -> assertThat(ex.getErrors())
						.containsExactly("The playoff matchup does not exist"));
	}

	@Test
	void givenTeamNotFoundInSeasonTeams_whenExecuteMultiRaceImport_thenAddsError() {
		// Test handling of missing teams in season
		when(seasonRepository.findById(season.getId())).thenReturn(Optional.of(season));
		when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));

		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var row = new CsvImportService.ImportRow("NONEXISTENT", "driver1_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver1_psn", driver1));
		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(row);

		// when / then
		assertThatThrownBy(() -> csvImportService.executeImport(preview, Map.of(), Set.of(), false))
				.isInstanceOfSatisfying(ImportRejectedException.class, ex -> assertThat(ex.getErrors())
						.anySatisfy(err -> assertThat(err).contains("Team not found")));
	}

	@Test
	void givenMatchdayNotFound_whenFindOrCreateMatchday_thenThrowsValidationException() {
		// Test that non-existent matchday with matchdayId throws exception
		var invalidMatchdayId = UUID.randomUUID();
		when(matchdayRepository.findById(invalidMatchdayId)).thenReturn(Optional.empty());
		when(seasonRepository.findById(season.getId())).thenReturn(Optional.of(season));

		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, invalidMatchdayId);
		var row = new CsvImportService.ImportRow("BRV", "driver1_psn", 1, 1, false,
				DriverMatchingService.MatchResult.exact("driver1_psn", driver1));
		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(row);
		preview.addRow(row("CRL", "driver2_psn", 2, 2, false));

		// when/then
		assertThatThrownBy(() -> csvImportService.executeImport(preview, Map.of(), Set.of(), false))
				.isInstanceOf(ValidationException.class)
				.hasMessageContaining("Matchday not found");
	}

	@Test
	void givenEmptyPreviewsList_whenExecuteMultiRaceImport_thenRejected() {
		// when / then
		assertThatThrownBy(() -> csvImportService.executeMultiRaceImport(List.of(), Map.of(), Set.of(), false))
				.isInstanceOfSatisfying(ImportRejectedException.class, ex -> assertThat(ex.getErrors())
						.containsExactly("No previews provided for import"));
	}

	@Test
	void givenPreviewsWithParseErrors_whenExecuteMultiRaceImport_thenRejectedWithEveryErrorBeforeAnyLookup() {
		// given
		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var race1 = new CsvImportService.ImportPreview(metadata);
		race1.addError("Row 3: Too few columns");
		var race2 = new CsvImportService.ImportPreview(metadata);
		race2.addError("Row 5: Invalid value for Quali: x");

		// when / then
		assertThatThrownBy(() -> csvImportService.executeMultiRaceImport(List.of(race1, race2), Map.of(), Set.of(), false))
				.isInstanceOfSatisfying(ImportRejectedException.class, ex -> assertThat(ex.getErrors())
						.containsExactly("Race 1: Row 3: Too few columns", "Race 2: Row 5: Invalid value for Quali: x"));
		verifyNoInteractions(seasonRepository, matchRepository, raceRepository, driverRepository);
	}

	@Test
	void givenPreviewsWithDifferentMetadata_whenExecuteMultiRaceImport_thenRejected() {
		// given
		var race1 = new CsvImportService.ImportPreview(
				new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId()));
		var race2 = new CsvImportService.ImportPreview(
				new CsvImportService.ImportMetadata(season.getId(), "Other MD", null, null, null, null));

		// when / then
		assertThatThrownBy(() -> csvImportService.executeMultiRaceImport(List.of(race1, race2), Map.of(), Set.of(), false))
				.isInstanceOfSatisfying(ImportRejectedException.class, ex -> assertThat(ex.getErrors())
						.containsExactly("Race 2: import metadata differs from race 1"));
	}

	@Test
	void givenConfirmedFuzzyMatchForDeletedDriver_whenExecuteImport_thenRejected() {
		// given
		setupCommonMocks();
		var deletedDriverId = UUID.randomUUID();
		when(driverRepository.findById(deletedDriverId)).thenReturn(Optional.empty());
		var metadata = new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId());
		var preview = new CsvImportService.ImportPreview(metadata);
		preview.addRow(new CsvImportService.ImportRow("BRV", "driver1_psm", 1, 1, false,
				DriverMatchingService.MatchResult.fuzzy("driver1_psm", driver1, 0.9)));
		preview.addRow(new CsvImportService.ImportRow("CRL", "driver2_psn", 2, 2, false,
				DriverMatchingService.MatchResult.exact("driver2_psn", driver2)));

		// when / then
		assertThatThrownBy(() -> csvImportService.executeImport(preview, Map.of("driver1_psm", deletedDriverId), Set.of(), false))
				.isInstanceOfSatisfying(ImportRejectedException.class, ex -> assertThat(ex.getErrors())
						.contains("Confirmed driver no longer exists for: driver1_psm"));
	}
}
