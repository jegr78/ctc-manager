package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonFormat;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class StandingsViewServiceTest {

	@Mock private StandingsService standingsService;
	@Mock private DriverRankingService driverRankingService;
	@Mock private SeasonManagementService seasonManagementService;
	@Mock private SeasonPhaseService seasonPhaseService;

	@InjectMocks private StandingsViewService service;

	private List<Season> allSeasons;

	@BeforeEach
	void setUp() {
		allSeasons = List.of();
		when(seasonManagementService.findAll()).thenReturn(allSeasons);
	}

	@Test
	void givenAlltimeSeasonId_whenBuildView_thenReturnsAlltimeView() {
		// given
		when(standingsService.calculateAlltimeStandings()).thenReturn(List.of());
		when(driverRankingService.calculateAlltimeRanking()).thenReturn(List.of());

		// when
		var view = service.buildView(null, null, "alltime", null);

		// then
		assertThat(view.isAlltime()).isTrue();
		assertThat(view.selectedSeasonId()).isEqualTo("alltime");
		assertThat(view.hasRegularPhase()).isFalse();
		assertThat(view.selectedSeason()).isNull();
		assertThat(view.phase()).isNull();
		assertThat(view.groups()).isEmpty();
		assertThat(view.standings()).isNotNull();
		assertThat(view.driverRanking()).isNotNull();
		verify(seasonPhaseService, never()).findById(any());
		verify(seasonPhaseService, never()).findByType(any(), any());
	}

	@Test
	void givenExplicitPhaseId_whenBuildView_thenResolvesViaFindById() {
		// given
		UUID phaseId = UUID.randomUUID();
		UUID groupId = UUID.randomUUID();
		var season = new Season("Test-S", 2099, 1);
		setId(season, UUID.randomUUID());
		var phase = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.GROUPS, 0);
		phase.setFormat(SeasonFormat.LEAGUE);
		when(seasonPhaseService.findById(phaseId)).thenReturn(phase);
		when(seasonManagementService.findByIdOptional(season.getId())).thenReturn(Optional.of(season));
		when(seasonPhaseService.findAllPhases(season.getId())).thenReturn(List.of(phase));
		when(standingsService.officialStandings(phase.getId(), groupId)).thenReturn(List.of());
		when(driverRankingService.calculateRankingForPhase(phase.getId())).thenReturn(List.of());

		// when
		var view = service.buildView(phaseId, groupId, null, null);

		// then
		assertThat(view.hasRegularPhase()).isTrue();
		assertThat(view.phase()).isSameAs(phase);
		assertThat(view.selectedSeason()).isSameAs(season);
		assertThat(view.selectedGroupId()).isEqualTo(groupId);
		assertThat(view.combinedView()).isFalse(); // group selected
		assertThat(view.showBuchholz()).isFalse(); // LEAGUE not SWISS
	}

	@Test
	void givenLegacySeasonIdWithRegularPhase_whenBuildView_thenResolvesViaFindByType() {
		// given
		var season = new Season("Test-Legacy", 2099, 2);
		UUID seasonId = UUID.randomUUID();
		setId(season, seasonId);
		var phase = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.LEAGUE, 0);
		phase.setFormat(SeasonFormat.LEAGUE);
		when(seasonPhaseService.findByType(seasonId, PhaseType.REGULAR)).thenReturn(Optional.of(phase));
		when(seasonManagementService.findByIdOptional(seasonId)).thenReturn(Optional.of(season));
		when(seasonPhaseService.findAllPhases(seasonId)).thenReturn(List.of(phase));
		when(standingsService.officialStandings(phase.getId(), null)).thenReturn(List.of());
		when(driverRankingService.calculateRankingForPhase(phase.getId())).thenReturn(List.of());

		// when
		var view = service.buildView(null, null, seasonId.toString(), null);

		// then
		assertThat(view.hasRegularPhase()).isTrue();
		assertThat(view.phase()).isSameAs(phase);
		assertThat(view.combinedView()).isFalse(); // LEAGUE layout
	}

	@Test
	void givenLegacySeasonIdWithoutRegularPhase_whenBuildView_thenReturnsBarePageWithSeason() {
		// given
		var season = new Season("Test-NoPhase", 2099, 3);
		UUID seasonId = UUID.randomUUID();
		setId(season, seasonId);
		when(seasonPhaseService.findByType(seasonId, PhaseType.REGULAR)).thenReturn(Optional.empty());
		when(seasonManagementService.findByIdOptional(seasonId)).thenReturn(Optional.of(season));
		when(seasonPhaseService.findAllPhases(seasonId)).thenReturn(List.of());

		// when
		var view = service.buildView(null, null, seasonId.toString(), null);

		// then
		assertThat(view.hasRegularPhase()).isFalse();
		assertThat(view.phase()).isNull();
		assertThat(view.selectedSeason()).isSameAs(season);
		assertThat(view.standings()).isEmpty();
		assertThat(view.driverRanking()).isNull();
	}

	@Test
	void givenMalformedLegacySeasonId_whenBuildView_thenReturnsBarePageWithoutSelection() {
		// given — string that fails UUID parsing
		// when
		var view = service.buildView(null, null, "not-a-uuid", null);

		// then
		assertThat(view.selectedSeason()).isNull();
		assertThat(view.selectedSeasonId()).isEqualTo("not-a-uuid");
		assertThat(view.hasRegularPhase()).isFalse();
		assertThat(view.standings()).isNull();
		verify(seasonPhaseService, never()).findByType(any(), any());
	}

	@Test
	void givenNoParamsAndActiveSeason_whenBuildView_thenFallsBackToActive() {
		// given
		var season = new Season("Test-Active", 2099, 4);
		UUID seasonId = UUID.randomUUID();
		setId(season, seasonId);
		var phase = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.LEAGUE, 0);
		phase.setFormat(SeasonFormat.LEAGUE);
		when(seasonManagementService.findActiveSeason()).thenReturn(Optional.of(season));
		when(seasonPhaseService.findByType(seasonId, PhaseType.REGULAR)).thenReturn(Optional.of(phase));
		when(seasonManagementService.findByIdOptional(seasonId)).thenReturn(Optional.of(season));
		when(seasonPhaseService.findAllPhases(seasonId)).thenReturn(List.of(phase));
		when(standingsService.officialStandings(phase.getId(), null)).thenReturn(List.of());
		when(driverRankingService.calculateRankingForPhase(phase.getId())).thenReturn(List.of());

		// when
		var view = service.buildView(null, null, null, null);

		// then
		assertThat(view.hasRegularPhase()).isTrue();
		assertThat(view.phase()).isSameAs(phase);
	}

	@Test
	void givenNoParamsAndNoActiveSeason_whenBuildView_thenReturnsBarePage() {
		// given
		when(seasonManagementService.findActiveSeason()).thenReturn(Optional.empty());

		// when
		var view = service.buildView(null, null, null, null);

		// then
		assertThat(view.hasRegularPhase()).isFalse();
		assertThat(view.phase()).isNull();
		assertThat(view.selectedSeason()).isNull();
		assertThat(view.standings()).isNull();
	}

	@Test
	void givenEarlierMatchday_whenBuildView_thenTablesStopThereAndLinksLeadOn() {
		// given
		UUID phaseId = UUID.randomUUID();
		var season = new Season("Test-Paging", 2099, 6);
		setId(season, UUID.randomUUID());
		var phase = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.LEAGUE, 0);
		setId(phase, phaseId);
		var first = new Matchday(phase, "MD 1", 1);
		setId(first, UUID.randomUUID());
		var second = new Matchday(phase, "MD 2", 2);
		setId(second, UUID.randomUUID());
		when(seasonPhaseService.findById(phaseId)).thenReturn(phase);
		when(seasonManagementService.findByIdOptional(season.getId())).thenReturn(Optional.of(season));
		when(seasonPhaseService.findAllPhases(season.getId())).thenReturn(List.of(phase));
		when(standingsService.matchdayPages(phaseId, null)).thenReturn(List.of(
				new StandingsService.MatchdayPage(first, "MD 1", false), new StandingsService.MatchdayPage(second, "MD 2", true)));
		var past = List.of(new StandingsService.TeamStanding(new Team("Test team", "T-ONE")));
		when(standingsService.standingsThrough(first, null)).thenReturn(past);

		// when
		var view = service.buildView(phaseId, null, null, first.getId());
		var current = service.buildView(phaseId, null, null, second.getId());

		// then
		assertThat(view.standings()).isSameAs(past);
		assertThat(view.matchdays().isPast()).isTrue();
		assertThat(view.matchdays().getPrevious()).isNull();
		assertThat(view.matchdays().getNext().href()).as("the last matchday is the current table")
				.isEqualTo("/admin/standings?phase=" + phaseId);
		assertThat(view.groupTabMatchdayId()).isEqualTo(first.getId());
		assertThat(current.matchdays().isPast()).isFalse();
		assertThat(current.matchdays().getPrevious().href()).endsWith("&matchday=" + first.getId());
		verify(driverRankingService).calculateRankingThrough(first);
		verify(standingsService).officialStandings(phaseId, null);
	}

	@Test
	void givenGroupsLayoutWithNoGroupSelected_whenBuildView_thenCombinedView() {
		// given
		UUID phaseId = UUID.randomUUID();
		var season = new Season("Test-Groups-Combined", 2099, 5);
		setId(season, UUID.randomUUID());
		var phase = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.GROUPS, 0);
		phase.setFormat(SeasonFormat.LEAGUE);
		var groupA = new SeasonPhaseGroup(phase, "Group A", 0);
		var groupB = new SeasonPhaseGroup(phase, "Group B", 1);
		phase.getGroups().add(groupA);
		phase.getGroups().add(groupB);
		when(seasonPhaseService.findById(phaseId)).thenReturn(phase);
		when(seasonManagementService.findByIdOptional(season.getId())).thenReturn(Optional.of(season));
		when(seasonPhaseService.findAllPhases(season.getId())).thenReturn(List.of(phase));
		when(standingsService.officialStandings(phase.getId(), null)).thenReturn(List.of());
		when(driverRankingService.calculateRankingForPhase(phase.getId())).thenReturn(List.of());

		// when
		var view = service.buildView(phaseId, null, null, null);

		// then
		assertThat(view.combinedView()).isTrue();
		assertThat(view.showGroupColumn()).isTrue();
		assertThat(view.groups()).hasSize(2);
	}

	@Test
	void givenSwissFormatWithGroupSelected_whenBuildView_thenUsesBuchholz() {
		// given
		UUID phaseId = UUID.randomUUID();
		UUID groupId = UUID.randomUUID();
		var season = new Season("Test-Swiss", 2099, 6);
		setId(season, UUID.randomUUID());
		var phase = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.GROUPS, 0);
		phase.setFormat(SeasonFormat.SWISS);
		when(seasonPhaseService.findById(phaseId)).thenReturn(phase);
		when(seasonManagementService.findByIdOptional(season.getId())).thenReturn(Optional.of(season));
		when(seasonPhaseService.findAllPhases(season.getId())).thenReturn(List.of(phase));
		when(standingsService.officialStandings(phase.getId(), groupId)).thenReturn(List.of());
		when(driverRankingService.calculateRankingForPhase(phase.getId())).thenReturn(List.of());

		// when
		var view = service.buildView(phaseId, groupId, null, null);

		// then
		assertThat(view.showBuchholz()).isTrue();
		verify(standingsService).officialStandings(phase.getId(), groupId);
		verify(standingsService, never()).calculateStandings(eq(phase.getId()), any());
	}

	@Test
	void givenSwissLeagueWithoutGroup_whenBuildView_thenUsesBuchholz() {
		// given
		UUID phaseId = UUID.randomUUID();
		var season = new Season("Test Swiss league", 2099, 7);
		setId(season, UUID.randomUUID());
		var phase = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.LEAGUE, 0);
		phase.setFormat(SeasonFormat.SWISS);
		when(seasonPhaseService.findById(phaseId)).thenReturn(phase);
		when(seasonManagementService.findByIdOptional(season.getId())).thenReturn(Optional.of(season));
		when(seasonPhaseService.findAllPhases(season.getId())).thenReturn(List.of(phase));
		// when
		var view = service.buildView(phaseId, null, null, null);
		// then
		assertThat(view.showBuchholz()).isTrue();
		verify(standingsService).officialStandings(phase.getId(), null);
	}

	/** Reflection helper — JPA entities have UUID id field generated by Hibernate; tests need to set it. */
	private static void setId(Object entity, UUID id) {
		try {
			var field = entity.getClass().getDeclaredField("id");
			field.setAccessible(true);
			field.set(entity, id);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("Cannot set id on " + entity.getClass(), e);
		}
	}
}
