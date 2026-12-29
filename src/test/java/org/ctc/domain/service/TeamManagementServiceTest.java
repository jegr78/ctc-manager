package org.ctc.domain.service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.admin.dto.TeamForm;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.multipart.MultipartFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TeamManagementServiceTest {

	@Mock
	private TeamRepository teamRepository;
	@Mock
	private SeasonRepository seasonRepository;
	@Mock
	private RaceLineupRepository raceLineupRepository;
	@Mock
	private SeasonDriverRepository seasonDriverRepository;
	@Mock
	private SeasonTeamRepository seasonTeamRepository;
	@Mock
	private FileStorageService fileStorageService;
	@Mock
	private TeamParentService teamParents;

	@InjectMocks
	private TeamManagementService service;

	private Team createTeam(String shortName, String name) {
		var team = new Team(name, shortName);
		team.setId(UUID.randomUUID());
		return team;
	}

	@Nested
	class PropagateColorsTest {

		@Test
		void givenSubTeamWithNoColors_whenPropagateLookToSubTeams_thenSubTeamColorsSet() {
			// given
			var parent = createTeam("PAR", "Parent");
			parent.setPrimaryColor("#FF0000");
			parent.setSecondaryColor("#00FF00");
			parent.setAccentColor("#0000FF");

			var sub = createTeam("SUB", "Sub Team");
			sub.setParentTeam(parent);
			parent.setSubTeams(List.of(sub));

			// when
			service.propagateLookToSubTeams(parent);

			// then
			assertThat(sub.getPrimaryColor()).isEqualTo("#FF0000");
			assertThat(sub.getSecondaryColor()).isEqualTo("#00FF00");
			assertThat(sub.getAccentColor()).isEqualTo("#0000FF");
			verify(teamRepository).save(sub);
		}

		@Test
		void givenSubTeamWithExistingColors_whenPropagateLookToSubTeams_thenColorsNotOverwritten() {
			// given
			var parent = createTeam("PAR", "Parent");
			parent.setPrimaryColor("#FF0000");
			parent.setSecondaryColor("#00FF00");
			parent.setAccentColor("#0000FF");

			var sub = createTeam("SUB", "Sub Team");
			sub.setParentTeam(parent);
			sub.setPrimaryColor("#111111");
			sub.setSecondaryColor("#222222");
			sub.setAccentColor("#333333");
			parent.setSubTeams(List.of(sub));

			// when
			service.propagateLookToSubTeams(parent);

			// then
			assertThat(sub.getPrimaryColor()).isEqualTo("#111111");
			assertThat(sub.getSecondaryColor()).isEqualTo("#222222");
			assertThat(sub.getAccentColor()).isEqualTo("#333333");
			verify(teamRepository, never()).save(any());
		}
	}

	@Nested
	class PropagateLogoTest {

		@Test
		void givenSubTeamWithNoLogo_whenPropagateLogoToSubTeams_thenLogoSet() {
			// given
			var parent = createTeam("PAR", "Parent");
			var sub = createTeam("SUB", "Sub Team");
			sub.setParentTeam(parent);
			parent.setSubTeams(List.of(sub));

			// when
			service.propagateLogoToSubTeams(parent, null, "/uploads/teams/logo.png");

			// then
			assertThat(sub.getLogoUrl()).isEqualTo("/uploads/teams/logo.png");
			verify(teamRepository).save(sub);
		}

		@Test
		void givenSubTeamWithExistingLogo_whenPropagateLogoToSubTeams_thenLogoNotOverwritten() {
			// given
			var parent = createTeam("PAR", "Parent");
			var sub = createTeam("SUB", "Sub Team");
			sub.setParentTeam(parent);
			sub.setLogoUrl("/uploads/teams/existing.png");
			parent.setSubTeams(List.of(sub));

			// when
			service.propagateLogoToSubTeams(parent, null, "/uploads/teams/logo.png");

			// then
			assertThat(sub.getLogoUrl()).isEqualTo("/uploads/teams/existing.png");
			verify(teamRepository, never()).save(any());
		}
	}

	@Nested
	class FindParentTeamsSortedTest {

		@Test
		void whenFindParentTeamsSorted_thenReturnsOnlyParentTeamsSortedByShortName() {
			// given
			var teamB = createTeam("BRV", "Bravo");
			var teamA = createTeam("ALF", "Alpha");
			var subTeam = createTeam("SUB", "Sub");
			subTeam.setParentTeam(teamA);

			when(teamRepository.findAll()).thenReturn(List.of(teamB, teamA, subTeam));

			// when
			var result = service.findParentTeamsSorted();

			// then
			assertThat(result).hasSize(2);
			assertThat(result.get(0).getShortName()).isEqualTo("ALF");
			assertThat(result.get(1).getShortName()).isEqualTo("BRV");
		}
	}

	@Nested
	class TeamDetailSeasonOrderTest {

		@Test
		void givenSeasonNamesSortingAgainstTime_whenLoadingTeamDetail_thenListNewestSeasonFirst() {
			// given
			var team = createTeam("ALF", "Alpha");
			var ninth = new Season("Season 9", 2025, 2);
			ninth.setId(UUID.randomUUID());
			var tenth = new Season("Season 10", 2026, 1);
			tenth.setId(UUID.randomUUID());
			var driver = new org.ctc.domain.model.Driver("Test_driver", "Test driver");
			driver.setId(UUID.randomUUID());
			when(teamRepository.findById(team.getId())).thenReturn(Optional.of(team));
			when(seasonRepository.findBySeasonTeamsTeamId(team.getId())).thenReturn(List.of(ninth, tenth));
			when(raceLineupRepository.findFieldedDrivers(List.of(team.getId()))).thenReturn(List.of());
			when(seasonDriverRepository.findByTeamIdIn(List.of(team.getId()))).thenReturn(List.of(
					new org.ctc.domain.model.SeasonDriver(ninth, driver, team), new org.ctc.domain.model.SeasonDriver(tenth, driver, team)));

			// when
			var detail = service.getTeamDetailData(team.getId());

			// then
			assertThat(detail.seasonDriverGroups()).extracting(group -> group.season().getName())
					.as("year and number decide the order, not the season name").containsExactly("Season 10", "Season 9");
		}
	}

	@Nested
	class TeamDetailLineupOrderTest {

		@Test
		void givenLineupsAndAnActiveSeason_whenLoadingTeamDetail_thenListActiveFirstThenNewest() {
			// given
			var team = createTeam("ALF", "Alpha");
			var ninth = new Season("Beta", 2024, 2);
			ninth.setId(UUID.randomUUID());
			var tenth = new Season("Alpha", 2025, 1);
			tenth.setId(UUID.randomUUID());
			var newest = new Season("Gamma", 2026, 1);
			newest.setId(UUID.randomUUID());
			var active = new Season("Zeta", 2023, 1);
			active.setId(UUID.randomUUID());
			active.setActive(true);
			var driver = new org.ctc.domain.model.Driver("Test_driver", "Test driver");
			driver.setId(UUID.randomUUID());
			when(teamRepository.findById(team.getId())).thenReturn(Optional.of(team));
			when(seasonRepository.findBySeasonTeamsTeamId(team.getId())).thenReturn(List.of(ninth, active, newest, tenth));
			when(raceLineupRepository.findFieldedDrivers(List.of(team.getId()))).thenReturn(List.of(lineup(ninth, driver, team), lineup(active, driver, team),
					lineup(newest, driver, team), lineup(tenth, driver, team)));
			when(seasonDriverRepository.findByTeamIdIn(List.of(team.getId()))).thenReturn(List.of());

			// when
			var detail = service.getTeamDetailData(team.getId());

			// then
			assertThat(detail.seasonDriverGroups()).extracting(group -> group.season().getName())
					.as("the active season leads, then year and number decide, not the name").containsExactly("Zeta", "Gamma", "Alpha", "Beta");
		}

		private RaceLineupRepository.FieldedDriver lineup(Season season, org.ctc.domain.model.Driver driver, Team team) {
			return new RaceLineupRepository.FieldedDriver() {
				@Override
				public Season getSeason() {
					return season;
				}

				@Override
				public Team getTeam() {
					return team;
				}

				@Override
				public org.ctc.domain.model.Driver getDriver() {
					return driver;
				}
			};
		}
	}

	@Nested
	class FindByIdTest {

		@Test
		void givenExistingId_whenFindById_thenReturnsTeam() {
			// given
			var id = UUID.randomUUID();
			var team = createTeam("TA", "Team A");
			when(teamRepository.findById(id)).thenReturn(Optional.of(team));

			// when
			var result = service.findById(id);

			// then
			assertThat(result).isEqualTo(team);
		}

		@Test
		void givenNonExistentId_whenFindById_thenThrowsEntityNotFoundException() {
			// given
			var id = UUID.randomUUID();
			when(teamRepository.findById(id)).thenReturn(Optional.empty());

			// when / then
			assertThatThrownBy(() -> service.findById(id))
					.isInstanceOf(EntityNotFoundException.class)
					.hasMessageContaining("Team")
					.hasMessageContaining(id.toString());
		}
	}

	@Nested
	class SaveTest {

		@Test
		void givenNewTeamPrimitives_whenSave_thenCreatesTeam() {
			// given
			when(teamRepository.save(any(Team.class))).thenAnswer(inv -> inv.getArgument(0));

			// when
			var result = service.save(null, "New Team", "NT", null, null, null, null);

			// then
			assertThat(result.getName()).isEqualTo("New Team");
			assertThat(result.getShortName()).isEqualTo("NT");
			verify(teamRepository).save(any(Team.class));
		}

		@Test
		void givenExistingTeamPrimitives_whenSave_thenUpdatesAndPropagatesColors() {
			// given
			var id = UUID.randomUUID();
			var existing = createTeam("OT", "Old Team");
			existing.setPrimaryColor("#000000");

			var sub = createTeam("SUB", "Sub");
			sub.setParentTeam(existing);
			existing.setSubTeams(List.of(sub));

			when(teamRepository.findById(id)).thenReturn(Optional.of(existing));
			when(teamRepository.save(any(Team.class))).thenAnswer(inv -> inv.getArgument(0));

			// when
			var result = service.save(id, "Updated Team", "UT", "#FF0000", "#00FF00", "#0000FF", null);

			// then
			assertThat(result.getName()).isEqualTo("Updated Team");
			assertThat(result.getShortName()).isEqualTo("UT");
			assertThat(result.getPrimaryColor()).isEqualTo("#FF0000");
			verify(teamRepository).save(existing);
		}
	}

	@Nested
	class SaveFormTest {

		private final Team existing = createTeam("TST", "Test Team");
		private final TeamForm form = new TeamForm();

		@BeforeEach
		void fillForm() {
			form.setId(existing.getId());
			form.setName("Test Renamed");
			form.setShortName("TRN");
			when(teamRepository.findById(existing.getId())).thenReturn(Optional.of(existing));
			lenient().when(teamRepository.save(any(Team.class))).thenAnswer(inv -> inv.getArgument(0));
		}

		@Test
		void givenRequestWithoutParentFields_whenSave_thenTheParentStaysUntouched() {
			// when
			service.save(form);

			// then
			assertThat(existing.getName()).isEqualTo("Test Renamed");
			verify(teamParents, never()).change(any(), any(), any(), anyBoolean(), any());
		}

		@Test
		void givenTheParentThePageShowed_whenSave_thenTheParentStaysUntouched() {
			// given
			var parentId = UUID.randomUUID();
			form.setLoadedParentTeamId(parentId);
			form.setParentTeamId(parentId);

			// when
			service.save(form);

			// then
			verify(teamParents, never()).change(any(), any(), any(), anyBoolean(), any());
		}

		@Test
		void givenNoParentChosen_whenSave_thenTheShownParentIsRemoved() {
			// given
			var shown = UUID.randomUUID();
			form.setLoadedParentTeamId(shown);
			form.setParentChangeConfirmed(true);

			// when
			service.save(form);

			// then
			verify(teamParents).change(existing.getId(), shown, null, true, null);
		}
	}

	@Nested
	class DeleteTeamTest {

		@Test
		void givenExistingTeam_whenDelete_thenRemoves() {
			// given
			var id = UUID.randomUUID();
			var team = createTeam("TA", "Team A");
			when(teamRepository.findById(id)).thenReturn(Optional.of(team));

			// when
			service.delete(id);

			// then
			verify(teamRepository).delete(team);
			verify(teamRepository).flush();
		}
	}

	@Nested
	class UploadLogoTest {

		@Test
		void givenValidLogo_whenUploadLogo_thenStoresAndPropagates() throws Exception {
			// given
			var id = UUID.randomUUID();
			var team = createTeam("TA", "Team A");
			team.setLogoUrl("/uploads/teams/old.png");

			var sub = createTeam("SUB", "Sub");
			sub.setParentTeam(team);
			team.setSubTeams(List.of(sub));

			var logo = mock(MultipartFile.class);

			when(teamRepository.findById(id)).thenReturn(Optional.of(team));
			when(fileStorageService.storeImage("teams", id, logo)).thenReturn("/uploads/teams/new.png");
			when(teamRepository.save(any(Team.class))).thenAnswer(inv -> inv.getArgument(0));

			// when
			service.uploadLogo(id, logo);

			// then
			verify(fileStorageService).deleteAfterCommit("/uploads/teams/old.png");
			verify(fileStorageService).storeImage("teams", id, logo);
			assertThat(team.getLogoUrl()).isEqualTo("/uploads/teams/new.png");
		}

		@Test
		void givenIoException_whenUploadLogo_thenThrowsBusinessRuleException() throws Exception {
			// given
			var id = UUID.randomUUID();
			var team = createTeam("TA", "Team A");
			var logo = mock(MultipartFile.class);

			when(teamRepository.findById(id)).thenReturn(Optional.of(team));
			when(fileStorageService.storeImage("teams", id, logo)).thenThrow(new IOException("disk full"));

			// when / then
			assertThatThrownBy(() -> service.uploadLogo(id, logo))
					.isInstanceOf(BusinessRuleException.class)
					.hasMessageContaining("Logo upload failed");
		}

		@Test
		void givenRuntimeException_whenUploadLogo_thenPropagates() throws Exception {
			// given
			var id = UUID.randomUUID();
			var team = createTeam("TA", "Team A");
			var logo = mock(MultipartFile.class);

			when(teamRepository.findById(id)).thenReturn(Optional.of(team));
			when(fileStorageService.storeImage("teams", id, logo)).thenThrow(new RuntimeException("unexpected error"));

			// when / then
			assertThatThrownBy(() -> service.uploadLogo(id, logo))
					.isInstanceOf(RuntimeException.class)
					.isNotInstanceOf(BusinessRuleException.class);
		}
	}

	@Nested
	class SubTeamTest {

		private static final String[] LOOK = {"logoUrl", "primaryColor", "secondaryColor", "accentColor"};

		@Test
		void givenParentTeam_whenAddSubTeam_thenCreatesSubTeam() {
			// given
			var parentId = UUID.randomUUID();
			var parent = createTeam("PAR", "Parent");
			parent.setSubTeams(new ArrayList<>());

			when(teamParents.requireParent(parentId)).thenReturn(parent);
			when(teamRepository.save(any(Team.class))).thenAnswer(inv -> inv.getArgument(0));

			// when
			var result = service.addSubTeam(parentId, "Sub Team", "SUB");

			// then
			assertThat(result.getName()).isEqualTo("Sub Team");
			assertThat(result.getShortName()).isEqualTo("SUB");
			assertThat(result.getParentTeam()).isEqualTo(parent);
			verify(teamRepository).save(any(Team.class));
		}

		@Test
		void givenParentTeamWithALook_whenAddSubTeam_thenTheSubTeamInheritsIt() {
			// given
			var parentId = UUID.randomUUID();
			var parent = teamWithLook();
			when(teamParents.requireParent(parentId)).thenReturn(parent);
			when(teamRepository.save(any(Team.class))).thenAnswer(inv -> inv.getArgument(0));

			// when
			var result = service.addSubTeam(parentId, "Sub Team", "SUB");

			// then
			assertThat(result).usingRecursiveComparison().comparingOnlyFields(LOOK).isEqualTo(parent);
		}

		@Test
		void givenSubTeamWithoutALook_whenItsParentIsSaved_thenTheSubTeamInheritsLogoAndColors() {
			// given
			var parent = teamWithLook();
			var sub = createTeam("SUB", "Sub");
			sub.setParentTeam(parent);
			parent.setSubTeams(List.of(sub));
			var id = UUID.randomUUID();
			when(teamRepository.findById(id)).thenReturn(Optional.of(parent));
			when(teamRepository.save(any(Team.class))).thenAnswer(inv -> inv.getArgument(0));

			// when
			service.save(id, "Parent", "PAR", "#FF0000", "#00FF00", "#0000FF", null);

			// then
			assertThat(sub).usingRecursiveComparison().comparingOnlyFields(LOOK).isEqualTo(parent);
		}

		@Test
		void givenSubTeamWithItsOwnLogo_whenItIsSavedWithoutColors_thenOnlyTheMissingColorsAreInherited() {
			// given
			var sub = createTeam("SUB", "Sub");
			sub.setParentTeam(teamWithLook());
			sub.setLogoUrl("/uploads/teams/own.png");
			var id = UUID.randomUUID();
			when(teamRepository.findById(id)).thenReturn(Optional.of(sub));
			when(teamRepository.save(any(Team.class))).thenAnswer(inv -> inv.getArgument(0));

			// when
			var result = service.save(id, "Sub", "SUB", "#111111", null, null, null);

			// then
			assertThat(result.getLogoUrl()).isEqualTo("/uploads/teams/own.png");
			assertThat(result.getPrimaryColor()).isEqualTo("#111111");
			assertThat(result.getSecondaryColor()).isEqualTo("#00FF00");
			assertThat(result.getAccentColor()).isEqualTo("#0000FF");
		}

		private Team teamWithLook() {
			var team = createTeam("PAR", "Parent");
			team.setLogoUrl("/uploads/teams/parent.png");
			team.setPrimaryColor("#FF0000");
			team.setSecondaryColor("#00FF00");
			team.setAccentColor("#0000FF");
			return team;
		}

		@Test
		void givenSubTeam_whenRemoveSubTeam_thenDeletesSubTeam() {
			// given
			var subId = UUID.randomUUID();
			var parent = createTeam("PAR", "Parent Team");
			parent.setId(UUID.randomUUID());
			var sub = createTeam("SUB", "Sub Team");
			sub.setParentTeam(parent);
			when(teamRepository.findById(subId)).thenReturn(Optional.of(sub));

			// when
			service.removeSubTeam(parent.getId(), subId);

			// then
			verify(teamRepository).delete(sub);
		}
	}

	@Nested
	class FindSeasonTeamByIdTest {

		@Test
		void givenSeasonTeamExists_whenFindSeasonTeamById_thenReturnsSeasonTeam() {
			// given
			var id = UUID.randomUUID();
			var season = new Season("Test Season");
			season.setId(UUID.randomUUID());
			var team = createTeam("TST", "Test Team");
			var seasonTeam = new SeasonTeam(season, team);
			seasonTeam.setId(id);
			when(seasonTeamRepository.findById(id)).thenReturn(Optional.of(seasonTeam));

			// when
			var result = service.findSeasonTeamById(id);

			// then
			assertThat(result).isEqualTo(seasonTeam);
		}

		@Test
		void givenSeasonTeamNotFound_whenFindSeasonTeamById_thenThrowsEntityNotFoundException() {
			// given
			var id = UUID.randomUUID();
			when(seasonTeamRepository.findById(id)).thenReturn(Optional.empty());

			// when / then
			assertThatThrownBy(() -> service.findSeasonTeamById(id))
					.isInstanceOf(EntityNotFoundException.class)
					.hasMessageContaining("SeasonTeam");
		}
	}

	@Nested
	class FindSeasonTeamsBySeasonIdTest {

		@Test
		void whenFindSeasonTeamsBySeasonId_thenReturnsList() {
			// given
			var seasonId = UUID.randomUUID();
			var season = new Season("Test Season");
			season.setId(seasonId);
			var team1 = createTeam("T1", "Team 1");
			var team2 = createTeam("T2", "Team 2");
			var st1 = new SeasonTeam(season, team1);
			st1.setId(UUID.randomUUID());
			var st2 = new SeasonTeam(season, team2);
			st2.setId(UUID.randomUUID());
			when(seasonTeamRepository.findBySeasonId(seasonId)).thenReturn(List.of(st1, st2));

			// when
			var result = service.findSeasonTeamsBySeasonId(seasonId);

			// then
			assertThat(result).hasSize(2);
			verify(seasonTeamRepository).findBySeasonId(seasonId);
		}
	}
}
