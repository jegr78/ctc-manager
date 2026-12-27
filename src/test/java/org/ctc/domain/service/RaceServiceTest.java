package org.ctc.domain.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RaceServiceTest {
    @org.mockito.Mock private ScoreWriteLockService scoreLocks;
    @Mock private IncidentLifecycleGuard incidentGuard;
    @Mock private RacePenaltyLifecycleGuard penaltyGuard;
    @org.mockito.Mock private org.ctc.domain.service.RaceDisqualificationLifecycleGuard disqualificationGuard;

    @Mock private RaceRepository raceRepository;
    @Mock private MatchRepository matchRepository;
    @Mock private MatchdayRepository matchdayRepository;
    @Mock private SeasonRepository seasonRepository;
    @Mock private TeamRepository teamRepository;
    @Mock private DriverRepository driverRepository;
    @Mock private SeasonDriverRepository seasonDriverRepository;
    @Mock private RaceLineupRepository raceLineupRepository;
    @Mock private CarRepository carRepository;
    @Mock private TrackRepository trackRepository;
    @Mock private SeasonTeamRepository seasonTeamRepository;
    @Mock private ScoringService scoringService;
    @Mock private org.ctc.admin.service.TeamCardService teamCardService;
    @Mock private RaceCalendarService raceCalendarService;
    @Mock private ApplicationEventPublisher eventPublisher;

    @Mock
    private MatchGroupService matchGroups;

    @Mock private PlayoffCarSelectionService playoffSelections;

    @InjectMocks
    private RaceService service;


    @BeforeEach
    void setUpSelectionPolicy() {
        org.springframework.test.util.ReflectionTestUtils.setField(service, "pickGuard",
                new PickLifecycleGuard(org.mockito.Mockito.mock(MatchdayPickRepository.class), org.mockito.Mockito.mock(org.ctc.domain.repository.LineupSubmissionRepository.class), org.mockito.Mockito.mock(org.ctc.domain.repository.LineupWindowEventRepository.class)));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "trackSelections",
                new RaceTrackSelectionService(raceRepository, org.mockito.Mockito.mock(PickReservationService.class)));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "settingsApplication",
                new RaceSettingsApplicationService(carRepository, trackRepository, null));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "carSelections",
                new RaceCarSelectionService(seasonRepository, teamRepository, raceRepository,
                        org.mockito.Mockito.mock(PickReservationService.class)));
        lenient().when(raceRepository.findByIdForSelectionUpdate(any())).thenAnswer(inv -> raceRepository.findById(inv.getArgument(0)));
        lenient().when(raceRepository.findBySeasonForSelectionUpdate(any())).thenAnswer(inv -> raceRepository.findByMatchdaySeasonId(inv.getArgument(0)));
    }

    @Test
    void givenCategorySeasonWithoutSelection_whenSaving_thenDraftSettingsRemainSavable() {
        // given
        var matchday = createMatchday();
        matchday.getSeason().setCarPoolMode(CarPoolMode.CATEGORY_POOL);
        var home = createTeam("HOME", "Home");
        var away = createTeam("AWAY", "Away");
        when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));
        when(teamRepository.findById(home.getId())).thenReturn(Optional.of(home));
        when(teamRepository.findById(away.getId())).thenReturn(Optional.of(away));
        // when
        var result = service.saveRace(null, matchday.getId(), home.getId(), away.getId(), null, null, null,
                12, null, null, null, null, null, TimeProgressionMode.MULTIPLIER, 0, null, null, null, null);
        // then
        assertThat(result.success()).isTrue();
        var saved = org.mockito.ArgumentCaptor.forClass(Race.class);
        verify(raceRepository).save(saved.capture());
        assertThat(saved.getValue().getCar()).isNull();
        assertThat(saved.getValue().getCarPoolEntry()).isNull();
        assertThat(saved.getValue().getSettings().getNumberOfLaps()).isEqualTo(12);
        assertThat(saved.getValue().getSettings().getTimeProgressionMultiplier()).isZero();
    }

    @Test
    void givenSavedPoolEntry_whenLegacySaveClearsCar_thenRejectWithoutChangingTheSelection() {
        // given
        var matchday = createMatchday();
        matchday.getSeason().setCarPoolMode(CarPoolMode.CATEGORY_POOL);
        var home = createTeam("HOME", "Home");
        var away = createTeam("AWAY", "Away");
        var car = new Car("Fixture", "Selected member");
        car.setId(UUID.randomUUID());
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(matchday);
        race.setMatch(new Match(matchday, home, away));
        race.setCar(car);
        var entry = new SeasonCarPoolEntry();
        race.setCarPoolEntry(entry);
        when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));
        when(teamRepository.findById(home.getId())).thenReturn(Optional.of(home));
        when(teamRepository.findById(away.getId())).thenReturn(Optional.of(away));
        when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
        // when
        var result = service.saveRace(race.getId(), matchday.getId(), home.getId(), away.getId(), null, null, null,
                null, null, null, null, null, null, 1, null, null, null, null);
        // then
        assertThat(result.success()).isFalse();
        assertThat(result.message()).contains("category pool entry");
        assertThat(race.getCar()).isSameAs(car);
        assertThat(race.getCarPoolEntry()).isSameAs(entry);
        verify(raceRepository, never()).save(any());
    }

    @Test
    void givenCategorySeason_whenLegacyCarSelectionIsSubmitted_thenRejectBeforeAnyMutation() {
        // given
        var matchday = createMatchday();
        matchday.getSeason().setCarPoolMode(CarPoolMode.CATEGORY_POOL);
        var home = createTeam("HOME", "Home");
        var away = createTeam("AWAY", "Away");
        var car = new Car("Fixture", "Car");
        car.setId(UUID.randomUUID());
        matchday.getSeason().getCars().add(car);
        when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));
        lenient().when(teamRepository.findById(home.getId())).thenReturn(Optional.of(home));
        lenient().when(teamRepository.findById(away.getId())).thenReturn(Optional.of(away));
        lenient().when(carRepository.findById(car.getId())).thenReturn(Optional.of(car));
        // when
        var result = service.saveRace(null, matchday.getId(), home.getId(), away.getId(), null, car.getId(), null,
                null, null, null, null, null, null, 1, null, null, null, null);
        // then
        assertThat(result.success()).isFalse();
        assertThat(result.message()).contains("category pool entry");
        verify(seasonRepository).findByIdForUpdate(matchday.getSeason().getId());
        verify(raceRepository, never()).save(any());
        verify(matchRepository, never()).save(any());
    }

    @Test
    void givenNegativeLegacyMultiplier_whenSaving_thenRejectsBeforeReadingRepositories() {
        org.assertj.core.api.Assertions.assertThatCode(() -> {
            // given / when
            var result = service.saveRace(null, null, null, null, null, null, null,
                    null, null, null, null, null, null, -1, null, null, null, null);
            // then
            assertThat(result.success()).isFalse();
            assertThat(result.message()).isEqualTo("Time multiplier must be a nonnegative integer.");
            verifyNoInteractions(raceRepository, matchdayRepository, teamRepository);
        }).doesNotThrowAnyException();
    }

    @Test
    void givenMissingModeOrInvalidNumericValue_whenSaving_thenRejectsBeforeReadingRepositories() {
        org.assertj.core.api.Assertions.assertThatCode(() -> {
            // given / when / then
            for (Integer value : new Integer[]{-1}) {
                var result = service.saveRace(null, null, null, null, null, null, null,
                        null, null, null, null, null, null, TimeProgressionMode.MULTIPLIER, value,
                        null, null, null, null);
                assertThat(result.success()).isFalse();
                assertThat(result.message()).isEqualTo("Time multiplier must be a nonnegative integer.");
            }
            var result = service.saveRace(null, null, null, null, null, null, null,
                    null, null, null, null, null, null, null, 0, null, null, null, null);
            assertThat(result.success()).isFalse();
            assertThat(result.message()).isEqualTo("Choose a time progression mode.");
            verifyNoInteractions(raceRepository, matchdayRepository, teamRepository);
        }).doesNotThrowAnyException();
    }

    @Test
    void givenInvalidTimeProgression_whenSaving_thenRejectsBeforeAnyMutation() {
        org.assertj.core.api.Assertions.assertThatCode(() -> {
            // given / when
            var result = service.saveRace(null, null, null, null, null, null, null,
                    null, null, null, null, null, null,
                    org.ctc.domain.model.TimeProgressionMode.EQUAL_CONDITIONS, 0,
                    null, null, null, null);
            // then
            assertThat(result.success()).isFalse();
            assertThat(result.message()).isEqualTo("Equal Conditions requires an empty time multiplier.");
            verifyNoInteractions(raceRepository, matchdayRepository, teamRepository);
        }).doesNotThrowAnyException();
    }

    @Test
    void givenMatchdayId_whenGetRaceListData_thenReturnsFilteredRaces() {
        // given
        var matchdayId = UUID.randomUUID();
        var race = createRaceWithScore(10, 5);
        var matchday = new Matchday();
        matchday.setId(matchdayId);

        when(raceRepository.findByMatchdayId(matchdayId)).thenReturn(List.of(race));
        when(matchdayRepository.findById(matchdayId)).thenReturn(Optional.of(matchday));
        when(seasonRepository.findAll()).thenReturn(List.of());

        // when
        var result = service.getRaceListData(matchdayId, null);

        // then
        assertThat(result.races()).hasSize(1);
        assertThat(result.matchday()).isNotNull();
        assertThat(result.raceScores()).containsKey(race.getId());
        assertThat(result.selectedSeasonId()).isNull();
    }

    @Test
    void givenSeasonId_whenGetRaceListData_thenReturnsFilteredRaces() {
        // given
        var seasonId = UUID.randomUUID();
        when(raceRepository.findByMatchdaySeasonId(seasonId)).thenReturn(List.of());
        when(seasonRepository.findAll()).thenReturn(List.of());

        // when
        var result = service.getRaceListData(null, seasonId);

        // then
        assertThat(result.selectedSeasonId()).isEqualTo(seasonId);
        assertThat(result.matchday()).isNull();
    }

    @Test
    void givenNoFilter_whenGetRaceListData_thenReturnsAllRaces() {
        // given
        when(raceRepository.findAll()).thenReturn(List.of());
        when(seasonRepository.findAll()).thenReturn(List.of());

        // when
        var result = service.getRaceListData(null, null);

        // then
        assertThat(result.races()).isEmpty();
        verify(raceRepository).findAll();
    }


    @Test
    void givenNewRaceData_whenSaveRace_thenCreatesMatchAndSaves() {
        // given
        var matchdayId = UUID.randomUUID();
        var homeTeamId = UUID.randomUUID();
        var awayTeamId = UUID.randomUUID();

        var matchday = createMatchday();
        var homeTeam = createTeam("HOM", "Home");
        var awayTeam = createTeam("AWY", "Away");

        when(matchdayRepository.findById(matchdayId)).thenReturn(Optional.of(matchday));
        when(teamRepository.findById(homeTeamId)).thenReturn(Optional.of(homeTeam));
        when(teamRepository.findById(awayTeamId)).thenReturn(Optional.of(awayTeam));
        when(matchRepository.save(any(Match.class))).thenAnswer(inv -> inv.getArgument(0));
        when(raceRepository.save(any(Race.class))).thenAnswer(inv -> inv.getArgument(0));

        // when
        var result = service.saveRace(null, matchdayId, homeTeamId, awayTeamId,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null);

        // then
        assertThat(result.success()).isTrue();
        assertThat(result.message()).contains("HOM").contains("AWY");
        verify(raceRepository).save(any(Race.class));
    }

    @Test
    void givenCarNotInSeasonPool_whenSaveRace_thenReturnsError() {
        // given
        var matchdayId = UUID.randomUUID();
        var homeTeamId = UUID.randomUUID();
        var awayTeamId = UUID.randomUUID();
        var carId = UUID.randomUUID();

        var matchday = createMatchday();
        var homeTeam = createTeam("HOM", "Home");
        var awayTeam = createTeam("AWY", "Away");
        var car = new Car();
        car.setId(carId);

        when(matchdayRepository.findById(matchdayId)).thenReturn(Optional.of(matchday));
        when(teamRepository.findById(homeTeamId)).thenReturn(Optional.of(homeTeam));
        when(teamRepository.findById(awayTeamId)).thenReturn(Optional.of(awayTeam));
        when(carRepository.findById(carId)).thenReturn(Optional.of(car));

        // when
        var result = service.saveRace(null, matchdayId, homeTeamId, awayTeamId,
                null, carId, null, null, null, null, null, null, null, null, null, null, null, null);

        // then
        assertThat(result.success()).isFalse();
        assertThat(result.message()).contains("Car is not in this season's pool");
    }


    @Test
    void givenResultData_whenSaveResults_thenCalculatesPointsAndAggregates() {
        // given
        var raceId = UUID.randomUUID();
        var driverId = UUID.randomUUID();
        var race = createRaceWithScoring();
        race.setId(raceId);

        var rd = new RaceService.RaceResultData(driverId, "TestPSN", "HOM", 1, 1, true);

        var driver = new Driver("TestPSN", "TestNick");
        driver.setId(driverId);

        when(raceRepository.findById(raceId)).thenReturn(Optional.of(race));
        when(driverRepository.findById(driverId)).thenReturn(Optional.of(driver));

        when(scoringService.calculateRaceTotals(race, race.getHomeTeam().getId())).thenReturn(RacePenaltyTotals.calculate(0, 0, 0, 0));
        // when
        var message = service.saveResults(raceId, List.of(rd));

        // then
        assertThat(message).contains("Results saved");
        verify(scoringService).calculatePoints(eq(race.getResults()), eq(race.getMatchday().getPhase().getRaceScoring()));
        verify(scoringService).aggregateMatchScores(race);
        verify(eventPublisher).publishEvent(new RaceResultsSavedEvent(raceId));
    }

    @Test
    void givenAStoredSharedQualifyingPosition_whenSavedUnchanged_thenRejected() {
        // given
        var race = createRaceWithScoring();
        race.setId(UUID.randomUUID());
        when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
        for (int position = 1; position <= 2; position++) {
            var driver = new Driver("Test_shared_" + position, "Test Shared");
            driver.setId(UUID.randomUUID());
            race.getResults().add(new RaceResult(race, driver, position, 1, false));
        }
        var rows = race.getResults().stream().map(result -> new RaceService.RaceResultData(result.getDriver().getId(),
                result.getDriver().getPsnId(), null, result.getPosition(), result.getQualiPosition(), false)).toList();

        // when / then
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.saveResults(race.getId(), rows)).as("a stored shared position is no exception")
                .isInstanceOf(org.ctc.domain.exception.BusinessRuleException.class).hasMessage("Results require unique qualifying positions");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "1, false, Results require unique qualifying positions",
            "2, true, Only one driver can hold the fastest lap"})
    void givenTwoDriversWithOneBonus_whenSaveResults_thenRejectedWithoutChanges(int secondQuali, boolean secondFastest, String message) {
        // given
        var race = createRaceWithScoring();
        race.setId(UUID.randomUUID());
        when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
        var rows = List.of(new RaceService.RaceResultData(UUID.randomUUID(), "Test_first", null, 1, 1, true),
                new RaceService.RaceResultData(UUID.randomUUID(), "Test_second", null, 2, secondQuali, secondFastest));

        // when / then
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.saveResults(race.getId(), rows)).as("both drivers would get the bonus")
                .isInstanceOf(org.ctc.domain.exception.BusinessRuleException.class).hasMessage(message);
        assertThat(race.getResults()).as("results").isEmpty();
        verify(raceRepository, never()).saveAndFlush(any());
    }

    @Test
    void givenMatchWithoutOpponent_whenSavingAScore_thenRejectedWithReason() {
        // given
        var raceId = UUID.randomUUID();
        var race = createRaceWithScoring();
        race.setId(raceId);
        race.getMatch().setAwayTeam(null);
        when(raceRepository.findById(raceId)).thenReturn(Optional.of(race));
        var row = new RaceService.RaceResultData(UUID.randomUUID(), "TestPSN", "HOM", 1, 1, true);

        // when / then
        for (org.assertj.core.api.ThrowableAssert.ThrowingCallable save : List.<org.assertj.core.api.ThrowableAssert.ThrowingCallable>of(
                () -> service.saveResults(raceId, List.of(row)), () -> service.quickScore(raceId, 10, 5))) {
            org.assertj.core.api.Assertions.assertThatThrownBy(save).as("there is no opponent to score against")
                    .isInstanceOf(org.ctc.domain.exception.BusinessRuleException.class)
                    .hasMessage("Set both teams before entering a score");
        }
        verify(raceRepository, never()).saveAndFlush(any());
        verify(raceRepository, never()).save(any());
    }

    @Test
    void givenNullDriverId_whenSaveResults_thenDriverLookupSkipped() {
        // given
        var raceId = UUID.randomUUID();
        var race = createRaceWithScoring();
        race.setId(raceId);

        var rd = new RaceService.RaceResultData(null, null, null, 0, 0, false);

        when(raceRepository.findById(raceId)).thenReturn(Optional.of(race));

        // when
        service.saveResults(raceId, List.of(rd));

        // then
        verify(driverRepository, never()).findById(any());
    }


    @Test
    void givenRace_whenQuickScore_thenMatchScoresUpdated() {
        // given
        var raceId = UUID.randomUUID();
        var race = createRaceWithScore(0, 0);
        race.setId(raceId);

        when(raceRepository.findById(raceId)).thenReturn(Optional.of(race));
        when(raceRepository.save(any(Race.class))).thenAnswer(inv -> inv.getArgument(0));

        // when
        var message = service.quickScore(raceId, 42, 38);

        // then
        assertThat(message).contains("42").contains("38");
        assertThat(race.getMatch().getHomeScore()).isEqualTo(42);
        assertThat(race.getMatch().getAwayScore()).isEqualTo(38);
    }


    @Test
    void givenPlayoffRaceWithoutMatch_whenQuickScore_thenRejectedInsteadOfReportingASavedScore() {
        // given
        var raceId = UUID.randomUUID();
        var matchup = new PlayoffMatchup();
        matchup.setTeam1(createTeam("HOM", "Home"));
        matchup.setTeam2(createTeam("AWY", "Away"));
        var race = new Race();
        race.setId(raceId);
        race.setMatchday(createMatchday());
        race.setPlayoffMatchup(matchup);
        when(raceRepository.findById(raceId)).thenReturn(Optional.of(race));
        // when / then
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.quickScore(raceId, 3, 1))
                .isInstanceOf(org.ctc.domain.exception.BusinessRuleException.class)
                .hasMessage("A playoff race has no quick score. Enter its driver results");
    }

    @Test
    void givenImportedPlayoffLegWithMatch_whenQuickScore_thenRejectedWithoutTouchingTheMatch() {
        // given
        var raceId = UUID.randomUUID();
        var race = createRaceWithScore(0, 0);
        race.setId(raceId);
        race.setPlayoffMatchup(new PlayoffMatchup());
        when(raceRepository.findById(raceId)).thenReturn(Optional.of(race));
        // when / then
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.quickScore(raceId, 3, 1))
                .isInstanceOf(org.ctc.domain.exception.BusinessRuleException.class)
                .hasMessage("A playoff race has no quick score. Enter its driver results");
        assertThat(race.getMatch().getHomeScore()).as("match score").isZero();
    }

    @Test
    void givenBye_whenQuickScore_thenRejected() {
        // given
        var raceId = UUID.randomUUID();
        var race = createRaceWithScore(0, 0);
        race.setId(raceId);
        race.getMatch().setBye(true);
        when(raceRepository.findById(raceId)).thenReturn(Optional.of(race));
        // when / then
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.quickScore(raceId, 3, 1))
                .isInstanceOf(org.ctc.domain.exception.BusinessRuleException.class).hasMessage("A bye has no score");
    }

    @Test
    void givenTieBreakPhase_whenTiedQuickScore_thenRejectedBeforeMutation() {
        // given
        var raceId = UUID.randomUUID();
        var race = createRaceWithScore(0, 0);
        race.setId(raceId);
        race.getMatch().getMatchday().getPhase().setTieBreakRaceWinner(true);
        when(raceRepository.findById(raceId)).thenReturn(Optional.of(race));
        // when / then
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.quickScore(raceId, 40, 40))
                .isInstanceOf(org.ctc.domain.exception.BusinessRuleException.class)
                .hasMessage("Enter driver results for at least one race to break the tie");
        assertThat(race.getMatch().getHomeScore()).as("score unchanged").isZero();
        verify(scoringService, never()).aggregateMatchScores(any());
    }

    @Test
    void givenTieBreakPhaseAndOtherLegWithResults_whenTiedQuickScore_thenRejected() {
        // given
        var raceId = UUID.randomUUID();
        var race = createRaceWithScore(20, 20);
        race.setId(raceId);
        race.getMatch().getMatchday().getPhase().setTieBreakRaceWinner(true);
        var scoredLeg = new Race();
        scoredLeg.setId(UUID.randomUUID());
        scoredLeg.setMatch(race.getMatch());
        scoredLeg.getResults().add(new RaceResult(scoredLeg, new Driver("t_tb_leg", "TB leg"), 1, 1, false));
        when(raceRepository.findById(raceId)).thenReturn(Optional.of(race));
        lenient().when(raceRepository.findByMatchId(race.getMatch().getId())).thenReturn(List.of(race, scoredLeg));
        // when / then
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.quickScore(raceId, 40, 40))
                .as("a whole-match quick score replaces every leg, so a tie stays unresolved")
                .isInstanceOf(org.ctc.domain.exception.BusinessRuleException.class);
    }

    @Test
    void givenPhaseWithoutTieBreak_whenTiedQuickScore_thenSaved() {
        // given
        var raceId = UUID.randomUUID();
        var race = createRaceWithScore(0, 0);
        race.setId(raceId);
        when(raceRepository.findById(raceId)).thenReturn(Optional.of(race));
        when(raceRepository.save(any(Race.class))).thenAnswer(inv -> inv.getArgument(0));
        // when
        service.quickScore(raceId, 40, 40);
        // then
        assertThat(race.getMatch().getHomeScore()).isEqualTo(40);
        assertThat(race.getMatch().getAwayScore()).isEqualTo(40);
    }

    @Test
    void givenExistingRace_whenDeleteRace_thenReturnsMatchdayId() {
        // given
        var raceId = UUID.randomUUID();
        var matchdayId = UUID.randomUUID();

        var matchday = createMatchday();
        matchday.setId(matchdayId);

        var homeTeam = createTeam("HOM", "Home");
        var awayTeam = createTeam("AWY", "Away");
        var match = new Match(matchday, homeTeam, awayTeam);

        var race = new Race();
        race.setId(raceId);
        race.setMatchday(matchday);
        race.setMatch(match);

        when(raceRepository.findById(raceId)).thenReturn(Optional.of(race));

        // when
        var result = service.deleteRace(raceId);

        // then
        assertThat(result).isEqualTo(matchdayId);
        verify(raceRepository).delete(race);
    }


    @Test
    void givenRaceWithResults_whenGetRaceDetailData_thenReturnsScoresAndFlags() {
        // given
        var homeTeam = createTeam("HOM", "Home");
        var awayTeam = createTeam("AWY", "Away");
        var season = new Season("Test Season 2026");
        season.setId(UUID.randomUUID());
        var matchday = new Matchday();
        matchday.setId(UUID.randomUUID());
        // matchday.getSeason() derives from phase; wire a phase.
        matchday.setPhase(PhaseTestFixtures.regularPhase(season, null, null));
        var match = new Match(matchday, homeTeam, awayTeam);
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(matchday);
        race.setMatch(match);

        var driver1 = new Driver("psn1", "Nick1");
        driver1.setId(UUID.randomUUID());
        driver1.setSeasonDrivers(List.of());
        var driver2 = new Driver("psn2", "Nick2");
        driver2.setId(UUID.randomUUID());
        driver2.setSeasonDrivers(List.of());

        var r1 = new RaceResult(race, driver1, 1, 1, false);
        r1.setPointsTotal(20);
        var r2 = new RaceResult(race, driver2, 2, 2, false);
        r2.setPointsTotal(17);
        race.getResults().addAll(List.of(r1, r2));

        when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
        when(scoringService.calculateRaceTotals(race, homeTeam.getId())).thenReturn(RacePenaltyTotals.calculate(20, 17, 0, 0));
        when(raceLineupRepository.findByRaceIdAndDriverId(race.getId(), driver1.getId()))
                .thenReturn(Optional.of(new RaceLineup(race, driver1, homeTeam)));
        when(raceLineupRepository.findByRaceIdAndDriverId(race.getId(), driver2.getId()))
                .thenReturn(Optional.of(new RaceLineup(race, driver2, awayTeam)));
        when(raceLineupRepository.findByRaceId(race.getId()))
                .thenReturn(List.of(new RaceLineup(race, driver1, homeTeam), new RaceLineup(race, driver2, awayTeam)));

        // when
        var data = service.getRaceDetailData(race.getId());

        // then
        assertThat(data.homeTotal()).isEqualTo(20);
        assertThat(data.awayTotal()).isEqualTo(17);
        assertThat(data.driverTeamMap()).containsEntry(driver1.getId(), "HOM");
        assertThat(data.driverTeamMap()).containsEntry(driver2.getId(), "AWY");
        assertThat(data.resultsMissing()).isFalse();
        assertThat(data.canGenerateLineup()).isFalse(); // no team cards
    }

    @Test
    void givenGuestResult_whenGetRaceDetailData_thenGuestDriverMapFlagsGuest() {
        // given
        var homeTeam = createTeam("HOM", "Home");
        var awayTeam = createTeam("AWY", "Away");
        var season = new Season("Test Season 2026");
        season.setId(UUID.randomUUID());
        var matchday = new Matchday();
        matchday.setId(UUID.randomUUID());
        matchday.setPhase(PhaseTestFixtures.regularPhase(season, null, null));
        var match = new Match(matchday, homeTeam, awayTeam);
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(matchday);
        race.setMatch(match);

        var guestDriver = new Driver("guestPsn", "GuestNick");
        guestDriver.setId(UUID.randomUUID());
        guestDriver.setSeasonDrivers(List.of());
        var regularDriver = new Driver("regPsn", "RegNick");
        regularDriver.setId(UUID.randomUUID());
        regularDriver.setSeasonDrivers(List.of());

        var r1 = new RaceResult(race, guestDriver, 1, 1, false);
        r1.setPointsTotal(20);
        var r2 = new RaceResult(race, regularDriver, 2, 2, false);
        r2.setPointsTotal(17);
        race.getResults().addAll(List.of(r1, r2));

        when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
        when(scoringService.calculateRaceTotals(race, homeTeam.getId())).thenReturn(RacePenaltyTotals.calculate(20, 17, 0, 0));
        when(raceLineupRepository.findByRaceIdAndDriverId(race.getId(), guestDriver.getId()))
                .thenReturn(Optional.of(new RaceLineup(race, guestDriver, homeTeam, true)));
        when(raceLineupRepository.findByRaceIdAndDriverId(race.getId(), regularDriver.getId()))
                .thenReturn(Optional.of(new RaceLineup(race, regularDriver, awayTeam, false)));
        when(raceLineupRepository.findByRaceId(race.getId()))
                .thenReturn(List.of(new RaceLineup(race, guestDriver, homeTeam, true),
                        new RaceLineup(race, regularDriver, awayTeam, false)));

        // when
        var data = service.getRaceDetailData(race.getId());

        // then
        assertThat(data.guestDriverMap()).containsEntry(guestDriver.getId(), true);
        assertThat(data.guestDriverMap()).containsEntry(regularDriver.getId(), false);
    }

    @Test
    void givenRaceWithoutResults_whenGetRaceDetailData_thenFlagsResultsMissing() {
        // given
        var homeTeam = createTeam("HOM", "Home");
        var awayTeam = createTeam("AWY", "Away");
        var season = new Season("Test Season 2026");
        season.setId(UUID.randomUUID());
        var matchday = new Matchday();
        matchday.setId(UUID.randomUUID());
        // matchday.getSeason() derives from phase; wire a phase.
        matchday.setPhase(PhaseTestFixtures.regularPhase(season, null, null));
        var match = new Match(matchday, homeTeam, awayTeam);
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(matchday);
        race.setMatch(match);

        when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
        when(raceLineupRepository.findByRaceId(race.getId())).thenReturn(List.of());

        // when
        var data = service.getRaceDetailData(race.getId());

        // then
        assertThat(data.resultsMissing()).isTrue();
        assertThat(data.canGenerateResults()).isFalse();
        assertThat(data.resultsExist()).isFalse();
    }


    @Test
    void givenRaceWithoutSettings_whenGetRaceDetailData_thenFlagsSettingsMissing() {
        // given
        var homeTeam = createTeam("HOM", "Home");
        var awayTeam = createTeam("AWY", "Away");
        var season = new Season("Test Season 2026");
        season.setId(UUID.randomUUID());
        var matchday = new Matchday();
        matchday.setId(UUID.randomUUID());
        // matchday.getSeason() derives from phase; wire a phase.
        matchday.setPhase(PhaseTestFixtures.regularPhase(season, null, null));
        var match = new Match(matchday, homeTeam, awayTeam);
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(matchday);
        race.setMatch(match);

        when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
        when(raceLineupRepository.findByRaceId(race.getId())).thenReturn(List.of());

        // when
        var data = service.getRaceDetailData(race.getId());

        // then
        assertThat(data.settingsMissing()).isTrue();
        assertThat(data.canGenerateSettings()).isFalse();
        assertThat(data.settingsExist()).isFalse();
    }

    @Test
    void givenSettingsTrackTeamsButNoCar_whenGetRaceDetailData_thenCanGenerateLobbySettings() {
        // given
        var homeTeam = createTeam("HOM", "Home");
        var awayTeam = createTeam("AWY", "Away");
        var season = new Season("Test Season 2026");
        season.setId(UUID.randomUUID());
        var matchday = new Matchday();
        matchday.setId(UUID.randomUUID());
        matchday.setPhase(PhaseTestFixtures.regularPhase(season, null, null));
        var match = new Match(matchday, homeTeam, awayTeam);
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(matchday);
        race.setMatch(match);
        race.setTrack(new Track("Test Track"));
        completeSettings(race);

        when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
        when(raceLineupRepository.findByRaceId(race.getId())).thenReturn(List.of());

        // when
        var data = service.getRaceDetailData(race.getId());

        // then
        assertThat(data.canGenerateLobbySettings()).isTrue();
        assertThat(data.lobbySettingsMissing()).isFalse();
        assertThat(data.lobbySettingsExist()).isFalse();
        assertThat(data.canGenerateSettings()).isFalse();
    }

    @Test
    void givenCompleteSettingsButNoAwayTeam_whenGetRaceDetailData_thenCannotGenerateLobbySettings() {
        // given
        var homeTeam = createTeam("HOM", "Home");
        var season = new Season("Test Season 2026");
        season.setId(UUID.randomUUID());
        var matchday = new Matchday();
        matchday.setId(UUID.randomUUID());
        matchday.setPhase(PhaseTestFixtures.regularPhase(season, null, null));
        var match = new Match(matchday, homeTeam, null);
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(matchday);
        race.setMatch(match);
        race.setTrack(new Track("Test Track"));
        completeSettings(race);

        when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
        when(raceLineupRepository.findByRaceId(race.getId())).thenReturn(List.of());

        // when
        var data = service.getRaceDetailData(race.getId());

        // then
        assertThat(data.canGenerateLobbySettings()).isFalse();
        assertThat(data.lobbySettingsMissing()).isFalse();
    }

    @Test
    void givenPlayoffLegWithoutMatch_whenGetRaceDetailData_thenItsGraphicsAreAvailable() {
        // given
        var homeTeam = createTeam("HOM", "Home");
        var awayTeam = createTeam("AWY", "Away");
        var season = new Season("Test Season 2026");
        season.setId(UUID.randomUUID());
        var matchup = new PlayoffMatchup();
        matchup.setTeam1(homeTeam);
        matchup.setTeam2(awayTeam);
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(new Matchday(PhaseTestFixtures.playoffPhase(season, "Test Playoffs", null, null), "Final - Race 1", 0));
        race.setPlayoffMatchup(matchup);
        race.setTrack(new Track("Test Track"));
        race.setCar(new Car("Test", "Car"));
        completeSettings(race);
        var driver = new Driver("Test_Playoff_Driver", "Test");
        driver.setId(UUID.randomUUID());
        race.getResults().add(new RaceResult(race, driver, 1, 1, false));
        var lineup = new RaceLineup(race, driver, homeTeam);
        when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
        when(scoringService.calculateRaceTotals(race, homeTeam.getId())).thenReturn(RacePenaltyTotals.calculate(20, 0, 0, 0));
        when(raceLineupRepository.findByRaceId(race.getId())).thenReturn(List.of(lineup));
        when(raceLineupRepository.findByRaceIdAndDriverId(race.getId(), driver.getId())).thenReturn(Optional.of(lineup));
        lenient().when(seasonTeamRepository.findBySeasonIdAndTeamId(season.getId(), homeTeam.getId()))
                .thenReturn(Optional.of(new SeasonTeam(season, homeTeam)));
        lenient().when(seasonTeamRepository.findBySeasonIdAndTeamId(season.getId(), awayTeam.getId()))
                .thenReturn(Optional.of(new SeasonTeam(season, awayTeam)));
        lenient().when(teamCardService.cardExists(any())).thenReturn(true);

        // when
        var data = service.getRaceDetailData(race.getId());

        // then
        assertThat(data.canGenerateLineup()).as("lineup graphic").isTrue();
        assertThat(data.canGenerateResults()).as("results graphic").isTrue();
        assertThat(data.canGenerateProvisional()).as("provisional graphic").isTrue();
        assertThat(data.canGenerateSettings()).as("settings graphic").isTrue();
        assertThat(data.canGenerateOverlay()).as("overlay graphic").isTrue();
        assertThat(data.cardsMissing()).as("both cards exist").isFalse();

        // when
        for (String file : List.of("lineup", "settings", "lobby-settings", "overlay")) {
            race.getAttachments().add(new RaceAttachment(race, AttachmentType.FILE, file, "/uploads/races/x/" + file + ".png"));
        }
        var again = service.getRaceDetailData(race.getId());

        // then
        assertThat(List.of(again.canGenerateLineup(), again.canGenerateSettings(), again.canGenerateLobbySettings(), again.canGenerateOverlay()))
                .as("existing graphics can be generated again").containsOnly(true);
    }

    private void completeSettings(Race race) {
        var settings = new RaceSettings(race);
        settings.setNumberOfLaps(20);
        settings.setTyreWearMultiplier(3);
        settings.setFuelConsumptionMultiplier(3);
        settings.setRefuelingSpeed(10);
        settings.setInitialFuel("90");
        settings.setNumberOfRequiredPitStops(0);
        settings.setTimeProgressionMultiplier(5);
        settings.setWeather("Preset S02");
        settings.setTimeOfDay("Afternoon");
        settings.setAvailableTyres("RS, RM, RH, I, W");
        settings.setMandatoryTyres("RS, RM, RH");
        race.setSettings(settings);
    }


    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.NullSource
    @org.junit.jupiter.params.provider.ValueSource(ints = {0, 6, 60})
    void givenNumericSettings_whenSaveRace_thenModeAndDraftCompletenessPersist(Integer multiplier) {
        // given
        var matchdayId = UUID.randomUUID();
        var homeTeamId = UUID.randomUUID();
        var awayTeamId = UUID.randomUUID();

        var matchday = createMatchday();
        var homeTeam = createTeam("HOM", "Home");
        var awayTeam = createTeam("AWY", "Away");

        when(matchdayRepository.findById(matchdayId)).thenReturn(Optional.of(matchday));
        when(teamRepository.findById(homeTeamId)).thenReturn(Optional.of(homeTeam));
        when(teamRepository.findById(awayTeamId)).thenReturn(Optional.of(awayTeam));
        when(matchRepository.save(any(Match.class))).thenAnswer(inv -> inv.getArgument(0));
        when(raceRepository.save(any(Race.class))).thenAnswer(inv -> {
            Race saved = inv.getArgument(0);
            assertThat(saved.getSettings()).isNotNull();
            assertThat(saved.getSettings().getNumberOfLaps()).isEqualTo(20);
            assertThat(saved.getSettings().getWeather()).isEqualTo("Preset S02");
            assertThat(saved.getSettings().getTimeProgressionMode()).isEqualTo(TimeProgressionMode.MULTIPLIER);
            assertThat(saved.getSettings().getTimeProgressionMultiplier()).isEqualTo(multiplier);
            assertThat(saved.getSettings().isComplete()).isEqualTo(multiplier != null);
            return saved;
        });

        // when
        var result = service.saveRace(null, matchdayId, homeTeamId, awayTeamId,
                null, null, null, 20, 3, 4, 10, "90", 0, TimeProgressionMode.MULTIPLIER, multiplier, "Preset S02", "Afternoon", "RS, RM", "RS");

        // then
        assertThat(result.success()).isTrue();
    }


    @Test
    void givenExistingRace_whenSaveRace_thenUpdatesRaceWithoutCreatingMatch() {
        // given
        var homeTeam = createTeam("HOM", "Home");
        var awayTeam = createTeam("AWY", "Away");
        var matchday = createMatchday();
        var existingMatch = new Match(matchday, homeTeam, awayTeam);
        var existingRace = new Race();
        existingRace.setId(UUID.randomUUID());
        existingRace.setMatchday(matchday);
        existingRace.setMatch(existingMatch);

        when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));
        when(teamRepository.findById(homeTeam.getId())).thenReturn(Optional.of(homeTeam));
        when(teamRepository.findById(awayTeam.getId())).thenReturn(Optional.of(awayTeam));
        when(raceRepository.findById(existingRace.getId())).thenReturn(Optional.of(existingRace));
        when(raceRepository.save(any(Race.class))).thenAnswer(inv -> inv.getArgument(0));

        // when
        var result = service.saveRace(existingRace.getId(), matchday.getId(), homeTeam.getId(), awayTeam.getId(),
                null, null, null, null, null, null, null, null, null, null, null, null, null, null);

        // then
        assertThat(result.success()).isTrue();
        verify(raceRepository).save(existingRace);
        verify(matchRepository, never()).save(any());
    }


    @Test
    void givenTrackNotInSeasonPool_whenSaveRace_thenReturnsError() {
        // given
        var matchdayId = UUID.randomUUID();
        var homeTeamId = UUID.randomUUID();
        var awayTeamId = UUID.randomUUID();
        var trackId = UUID.randomUUID();

        var matchday = createMatchday();
        var homeTeam = createTeam("HOM", "Home");
        var awayTeam = createTeam("AWY", "Away");
        var track = new Track();
        track.setId(trackId);

        when(matchdayRepository.findById(matchdayId)).thenReturn(Optional.of(matchday));
        when(teamRepository.findById(homeTeamId)).thenReturn(Optional.of(homeTeam));
        when(teamRepository.findById(awayTeamId)).thenReturn(Optional.of(awayTeam));
        when(trackRepository.findById(trackId)).thenReturn(Optional.of(track));

        // when
        var result = service.saveRace(null, matchdayId, homeTeamId, awayTeamId,
                trackId, null, null, null, null, null, null, null, null, null, null, null, null, null);

        // then
        assertThat(result.success()).isFalse();
        assertThat(result.message()).contains("Track is not in this season's pool");
    }


    private Race createRaceWithScore(int homeScore, int awayScore) {
        var homeTeam = createTeam("HOM", "Home");
        var awayTeam = createTeam("AWY", "Away");
        var matchday = createMatchday();
        var match = new Match(matchday, homeTeam, awayTeam);
        match.setHomeScore(homeScore);
        match.setAwayScore(awayScore);
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(matchday);
        race.setMatch(match);
        return race;
    }

    private Race createRaceWithScoring() {
        // scoring lives on the SeasonPhase, not the Season.
        var scoring = new RaceScoring("Test", "10,8,6,4,2,1", "3,2,1", 1);
        var season = new Season();
        season.setId(UUID.randomUUID());
        var phase = PhaseTestFixtures.regularPhase(season, scoring, null);
        phase.setRaceScoring(scoring);

        var matchday = new Matchday();
        matchday.setId(UUID.randomUUID());
        matchday.setPhase(phase);

        var homeTeam = createTeam("HOM", "Home");
        var awayTeam = createTeam("AWY", "Away");
        var match = new Match(matchday, homeTeam, awayTeam);
        match.setHomeScore(0);
        match.setAwayScore(0);

        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(matchday);
        race.setMatch(match);
        return race;
    }

    private Matchday createMatchday() {
        var season = new Season();
        season.setId(UUID.randomUUID());
        lenient().when(seasonRepository.findByIdForUpdate(season.getId())).thenReturn(Optional.of(season));
        season.setCars(new ArrayList<>());
        season.setTracks(new ArrayList<>());
        var scoring = new RaceScoring("Default", "10,8,6", "3,2,1", 1);

        // matchday.getSeason() now derives from phase; wire a phase carrying scoring.
        var phase = PhaseTestFixtures.regularPhase(season, scoring, null);
        phase.setRaceScoring(scoring);
        var matchday = new Matchday();
        matchday.setId(UUID.randomUUID());
        matchday.setPhase(phase);
        return matchday;
    }

    private Team createTeam(String shortName, String name) {
        var team = new Team(name, shortName);
        team.setId(UUID.randomUUID());
        lenient().when(teamRepository.findById(team.getId())).thenReturn(Optional.of(team));
        return team;
    }
}
