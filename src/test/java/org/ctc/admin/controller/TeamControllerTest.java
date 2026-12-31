package org.ctc.admin.controller;

import org.ctc.TestHelper;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.*;
import org.ctc.domain.service.FileStorageService;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.AfterEach;
import java.util.List;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class TeamControllerTest {

	@Autowired
	private SeasonDriverRepository seasonDriverRepository;

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private TeamRepository teamRepository;

	@Autowired
	private SeasonRepository seasonRepository;

	@Autowired
	private DriverRepository driverRepository;

	@Autowired
	private MatchdayRepository matchdayRepository;

	@Autowired
	private MatchRepository matchRepository;

	@Autowired
	private RaceRepository raceRepository;

	@Autowired
	private RaceLineupRepository raceLineupRepository;

	@Autowired
	private SeasonPhaseRepository seasonPhaseRepository;

	@Autowired
	private SeasonTeamRepository seasonTeamRepository;

	@Autowired
	private TestHelper testHelper;

	@Autowired
	private FileStorageService fileStorageService;

	@AfterEach
	void removeCreatedRows() {
		teamRepository.findByShortName("MVR").ifPresent(testHelper::created);
		testHelper.deleteCreated();
	}

	@Test
	void whenGetTeams_thenReturnsTeamsView() throws Exception {
		// when
		mockMvc.perform(get("/admin/teams"))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/teams"))
				.andExpect(model().attributeExists("parentTeams"))
				.andExpect(content().string(containsString("data-admin-list")))
				.andExpect(content().string(containsString("data-list-search")))
				.andExpect(content().string(containsString("data-list-reset")))
				.andExpect(content().string(containsString("data-list-count")))
				.andExpect(content().string(containsString("data-list-entry")));
	}

	@Test
	void givenValidTeamForm_whenSaveTeam_thenRedirectsAndPersists() throws Exception {
		// when
		mockMvc.perform(post("/admin/teams/save")
						.param("name", "MockMvc Racing")
						.param("shortName", "MVR"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/teams"));

		// then
		var saved = teamRepository.findByShortName("MVR");
		assertTrue(saved.isPresent());
		assertEquals("MockMvc Racing", saved.get().getName());
	}

	@Test
	void givenChosenParent_whenSaveTeam_thenItIsStoredAndAnOldRequestWithoutTheFieldKeepsIt() throws Exception {
		// given
		var parent = testHelper.createTeam("Test Parent Racing", "T-PAR");
		var team = testHelper.createTeam("Test Parent Red", "T-RED");

		// when
		mockMvc.perform(saveRequest(team).param("parentTeamId", parent.getId().toString()).param("loadedParentTeamId", ""))
				.andExpect(redirectedUrl("/admin/teams"));
		mockMvc.perform(saveRequest(team)).andExpect(redirectedUrl("/admin/teams"));

		// then
		mockMvc.perform(get("/admin/teams/" + team.getId() + "/edit"))
				.andExpect(model().attribute("teamForm", org.hamcrest.Matchers.hasProperty("parentTeamId", org.hamcrest.Matchers.is(parent.getId()))));
	}

	@Test
	void givenRefusedParent_whenSaveTeam_thenTheFormReturnsWithTheErrorAndTheTypedValues() throws Exception {
		// given
		var parent = testHelper.createTeam("Test Parent Racing", "T-PAR");
		var sub = testHelper.createSubTeam("Test Parent Red", "T-RED", parent);
		var team = testHelper.createTeam("Test Parent Blue", "T-BLU");

		// when / then
		for (var refused : java.util.List.of(sub.getId().toString(), "no-id")) {
			mockMvc.perform(post("/admin/teams/save").param("id", team.getId().toString()).param("name", "Test Typed")
							.param("shortName", "T-NEW").param("parentTeamId", refused))
					.andExpect(status().isOk())
					.andExpect(view().name("admin/team-form"))
					.andExpect(model().attributeHasFieldErrors("teamForm", "parentTeamId"))
					.andExpect(content().string(containsString("value=\"T-NEW\"")));
		}
		assertEquals("T-BLU", teamRepository.findById(team.getId()).orElseThrow().getShortName());
	}

	@Test
	void givenTickForAnotherParent_whenAnotherFieldIsRefused_thenTheTickIsGone() throws Exception {
		// given
		var fixture = testHelper.createFullSeasonFixture("Test_Tick");
		var parent = fixture.homeTeam();
		var team = testHelper.createTeam("Test Parent Red", "T-RED");
		var driver = testHelper.createDriver("Test_Tick_1", "Test Tick");
		var race = fixture.race();
		race.setHomeTeamOverride(team);
		race.setAwayTeamOverride(fixture.awayTeam());
		race.getResults().add(new RaceResult(race, driver, 1, 1, false));
		raceRepository.save(race);
		raceLineupRepository.save(new RaceLineup(race, driver, team));

		// when / then
		for (var confirmedFor : java.util.List.of(team, parent)) {
			mockMvc.perform(saveRequest(team).param("discordRoleId", "no-role").param("parentTeamId", parent.getId().toString())
							.param("parentChangeConfirmed", "true").param("confirmedParentTeamId", confirmedFor.getId().toString()))
					.andExpect(status().isOk())
					.andExpect(content().string(containsString("T-RED in place of Test_Tick_HOM")))
					.andExpect(model().attribute("teamForm", org.hamcrest.Matchers.hasProperty("parentChangeConfirmed",
							org.hamcrest.Matchers.is(confirmedFor == parent))));
		}
	}

	@Test
	void givenSubTeam_whenAddingASubTeamBelowIt_thenItIsRefused() throws Exception {
		// given
		var parent = testHelper.createTeam("Test Parent Racing", "T-PAR");
		var sub = testHelper.createSubTeam("Test Parent Red", "T-RED", parent);

		// when / then
		mockMvc.perform(post("/admin/teams/" + sub.getId() + "/add-sub-team").param("subName", "Test Below").param("subShortName", "T-LOW"))
				.andExpect(redirectedUrl("/admin/teams/" + sub.getId() + "/edit"))
				.andExpect(flash().attribute("errorMessage", "This team cannot be a parent team. Choose another one."));
		assertTrue(teamRepository.findByShortName("T-LOW").isEmpty());
	}

	@Test
	void givenDriverForTwoSisterTeams_whenOneLeavesItsParent_thenThePageShowsTheStoredTeam() throws Exception {
		// given
		var parent = testHelper.createTeam("Test Parent Racing", "T-PAR");
		var red = testHelper.createSubTeam("Test Parent Red", "T-RED", parent);
		var blue = testHelper.createSubTeam("Test Parent Blue", "T-BLU", parent);
		var season = testHelper.createSeason("Test_Parent_Page");
		var driver = testHelper.createDriver("Test_Parent_Page", "Test Parent Page");
		for (var team : java.util.List.of(red, blue)) {
			var matchday = testHelper.createMatchday(season, "MD " + team.getShortName(), team == red ? 1 : 2);
			var race = testHelper.createRace(matchday, testHelper.createMatch(matchday, team, testHelper.createTeam("Test Rival " + team.getShortName(), "V" + team.getShortName())));
			raceLineupRepository.save(new RaceLineup(race, driver, team));
			race.getResults().add(new RaceResult(race, driver, 1, 1, false));
			raceRepository.save(race);
		}

		// when / then
		mockMvc.perform(saveRequest(red).param("parentTeamId", "").param("loadedParentTeamId", parent.getId().toString()))
				.andExpect(status().isOk())
				.andExpect(model().attributeHasFieldErrors("teamForm", "parentTeamId"))
				.andExpect(content().string(containsString("Test_Parent_Page raced for T-BLU and T-RED")))
				.andExpect(model().attribute("team", org.hamcrest.Matchers.hasProperty("parentTeam",
						org.hamcrest.Matchers.hasProperty("id", org.hamcrest.Matchers.is(parent.getId())))));
	}

	private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder saveRequest(Team team) {
		return post("/admin/teams/save").param("id", team.getId().toString()).param("name", team.getName()).param("shortName", team.getShortName());
	}

	@Test
	void givenExistingTeam_whenGetTeamDetail_thenReturnsDetailView() throws Exception {
		// given
		var team = testHelper.created(teamRepository.save(new Team("Detail Racing", "DTL")));

		// when
		mockMvc.perform(get("/admin/teams/" + team.getId()))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/team-detail"))
				.andExpect(model().attributeExists("team", "seasons", "seasonDriverGroups", "seasonsWithoutDrivers"));
	}

	@Test
	void givenTeamWithSubTeamAndRaceLineup_whenGetTeamDetail_thenReturnsGroupedDrivers() throws Exception {
		// given
		var parent = testHelper.created(teamRepository.save(new Team("Grouped Racing", "GRP")));
		var sub = testHelper.created(teamRepository.save(new Team("Grouped Racing A", "GRP A", parent)));

		var season = seasonRepository.findByActiveTrue().orElseThrow();
		// bind matchday to the season's persisted REGULAR phase to satisfy FK_MATCHDAY_PHASE.
		var regularPhase = seasonPhaseRepository.findBySeasonIdAndPhaseType(season.getId(), PhaseType.REGULAR).orElseThrow();
		var matchday = testHelper.created(matchdayRepository.save(new Matchday(regularPhase, "GRP MD", 99)));
		var match = new Match();
		match.setMatchday(matchday);
		match.setHomeTeam(parent);
		match.setAwayTeam(sub);
		matchRepository.save(match);
		var race = new Race();
		race.setMatchday(matchday);
		race.setMatch(match);
		raceRepository.save(race);

		var d1 = testHelper.created(driverRepository.save(new Driver("grp_driver1", "GRP Driver 1")));
		var d2 = testHelper.created(driverRepository.save(new Driver("grp_driver2", "GRP Driver 2")));
		raceLineupRepository.save(new RaceLineup(race, d1, parent));
		raceLineupRepository.save(new RaceLineup(race, d2, sub));

		// when
		mockMvc.perform(get("/admin/teams/" + parent.getId()))
				// then
				.andExpect(status().isOk())
				.andExpect(model().attributeExists("seasonDriverGroups"))
				.andExpect(model().attribute("seasonDriverGroups",
						org.hamcrest.Matchers.hasSize(1)));
	}

	@Test
	void givenAFormerDriverOfAnOrganisation_whenGetTheTeamPages_thenOnlyHisChipIsMarked() throws Exception {
		// given
		var parent = testHelper.createTeam("Test Former Org", "Test_FOR");
		var sub = testHelper.createSubTeam("Test Former Sub", "Test_FOS", parent);
		var fixture = testHelper.createFullSeasonFixture("Test_FO");
		var former = testHelper.createDriver("Test_Former_Left", "Test Former Left");
		var current = testHelper.createDriver("Test_Former_Stays", "Test Former Stays");
		var registration = testHelper.createSeasonDriver(fixture.season(), former, parent);
		registration.setInRoster(false);
		seasonDriverRepository.save(registration);
		testHelper.createSeasonDriver(fixture.season(), current, parent);
		for (var driver : List.of(former, current)) testHelper.created(raceLineupRepository.save(new RaceLineup(fixture.race(), driver, sub)));

		// when / then
		for (var team : List.of(parent, sub)) {
			var page = Jsoup.parse(mockMvc.perform(get("/admin/teams/" + team.getId()))
					.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
			assertThat(page.select(".team-driver-group .chip").eachText()).as(team.getShortName())
					.containsExactly("Test_Former_Left No longer active", "Test_Former_Stays");
		}
	}

	@Test
	void givenTeamWithNoRaceLineup_whenGetTeamDetail_thenReturnsEmptyDriverGroups() throws Exception {
		// given
		var team = testHelper.created(teamRepository.save(new Team("Empty Racing", "EMP")));

		// when
		mockMvc.perform(get("/admin/teams/" + team.getId()))
				// then
				.andExpect(status().isOk())
				.andExpect(model().attribute("seasonDriverGroups",
						org.hamcrest.Matchers.hasSize(0)));
	}

	@Test
	void givenParentAndSubTeamWithLineups_whenGetParentDetail_thenIncludesSubTeamDrivers() throws Exception {
		// given
		var parent = testHelper.created(teamRepository.save(new Team("Parent Inc", "PIN")));
		var sub = testHelper.created(teamRepository.save(new Team("Parent Inc A", "PIN A", parent)));

		var season = seasonRepository.findByActiveTrue().orElseThrow();
		// bind matchday to the season's persisted REGULAR phase to satisfy FK_MATCHDAY_PHASE.
		var regularPhase = seasonPhaseRepository.findBySeasonIdAndPhaseType(season.getId(), PhaseType.REGULAR).orElseThrow();
		var matchday = testHelper.created(matchdayRepository.save(new Matchday(regularPhase, "PIN MD", 98)));
		var match = new Match();
		match.setMatchday(matchday);
		match.setHomeTeam(parent);
		match.setAwayTeam(sub);
		matchRepository.save(match);
		var race = new Race();
		race.setMatchday(matchday);
		race.setMatch(match);
		raceRepository.save(race);

		var d1 = testHelper.created(driverRepository.save(new Driver("pin_parent1", "Parent Driver")));
		var d2 = testHelper.created(driverRepository.save(new Driver("pin_sub1", "Sub Driver")));
		raceLineupRepository.save(new RaceLineup(race, d1, parent));
		raceLineupRepository.save(new RaceLineup(race, d2, sub));

		// when
		mockMvc.perform(get("/admin/teams/" + parent.getId()))
				// then
				.andExpect(status().isOk())
				.andExpect(content().string(org.hamcrest.Matchers.containsString("pin_parent1")))
				.andExpect(content().string(org.hamcrest.Matchers.containsString("pin_sub1")));
	}

	@Test
	void givenSubTeamWithOwnLineup_whenGetSubTeamDetail_thenShowsOnlyOwnDrivers() throws Exception {
		// given
		var parent = testHelper.created(teamRepository.save(new Team("Own Inc", "OWN")));
		var sub = testHelper.created(teamRepository.save(new Team("Own Inc A", "OWN A", parent)));

		var season = seasonRepository.findByActiveTrue().orElseThrow();
		// bind matchday to the season's persisted REGULAR phase to satisfy FK_MATCHDAY_PHASE.
		var regularPhase = seasonPhaseRepository.findBySeasonIdAndPhaseType(season.getId(), PhaseType.REGULAR).orElseThrow();
		var matchday = testHelper.created(matchdayRepository.save(new Matchday(regularPhase, "OWN MD", 97)));
		var match = new Match();
		match.setMatchday(matchday);
		match.setHomeTeam(parent);
		match.setAwayTeam(sub);
		matchRepository.save(match);
		var race = new Race();
		race.setMatchday(matchday);
		race.setMatch(match);
		raceRepository.save(race);

		var d1 = testHelper.created(driverRepository.save(new Driver("own_parent1", "Parent Only")));
		var d2 = testHelper.created(driverRepository.save(new Driver("own_sub1", "Sub Only")));
		raceLineupRepository.save(new RaceLineup(race, d1, parent));
		raceLineupRepository.save(new RaceLineup(race, d2, sub));

		// when
		mockMvc.perform(get("/admin/teams/" + sub.getId()))
				// then
				.andExpect(status().isOk())
				.andExpect(content().string(org.hamcrest.Matchers.containsString("own_sub1")))
				.andExpect(content().string(org.hamcrest.Matchers.not(
						org.hamcrest.Matchers.containsString("own_parent1"))));
	}

	@Test
	void whenGetNewTeamForm_thenReturnsTeamForm() throws Exception {
		// when
		mockMvc.perform(get("/admin/teams/new"))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/team-form"))
				.andExpect(model().attributeExists("teamForm"));
	}

	@Test
	void givenExistingTeam_whenGetEditForm_thenReturnsTeamForm() throws Exception {
		// given
		var team = testHelper.created(teamRepository.save(new Team("Edit Racing", "EDT")));

		// when
		mockMvc.perform(get("/admin/teams/" + team.getId() + "/edit"))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/team-form"))
				.andExpect(model().attributeExists("teamForm", "team"))
				.andExpect(content().string(containsString("entity-editor-actions")))
				.andExpect(content().string(containsString("for=\"teamLogo\"")))
				.andExpect(content().string(containsString("for=\"subShortName\"")));
	}

    @Test
    void givenEditedTeamWithBlankName_whenSave_thenEditorRetainsTeamAndShowsFieldError() throws Exception {
        var team = testHelper.created(teamRepository.save(new Team("Test Invalid Editor", "T-INV-EDITOR")));
        mockMvc.perform(post("/admin/teams/save").param("id", team.getId().toString())
                        .param("name", "").param("shortName", team.getShortName()))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrors("teamForm", "name"))
                .andExpect(model().attributeExists("team"))
                .andExpect(content().string(containsString("id=\"name-error\"")));
    }

	@Test
	void givenExistingTeam_whenSaveUpdatedTeam_thenRedirectsAndUpdates() throws Exception {
		// given
		var team = testHelper.created(teamRepository.save(new Team("Original Racing", "ORI")));

		// when
		mockMvc.perform(post("/admin/teams/save")
						.param("id", team.getId().toString())
						.param("name", "Updated Racing")
						.param("shortName", "UPD"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/teams"));

		// then
		var updated = teamRepository.findById(team.getId()).orElseThrow();
		assertEquals("Updated Racing", updated.getName());
		assertEquals("UPD", updated.getShortName());
	}

	@Test
	void givenParentTeam_whenAddSubTeam_thenRedirectsWithSuccess() throws Exception {
		// given
		var parent = testHelper.created(teamRepository.save(new Team("Parent Sub Racing", "PSR")));

		// when
		mockMvc.perform(post("/admin/teams/" + parent.getId() + "/add-sub-team")
						.param("subName", "Sub Racing A")
						.param("subShortName", "PSR A"))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/teams/" + parent.getId() + "/edit"))
				.andExpect(flash().attributeExists("successMessage"));
	}

	@Test
	void givenParentTeam_whenAddSubTeamWithBlankName_thenRedirectsWithError() throws Exception {
		// given
		var parent = testHelper.created(teamRepository.save(new Team("Blank Sub Parent", "BSP")));

		// when
		mockMvc.perform(post("/admin/teams/" + parent.getId() + "/add-sub-team")
						.param("subName", "")
						.param("subShortName", ""))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attributeExists("errorMessage"));
	}

	@Test
	void givenParentWithSubTeam_whenRemoveSubTeam_thenRedirectsAndDeletes() throws Exception {
		// given
		var parent = testHelper.created(teamRepository.save(new Team("Remove Sub Parent", "RSP")));
		var sub = testHelper.created(teamRepository.save(new Team("Remove Sub A", "RSP A", parent)));

		// when
		mockMvc.perform(post("/admin/teams/" + parent.getId() + "/remove-sub-team")
						.param("subTeamId", sub.getId().toString()))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/teams/" + parent.getId() + "/edit"))
				.andExpect(flash().attributeExists("successMessage"));

		// then
		assertFalse(teamRepository.findById(sub.getId()).isPresent());
	}

	@Test
	void givenExistingTeam_whenDeleteTeam_thenRedirectsAndRemoves() throws Exception {
		// given
		var team = testHelper.created(teamRepository.save(new Team("Delete Racing", "DLR")));

		// when
		mockMvc.perform(post("/admin/teams/" + team.getId() + "/delete"))
				.andExpect(status().is3xxRedirection());

		// then
		assertFalse(teamRepository.findById(team.getId()).isPresent());
	}

	@Test
	void givenRejectedLogo_whenUploading_thenRedirectsWithReason() throws Exception {
		// given
		var team = testHelper.created(teamRepository.save(new Team("Test Logo Rejected", "T-LGR")));

		try {
			// when / then
			mockMvc.perform(multipart("/admin/teams/" + team.getId() + "/logo").file(new MockMultipartFile("logo", "big.png",
							"image/png", new byte[10 * 1024 * 1024 + 1])))
					.andExpect(redirectedUrl("/admin/teams/" + team.getId() + "/edit"))
					.andExpect(flash().attribute("errorMessage", "File too large (max 10 MB)"));
			mockMvc.perform(multipart("/admin/teams/" + team.getId() + "/logo").file(new MockMultipartFile("logo", "logo.svg",
							"image/svg+xml", new byte[]{1})))
					.andExpect(flash().attributeExists("errorMessage"));
		} finally {
			teamRepository.deleteById(team.getId());
		}
	}

	@Test
	void givenAvifLogo_whenUploading_thenItIsServedAsAvif() throws Exception {
		// given
		var team = testHelper.created(teamRepository.save(new Team("Test Logo Avif", "T-LGA")));
		byte[] avif = TestImages.fixture("alpha.avif");

		try {
			// when
			mockMvc.perform(multipart("/admin/teams/" + team.getId() + "/logo")
							.file(new MockMultipartFile("logo", "logo.avif", "application/octet-stream", avif)))
					.andExpect(flash().attributeExists("successMessage"));

			// then
			String logoUrl = teamRepository.findById(team.getId()).orElseThrow().getLogoUrl();
			mockMvc.perform(get(logoUrl))
					.andExpect(status().isOk())
					.andExpect(content().contentType("image/avif"))
					.andExpect(content().bytes(avif));
		} finally {
			fileStorageService.delete(teamRepository.findById(team.getId()).orElseThrow().getLogoUrl());
			teamRepository.deleteById(team.getId());
		}
	}

	@Test
	void givenSubTeamInSeason_whenRemoveSubTeam_thenRedirectsWithErrorAndKeepsIt() throws Exception {
		// given
		var parent = testHelper.created(teamRepository.save(new Team("Test Sub Used Parent", "T-SUP")));
		var sub = testHelper.created(teamRepository.save(new Team("Test Sub Used A", "T-SUP A", parent)));
		var season = testHelper.createSeason("Test Season Sub Used");
		var place = seasonTeamRepository.saveAndFlush(new org.ctc.domain.model.SeasonTeam(season, sub));

		try {
			// when / then
			mockMvc.perform(post("/admin/teams/" + parent.getId() + "/remove-sub-team").param("subTeamId", sub.getId().toString()))
					.andExpect(redirectedUrl("/admin/teams/" + parent.getId() + "/edit"))
					.andExpect(flash().attribute("errorMessage",
							"Cannot delete team 'T-SUP A' because it is still referenced by other entities."));
			assertTrue(teamRepository.findById(sub.getId()).isPresent());
		} finally {
			seasonTeamRepository.deleteById(place.getId());
			testHelper.deleteSeasonCascade(season);
			teamRepository.deleteById(sub.getId());
			teamRepository.deleteById(parent.getId());
		}
	}

	@Test
	void givenTeamOfAnotherParent_whenRemoveSubTeam_thenRedirectsWithErrorAndKeepsIt() throws Exception {
		// given
		var parent = testHelper.created(teamRepository.save(new Team("Test Sub Foreign Parent", "T-SFP")));
		var stranger = testHelper.created(teamRepository.save(new Team("Test Sub Stranger", "T-SFS")));

		try {
			// when / then
			mockMvc.perform(post("/admin/teams/" + parent.getId() + "/remove-sub-team").param("subTeamId", stranger.getId().toString()))
					.andExpect(flash().attribute("errorMessage", "The team is not a sub-team of this team"));
			assertTrue(teamRepository.findById(stranger.getId()).isPresent());
		} finally {
			teamRepository.deleteById(stranger.getId());
			teamRepository.deleteById(parent.getId());
		}
	}
}
