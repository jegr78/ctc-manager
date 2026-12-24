package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MatchServiceTest {
    @Mock private PickWindowService pickWindows;
    @org.mockito.Mock private ScoreWriteLockService scoreLocks;
    @Mock private IncidentLifecycleGuard incidentGuard;
    @Mock private RacePenaltyLifecycleGuard penaltyGuard;
    @org.mockito.Mock private org.ctc.domain.service.RaceDisqualificationLifecycleGuard disqualificationGuard;
    @Mock private PickLifecycleGuard pickGuard;

	@Mock
	private MatchRepository matchRepository;
	@Mock
	private MatchdayRepository matchdayRepository;
	@Mock
	private TeamRepository teamRepository;
	@Mock
	private RaceRepository raceRepository;

	@Mock private SeasonRepository seasonRepository;
	@Mock private org.ctc.domain.repository.RaceLineupRepository raceLineupRepository;
	@Mock private ScoringService scoringService;
    @Mock private EntityManager entityManager;
	@Mock private org.ctc.discord.service.DiscordCategoryResolver categoryResolver;
	@org.mockito.Spy private java.time.Clock clock = java.time.Clock.systemUTC();

	@Mock
	private MatchGroupService matchGroups;
	@Mock
	private org.ctc.domain.repository.PickPublicationAttemptRepository publications;

	@InjectMocks
	private MatchService service;

    @org.junit.jupiter.api.BeforeEach
    void allowSeasonLockForExistingMocks() {
        lenient().when(seasonRepository.findByIdForUpdate(any())).thenReturn(Optional.of(new Season("Test locked season")));
    }


	@Test
	void givenMatchesWithoutAnOpenChannel_whenLoadingTheMatchPage_thenDiscordIsNotAsked() {
		// given
		var unlinked = new Match();
		unlinked.setId(UUID.randomUUID());
		var archived = new Match();
		archived.setId(UUID.randomUUID());
		archived.setDiscordChannelId("1");
		archived.setDiscordChannelArchivedAt(java.time.LocalDateTime.of(2026, 1, 1, 12, 0));
		when(matchRepository.findById(unlinked.getId())).thenReturn(Optional.of(unlinked));
		when(matchRepository.findById(archived.getId())).thenReturn(Optional.of(archived));

		// when
		var details = List.of(service.getDetailData(unlinked.getId()), service.getDetailData(archived.getId()));

		// then
		assertThat(details).as("no archive dialog on the page").allMatch(data -> data.archiveCategories().isEmpty() && data.defaultSelectionId() == null);
		verifyNoInteractions(categoryResolver);
	}

	@Test
	void givenAnOpenChannel_whenLoadingTheMatchPage_thenTheArchiveCategoriesAreLoaded() throws Exception {
		// given
		var match = new Match();
		match.setId(UUID.randomUUID());
		match.setDiscordChannelId("1");
		var category = new org.ctc.discord.dto.ArchiveCategory("c1", "Match Days Archive", 1, 0);
		when(matchRepository.findById(match.getId())).thenReturn(Optional.of(match));
		when(categoryResolver.resolveArchiveCategoriesFor(anyInt())).thenReturn(List.of(category));
		when(categoryResolver.defaultSelection(List.of(category))).thenReturn(Optional.of(category));

		// when
		var data = service.getDetailData(match.getId());

		// then
		assertThat(data.archiveCategories()).as("categories of the archive dialog").containsExactly(category);
		assertThat(data.defaultSelectionId()).isEqualTo("c1");
	}

    @Test void givenPlayoffLinkedAnchor_whenSettingRegularWalkover_thenRejectBeforeChangingHistory() {
        var home = new Team("Test home", "TestH"); home.setId(UUID.randomUUID());
        var away = new Team("Test away", "TestA"); away.setId(UUID.randomUUID());
        var day = PhaseTestFixtures.matchdayInRegularPhase(new Season("Test season"), "Test round", 1);
        var match = new Match(day, home, away); match.setId(UUID.randomUUID());
        var race = new Race(); race.setMatch(match); race.setPlayoffMatchup(new PlayoffMatchup());
        when(matchRepository.findById(match.getId())).thenReturn(Optional.of(match));
        when(raceRepository.findByMatchId(match.getId())).thenReturn(List.of(race));
        lenient().when(teamRepository.findById(home.getId())).thenReturn(Optional.of(home));
        assertThatThrownBy(() -> service.updateWalkover(match.getId(), home.getId()))
                .isInstanceOf(org.ctc.domain.exception.BusinessRuleException.class).hasMessageContaining("playoff");
        assertThat(match.getWalkoverTeam()).isNull(); verify(matchRepository, never()).save(any());
    }

	@Test
	void givenValidTeamsAndMatchday_whenCreateMatch_thenMatchAndFirstRaceCreated() {
		// given
		var matchdayId = UUID.randomUUID();
		var homeTeamId = UUID.randomUUID();
		var awayTeamId = UUID.randomUUID();

		var season = new Season("Test Season");
		var matchday = org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(season, "MD1", 1);
		matchday.setId(matchdayId);
		// legs lives on the phase; explicit single-leg setup for this test.
		matchday.getPhase().setLegs(1);

		var homeTeam = new Team();
		homeTeam.setId(homeTeamId);
		homeTeam.setShortName("HOM");

		var awayTeam = new Team();
		awayTeam.setId(awayTeamId);
		awayTeam.setShortName("AWY");

		when(matchdayRepository.findById(matchdayId)).thenReturn(Optional.of(matchday));
		when(teamRepository.findById(homeTeamId)).thenReturn(Optional.of(homeTeam));
		when(teamRepository.findById(awayTeamId)).thenReturn(Optional.of(awayTeam));
		when(matchRepository.existsByMatchdayIdAndHomeTeamIdAndAwayTeamId(matchdayId, homeTeamId, awayTeamId))
				.thenReturn(false);
		when(matchRepository.save(any(Match.class))).thenAnswer(inv -> {
			Match m = inv.getArgument(0);
			m.setId(UUID.randomUUID());
			return m;
		});
		when(raceRepository.save(any(Race.class))).thenAnswer(inv -> inv.getArgument(0));

		// when
		var result = service.createMatch(matchdayId, homeTeamId, awayTeamId, false);

		// then
		assertThat(result.getHomeTeam()).isEqualTo(homeTeam);
		assertThat(result.getAwayTeam()).isEqualTo(awayTeam);
		assertThat(result.getMatchday()).isEqualTo(matchday);
		assertThat(result.isBye()).isFalse();
		verify(matchRepository).save(any(Match.class));
		verify(raceRepository).save(any(Race.class));
	}

	@Test
	void givenByeFlag_whenCreateMatch_thenAwayTeamIsNull() {
		// given
		var matchdayId = UUID.randomUUID();
		var homeTeamId = UUID.randomUUID();

		var season = new Season("Test Season");
		var matchday = org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(season, "MD1", 1);
		matchday.setId(matchdayId);

		var homeTeam = new Team();
		homeTeam.setId(homeTeamId);
		homeTeam.setShortName("HOM");

		when(matchdayRepository.findById(matchdayId)).thenReturn(Optional.of(matchday));
		when(teamRepository.findById(homeTeamId)).thenReturn(Optional.of(homeTeam));
		when(matchRepository.save(any(Match.class))).thenAnswer(inv -> {
			Match m = inv.getArgument(0);
			m.setId(UUID.randomUUID());
			return m;
		});
		when(raceRepository.save(any(Race.class))).thenAnswer(inv -> inv.getArgument(0));

		// when
		var result = service.createMatch(matchdayId, homeTeamId, null, true);

		// then
		assertThat(result.getHomeTeam()).isEqualTo(homeTeam);
		assertThat(result.getAwayTeam()).isNull();
		assertThat(result.isBye()).isTrue();
		verify(matchRepository).save(any(Match.class));
		verify(raceRepository).save(any(Race.class));
	}

	@org.junit.jupiter.params.ParameterizedTest
	@org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
	void givenSeasonWithTwoLegs_whenCreateMatch_thenTwoRacesCreatedWithSwappedSecondLeg(boolean collectionEnabled) {
		// given
		var matchdayId = UUID.randomUUID();
		var homeTeamId = UUID.randomUUID();
		var awayTeamId = UUID.randomUUID();

		var season = new Season("Test Season");
		var matchday = org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(season, "MD1", 1);
		matchday.setId(matchdayId);
		// legs lives on the phase. Configure two legs for this scenario.
		matchday.getPhase().setLegs(2);

		var homeTeam = new Team();
		homeTeam.setId(homeTeamId);
		homeTeam.setShortName("HOM");

		var awayTeam = new Team();
		awayTeam.setId(awayTeamId);
		awayTeam.setShortName("AWY");

		when(matchdayRepository.findById(matchdayId)).thenReturn(Optional.of(matchday));
		when(teamRepository.findById(homeTeamId)).thenReturn(Optional.of(homeTeam));
		when(teamRepository.findById(awayTeamId)).thenReturn(Optional.of(awayTeam));
		when(matchRepository.existsByMatchdayIdAndHomeTeamIdAndAwayTeamId(matchdayId, homeTeamId, awayTeamId))
				.thenReturn(false);
		when(matchRepository.save(any(Match.class))).thenAnswer(inv -> {
			Match m = inv.getArgument(0);
			m.setId(UUID.randomUUID());
			return m;
		});
		when(raceRepository.save(any(Race.class))).thenAnswer(inv -> inv.getArgument(0));

		// when
		var result = service.createMatch(matchdayId, homeTeamId, awayTeamId, false);

		// then
		var raceCaptor = ArgumentCaptor.forClass(Race.class);
		verify(raceRepository, times(2)).save(raceCaptor.capture());
		List<Race> saved = raceCaptor.getAllValues();

		// Match itself keeps the originally supplied home/away — never swapped regardless of legs
		assertThat(result.getHomeTeam()).isEqualTo(homeTeam);
		assertThat(result.getAwayTeam()).isEqualTo(awayTeam);

		assertThat(saved).allSatisfy(race -> {
            assertThat(race.getDateTime()).isNull();
        });

        // Leg 1: no override, resolves to match home/away
		assertThat(saved.get(0).getHomeTeam()).isEqualTo(homeTeam);
		assertThat(saved.get(0).getAwayTeam()).isEqualTo(awayTeam);

		// Leg 2: swapped via overrides
		assertThat(saved.get(1).getHomeTeam()).isEqualTo(awayTeam);
		assertThat(saved.get(1).getAwayTeam()).isEqualTo(homeTeam);
	}

	@Test
	void givenSeasonWithTwoLegsAndBye_whenCreateMatch_thenTwoRacesWithoutSwap() {
		// given
		var matchdayId = UUID.randomUUID();
		var homeTeamId = UUID.randomUUID();

		var season = new Season("Test Season");
		var matchday = org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(season, "MD1", 1);
		matchday.setId(matchdayId);
		// legs lives on the phase. Configure two legs for this scenario.
		matchday.getPhase().setLegs(2);

		var homeTeam = new Team();
		homeTeam.setId(homeTeamId);
		homeTeam.setShortName("HOM");

		when(matchdayRepository.findById(matchdayId)).thenReturn(Optional.of(matchday));
		when(teamRepository.findById(homeTeamId)).thenReturn(Optional.of(homeTeam));
		when(matchRepository.save(any(Match.class))).thenAnswer(inv -> {
			Match m = inv.getArgument(0);
			m.setId(UUID.randomUUID());
			return m;
		});
		when(raceRepository.save(any(Race.class))).thenAnswer(inv -> inv.getArgument(0));

		// when
		service.createMatch(matchdayId, homeTeamId, null, true);

		// then — bye: both legs have home team, no swap
		var raceCaptor = ArgumentCaptor.forClass(Race.class);
		verify(raceRepository, times(2)).save(raceCaptor.capture());
		List<Race> saved = raceCaptor.getAllValues();

		assertThat(saved.get(0).getHomeTeam()).isEqualTo(homeTeam);
		assertThat(saved.get(0).getAwayTeam()).isNull();
		assertThat(saved.get(1).getHomeTeam()).isEqualTo(homeTeam);
		assertThat(saved.get(1).getAwayTeam()).isNull();
	}

	@Test
	void givenDuplicateMatch_whenCreateMatch_thenThrowsException() {
		// given
		var matchdayId = UUID.randomUUID();
		var homeTeamId = UUID.randomUUID();
		var awayTeamId = UUID.randomUUID();

		var season = new Season("Test Season");
		var matchday = org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(season, "MD1", 1);
		matchday.setId(matchdayId);

		var homeTeam = new Team();
		homeTeam.setId(homeTeamId);
		homeTeam.setShortName("HOM");

		var awayTeam = new Team();
		awayTeam.setId(awayTeamId);
		awayTeam.setShortName("AWY");

		when(matchdayRepository.findById(matchdayId)).thenReturn(Optional.of(matchday));
		when(teamRepository.findById(homeTeamId)).thenReturn(Optional.of(homeTeam));
		when(teamRepository.findById(awayTeamId)).thenReturn(Optional.of(awayTeam));
		when(matchRepository.existsByMatchdayIdAndHomeTeamIdAndAwayTeamId(matchdayId, homeTeamId, awayTeamId))
				.thenReturn(true);

		// when / then
		assertThatThrownBy(() -> service.createMatch(matchdayId, homeTeamId, awayTeamId, false))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("Match already exists");
	}


	@Test
	void givenReversedPairingOnTheMatchday_whenCreateMatch_thenThrowsNamingTheExistingMatch() {
		// given
		var matchdayId = UUID.randomUUID();
		var homeTeamId = UUID.randomUUID();
		var awayTeamId = UUID.randomUUID();
		var matchday = org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(new Season("Test Season"), "MD1", 1);
		matchday.setId(matchdayId);
		var homeTeam = new Team();
		homeTeam.setId(homeTeamId);
		homeTeam.setShortName("HOM");
		var awayTeam = new Team();
		awayTeam.setId(awayTeamId);
		awayTeam.setShortName("AWY");
		when(matchdayRepository.findById(matchdayId)).thenReturn(Optional.of(matchday));
		when(teamRepository.findById(homeTeamId)).thenReturn(Optional.of(homeTeam));
		when(teamRepository.findById(awayTeamId)).thenReturn(Optional.of(awayTeam));
		when(matchRepository.existsByMatchdayIdAndHomeTeamIdAndAwayTeamId(matchdayId, homeTeamId, awayTeamId))
				.thenReturn(false);
		when(matchRepository.existsByMatchdayIdAndHomeTeamIdAndAwayTeamId(matchdayId, awayTeamId, homeTeamId))
				.thenReturn(true);

		// when / then
		assertThatThrownBy(() -> service.createMatch(matchdayId, homeTeamId, awayTeamId, false))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("Match already exists: AWY vs HOM");
		verify(matchRepository, never()).save(any(Match.class));
	}

	@Test
	void givenExistingMatch_whenAddLeg_thenAdditionalRaceCreated() {
		// given
		var matchId = UUID.randomUUID();
		var matchdayId = UUID.randomUUID();

		var season = new Season("Test Season");
		var matchday = org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(season, "MD1", 1);
		matchday.setId(matchdayId);
		// legs lives on the phase. Allow more than 1 leg for addLeg tests.
		matchday.getPhase().setLegs(99);

		var homeTeam = new Team();
		homeTeam.setShortName("HOM");
		var awayTeam = new Team();
		awayTeam.setShortName("AWY");

		var match = new Match(matchday, homeTeam, awayTeam);
		match.setId(matchId);
		// One existing race (first leg)
		var existingRace = new Race();
		existingRace.setMatchday(matchday);
		existingRace.setMatch(match);
		match.setRaces(new ArrayList<>());
		match.getRaces().add(existingRace);

		when(matchRepository.findById(matchId)).thenReturn(Optional.of(match));
		when(raceRepository.save(any(Race.class))).thenAnswer(inv -> inv.getArgument(0));

		// when
		var result = service.addLeg(matchId);

		// then
		assertThat(result.getRaces()).hasSize(2);
		verify(raceRepository).save(any(Race.class));
	}

	@org.junit.jupiter.params.ParameterizedTest
	@org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
	void givenMatchWith1Leg_whenAddLeg_thenSecondLegHasSwappedHomeAway(boolean collectionEnabled) {
		// given
		var matchId = UUID.randomUUID();
		var season = new Season("Test Season");
		var matchday = org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(season, "MD1", 1);
		matchday.setId(UUID.randomUUID());
		// legs lives on the phase. Allow more legs for addLeg tests.
		matchday.getPhase().setLegs(99);

		var homeTeam = new Team();
		homeTeam.setId(UUID.randomUUID());
		homeTeam.setShortName("HOM");
		var awayTeam = new Team();
		awayTeam.setId(UUID.randomUUID());
		awayTeam.setShortName("AWY");

		var match = new Match(matchday, homeTeam, awayTeam);
		match.setId(matchId);
		var leg1 = new Race();
		leg1.setMatch(match);
		match.setRaces(new ArrayList<>());
		match.getRaces().add(leg1);

		when(matchRepository.findById(matchId)).thenReturn(Optional.of(match));
		when(raceRepository.save(any(Race.class))).thenAnswer(inv -> inv.getArgument(0));

		// when
		service.addLeg(matchId);

		// then
		var savedRace = match.getRaces().get(1);
        assertThat(savedRace.getDateTime()).isNull();
		assertThat(savedRace.getHomeTeam()).isEqualTo(awayTeam);
		assertThat(savedRace.getAwayTeam()).isEqualTo(homeTeam);
	}

	@Test
	void givenMatchWith2Legs_whenAddThirdLeg_thenNoSwap() {
		// given
		var matchId = UUID.randomUUID();
		var season = new Season("Test Season");
		var matchday = org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(season, "MD1", 1);
		matchday.setId(UUID.randomUUID());
		// legs lives on the phase. Allow more legs for addLeg tests.
		matchday.getPhase().setLegs(99);

		var homeTeam = new Team();
		homeTeam.setId(UUID.randomUUID());
		homeTeam.setShortName("HOM");
		var awayTeam = new Team();
		awayTeam.setId(UUID.randomUUID());
		awayTeam.setShortName("AWY");

		var match = new Match(matchday, homeTeam, awayTeam);
		match.setId(matchId);
		match.setRaces(new ArrayList<>());
		match.getRaces().add(new Race());
		match.getRaces().add(reversedLeg(match));

		when(matchRepository.findById(matchId)).thenReturn(Optional.of(match));
		when(raceRepository.save(any(Race.class))).thenAnswer(inv -> inv.getArgument(0));

		// when
		service.addLeg(matchId);

		// then
		var savedRace = match.getRaces().get(2);
		assertThat(savedRace.getHomeTeam()).isEqualTo(homeTeam);
		assertThat(savedRace.getAwayTeam()).isEqualTo(awayTeam);
	}

	@Test
	void givenOnlyTheReversedLegLeft_whenAddLeg_thenTheHomeLegReturns() {
		// given
		var match = twoLegMatch();
		match.getRaces().add(reversedLeg(match));
		when(matchRepository.findById(match.getId())).thenReturn(Optional.of(match));

		// when
		service.addLeg(match.getId());

		// then
		assertThat(match.getRaces()).as("one leg per orientation").extracting(Race::getHomeTeam)
				.containsExactly(match.getAwayTeam(), match.getHomeTeam());
	}

	private static Match twoLegMatch() {
		var matchday = org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(new Season("Test Season"), "MD1", 1);
		matchday.getPhase().setLegs(2);
		var home = new Team("Test Home", "HOM");
		home.setId(UUID.randomUUID());
		var away = new Team("Test Away", "AWY");
		away.setId(UUID.randomUUID());
		var match = new Match(matchday, home, away);
		match.setId(UUID.randomUUID());
		return match;
	}

	private static Race reversedLeg(Match match) {
		var race = new Race();
		race.setMatch(match);
		race.setHomeTeamOverride(match.getAwayTeam());
		race.setAwayTeamOverride(match.getHomeTeam());
		return race;
	}


	@Test
	void givenExistingMatch_whenDeleteMatch_thenDeletesAndReturnsMatchdayId() {
		// given
		var matchId = UUID.randomUUID();
		var matchdayId = UUID.randomUUID();

		var season = new Season("Test Season");
        season.setId(UUID.randomUUID());
        when(seasonRepository.findByIdForUpdate(season.getId())).thenReturn(Optional.of(season));
		var matchday = org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(season, "MD1", 1);
		matchday.setId(matchdayId);

		var homeTeam = new Team();
		homeTeam.setShortName("HOM");

		var match = new Match(matchday, homeTeam, null);
		match.setId(matchId);

		when(matchRepository.findById(matchId)).thenReturn(Optional.of(match));

		// when
		var result = service.deleteMatch(matchId);

		// then
		assertThat(result).isEqualTo(matchdayId);
		verify(matchRepository).delete(match);
	}
}
