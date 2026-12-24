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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RaceFormDataServiceTest {
    @Mock private PickReservationService reservations;

    @Mock private RaceRepository raceRepository;
    @Mock private MatchdayRepository matchdayRepository;
    @Mock private TeamRepository teamRepository;
    @Mock private CarRepository carRepository;
    @Mock private TrackRepository trackRepository;
    @Mock private SeasonDriverRepository seasonDriverRepository;
    @Mock private RaceLineupRepository raceLineupRepository;

    @Mock private RaceCarSelectionService carSelections;
    @Mock private SeasonRepository seasonRepository;

    @Mock
    private MatchGroupService matchGroups;

    @InjectMocks
    private RaceFormDataService service;


    @BeforeEach
    void setUpSelectionDefaults() {
        lenient().when(carSelections.availability(any(), any(), any())).thenReturn(
                new RaceCarSelectionService.Availability(CarPoolMode.FIXED_CARS, CarPoolState.DRAFT, List.of(), java.util.Set.of(), java.util.Set.of()));
    }

    @Test
    void givenMatchdayId_whenGetNewRaceFormData_thenReturnsPopulatedFormDataWithSeasonPools() {
        // given
        var season = new Season();
        season.setId(UUID.randomUUID());
        season.setCars(new ArrayList<>());
        season.setTracks(new ArrayList<>());
        var car = new Car();
        car.setId(UUID.randomUUID());
        season.getCars().add(car);
        var track = new Track();
        track.setId(UUID.randomUUID());
        season.getTracks().add(track);

        var matchday = new Matchday();
        matchday.setId(UUID.randomUUID());
        // matchday's season is derived from phase.season; wire a phase.
        matchday.setPhase(PhaseTestFixtures.regularPhase(season, null, null));

        when(matchdayRepository.findBySeasonIdOrderBySortIndexAsc(season.getId())).thenReturn(List.of(matchday));
        when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));

        // when
        var result = service.getNewRaceFormData(matchday.getId());

        // then
        assertThat(result).isNotNull();
        assertThat(result.data().matchdayId()).isEqualTo(matchday.getId());
        assertThat(result.data().id()).isNull();
        assertThat(result.seasonCars()).containsExactly(car);
        assertThat(result.seasonTracks()).containsExactly(track);
        assertThat(result.matchdays()).hasSize(1);
        assertThat(result.usedCarIds()).isEmpty();
        assertThat(result.usedTrackIds()).isEmpty();
    }

    @Test
    void givenNullMatchdayId_whenGetNewRaceFormData_thenReturnsEmptyPools() {
        // given
        when(matchdayRepository.findAll()).thenReturn(List.of());

        // when
        var result = service.getNewRaceFormData(null);

        // then
        assertThat(result.data().matchdayId()).isNull();
        assertThat(result.seasonCars()).isEmpty();
        assertThat(result.seasonTracks()).isEmpty();
        assertThat(result.usedCarIds()).isEmpty();
        assertThat(result.usedTrackIds()).isEmpty();
    }


    @Test
    void givenExistingRace_whenGetRaceFormData_thenReturnsPrePopulatedFormData() {
        // given
        var homeTeam = createTeam("HOM", "Home");
        var awayTeam = createTeam("AWY", "Away");
        var season = new Season();
        season.setId(UUID.randomUUID());
        season.setCars(new ArrayList<>());
        season.setTracks(new ArrayList<>());
        var matchday = new Matchday();
        matchday.setId(UUID.randomUUID());
        // matchday's season is derived from phase.season; wire a phase.
        matchday.setPhase(PhaseTestFixtures.regularPhase(season, null, null));
        var match = new Match(matchday, homeTeam, awayTeam);
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(matchday);
        race.setMatch(match);
        var settings = new RaceSettings(race);
        settings.setTimeProgressionMode(TimeProgressionMode.EQUAL_CONDITIONS);
        settings.setTimeProgressionMultiplier(null);
        race.setSettings(settings);

        when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
        when(matchdayRepository.findBySeasonIdOrderBySortIndexAsc(season.getId())).thenReturn(List.of(matchday));
        when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));
        when(matchGroups.teamChoices(matchday)).thenReturn(List.of(new MatchGroupService.TeamChoice(homeTeam.getId(), "HOM", null, null)));
        when(teamRepository.findById(awayTeam.getId())).thenReturn(Optional.of(awayTeam));

        // when
        var result = service.getRaceFormData(race.getId());

        // then
        assertThat(result.data().timeProgressionMode()).isEqualTo(TimeProgressionMode.EQUAL_CONDITIONS);
        assertThat(result.data().timeProgressionMultiplier()).isNull();
        assertThat(result.data().id()).isEqualTo(race.getId());
        assertThat(result.data().homeTeamId()).isEqualTo(homeTeam.getId());
        assertThat(result.data().awayTeamId()).isEqualTo(awayTeam.getId());
        assertThat(result.matchdays()).hasSize(1);
        assertThat(result.teams()).as("the roster and the race's own team without a place")
                .extracting(MatchGroupService.TeamChoice::id).containsExactly(homeTeam.getId(), awayTeam.getId());
    }


    @Test
    void givenRaceWithLineupAndNoResults_whenGetResultsFormData_thenReturnsResultsFormDataWithDriversFromLineup() {
        // given
        var homeTeam = createTeam("HOM", "Home");
        var awayTeam = createTeam("AWY", "Away");
        var scoring = new RaceScoring("Test", "10,8,6", "3,2,1", 1);
        var season = new Season();
        season.setId(UUID.randomUUID());
        var matchday = new Matchday();
        matchday.setId(UUID.randomUUID());
        // matchday's season is derived from phase; phase carries scoring.
        var phaseLineup = PhaseTestFixtures.regularPhase(season, scoring, null);
        phaseLineup.setRaceScoring(scoring);
        matchday.setPhase(phaseLineup);
        var match = new Match(matchday, homeTeam, awayTeam);
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(matchday);
        race.setMatch(match);

        var driver = new Driver("psn1", "Nick1");
        driver.setId(UUID.randomUUID());
        driver.setSeasonDrivers(List.of());
        var lineup = new RaceLineup(race, driver, homeTeam);

        when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
        when(raceLineupRepository.findByRaceId(race.getId())).thenReturn(List.of(lineup));

        // when
        var result = service.getResultsFormData(race.getId());

        // then
        assertThat(result).isNotNull();
        assertThat(result.race()).isEqualTo(race);
        assertThat(result.raceScoring()).isEqualTo(scoring);
        assertThat(result.data().results()).isNotEmpty();
        assertThat(result.data().results().get(0).driverId()).isEqualTo(driver.getId());
    }

    @Test
    void givenLineupWithGuestEntry_whenGetResultsFormData_thenGuestAppearsInResultsForm() {
        // given
        var homeTeam = createTeam("HOM", "Home");
        var awayTeam = createTeam("AWY", "Away");
        var scoring = new RaceScoring("Test", "10,8,6", "3,2,1", 1);
        var season = new Season();
        season.setId(UUID.randomUUID());
        var matchday = new Matchday();
        matchday.setId(UUID.randomUUID());
        var phase = PhaseTestFixtures.regularPhase(season, scoring, null);
        phase.setRaceScoring(scoring);
        matchday.setPhase(phase);
        var match = new Match(matchday, homeTeam, awayTeam);
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(matchday);
        race.setMatch(match);

        var guestDriver = new Driver("guestPsn", "GuestNick");
        guestDriver.setId(UUID.randomUUID());
        guestDriver.setSeasonDrivers(List.of());
        var guestLineup = new RaceLineup(race, guestDriver, homeTeam, true);

        when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
        when(raceLineupRepository.findByRaceId(race.getId())).thenReturn(List.of(guestLineup));

        // when
        var result = service.getResultsFormData(race.getId());

        // then
        assertThat(result.data().results())
                .extracting(RaceService.RaceResultData::driverId)
                .contains(guestDriver.getId());
        assertThat(result.data().results())
                .filteredOn(r -> r.driverId().equals(guestDriver.getId()))
                .extracting(RaceService.RaceResultData::teamShortName)
                .containsExactly(homeTeam.getShortName());
    }

    @Test
    void givenRaceWithExistingResults_whenGetResultsFormData_thenReturnsExistingResults() {
        // given
        var homeTeam = createTeam("HOM", "Home");
        var awayTeam = createTeam("AWY", "Away");
        var scoring = new RaceScoring("Test", "10,8,6", "3,2,1", 1);
        var season = new Season();
        season.setId(UUID.randomUUID());
        var matchday = new Matchday();
        matchday.setId(UUID.randomUUID());
        // matchday's season is derived from phase.season; wire a phase.
        // getResultsFormData reads scoring via matchday.getPhase().getRaceScoring().
        var phase = PhaseTestFixtures.regularPhase(season, scoring, null);
        phase.setRaceScoring(scoring);
        matchday.setPhase(phase);
        var match = new Match(matchday, homeTeam, awayTeam);
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(matchday);
        race.setMatch(match);

        var driver = new Driver("psn1", "Nick1");
        driver.setId(UUID.randomUUID());
        driver.setSeasonDrivers(List.of());
        var raceResult = new RaceResult(race, driver, 1, 1, false);
        race.getResults().add(raceResult);

        when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
        when(raceLineupRepository.findByRaceIdAndDriverId(race.getId(), driver.getId()))
                .thenReturn(Optional.empty());

        // when
        var result = service.getResultsFormData(race.getId());

        // then
        assertThat(result.data().results()).hasSize(1);
        verify(raceLineupRepository, never()).findByRaceId(any());
    }


    @Test
    void givenByeRaceWithNullHomeTeam_whenGetRaceFormData_thenReturnsFormDataWithEmptyUsedSets() {
        // given
        var season = new Season();
        season.setId(UUID.randomUUID());
        season.setCars(new ArrayList<>());
        season.setTracks(new ArrayList<>());
        var matchday = new Matchday();
        matchday.setId(UUID.randomUUID());
        // matchday's season is derived from phase.season; wire a phase.
        matchday.setPhase(PhaseTestFixtures.regularPhase(season, null, null));
        var match = new Match();
        match.setMatchday(matchday);
        match.setBye(true);
        // homeTeam and awayTeam are null
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(matchday);
        race.setMatch(match);

        when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
        when(matchdayRepository.findBySeasonIdOrderBySortIndexAsc(season.getId())).thenReturn(List.of(matchday));
        when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));

        // when
        var result = service.getRaceFormData(race.getId());

        // then
        assertThat(result).isNotNull();
        assertThat(result.usedCarIds()).isEmpty();
        assertThat(result.usedTrackIds()).isEmpty();
        assertThat(result.data().homeTeamId()).isNull();
        assertThat(result.data().awayTeamId()).isNull();
    }

    @Test
    void givenByeRace_whenGetResultsFormData_thenReturnsResultsWithoutNPE() {
        // given — bye match: homeTeam set, awayTeam null
        var homeTeam = createTeam("HOM", "Home");
        var scoring = new RaceScoring("Test", "10,8,6", "3,2,1", 1);
        var season = new Season();
        season.setId(UUID.randomUUID());
        var matchday = new Matchday();
        matchday.setId(UUID.randomUUID());
        // matchday's season is derived from phase.season; wire a phase.
        matchday.setPhase(PhaseTestFixtures.regularPhase(season, null, null));
        var match = new Match();
        match.setMatchday(matchday);
        match.setHomeTeam(homeTeam);
        match.setBye(true);
        // awayTeam is null
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(matchday);
        race.setMatch(match);

        when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
        when(raceLineupRepository.findByRaceId(race.getId())).thenReturn(List.of());
        when(seasonDriverRepository.findBySeasonIdAndTeamId(season.getId(), homeTeam.getId())).thenReturn(List.of());

        // when
        var result = service.getResultsFormData(race.getId());

        // then
        assertThat(result).isNotNull();
        assertThat(result.data().results()).isEmpty();
    }


    private Team createTeam(String shortName, String name) {
        var team = new Team(name, shortName);
        team.setId(UUID.randomUUID());
        return team;
    }
}
