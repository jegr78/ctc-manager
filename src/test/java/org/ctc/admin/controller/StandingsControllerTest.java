package org.ctc.admin.controller;

import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.admin.service.StandingsGraphicService;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.*;
import org.ctc.domain.service.SeasonPhaseService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
class StandingsControllerTest {

	@Autowired
	private MockMvc mockMvc;
	@Autowired
	private SeasonRepository seasonRepository;
	@Autowired
	private TeamRepository teamRepository;
	@Autowired
	private TestHelper testHelper;
	@Autowired
	private MatchdayRepository matchdayRepository;
	@Autowired
	private MatchRepository matchRepository;
	@Autowired
	private SeasonPhaseRepository seasonPhaseRepository;
	@Autowired
	private SeasonPhaseService seasonPhaseService;
	@Autowired
	private PhaseTeamRepository phaseTeamRepository;
	@MockitoBean
	private StandingsGraphicService standingsGraphicService;

	private Season activeSeason;
	private Season inactiveSeason;

	@BeforeEach
	void setUp() {
		seasonRepository.findByActiveTrue().ifPresent(s -> {
			s.setActive(false);
			seasonRepository.save(s);
		});

		activeSeason = testHelper.createSeason("Standings Active " + UUID.randomUUID().toString().substring(0, 8));
		activeSeason.setActive(true);
		activeSeason = seasonRepository.save(activeSeason);

		inactiveSeason = testHelper.createSeason("Standings Inactive " + UUID.randomUUID().toString().substring(0, 8));
		inactiveSeason.setActive(false);
		inactiveSeason = seasonRepository.save(inactiveSeason);

		var teamA = teamRepository.save(new Team("Alpha Racing", "ALP"));
		var teamB = teamRepository.save(new Team("Bravo Racing", "BRV"));
		activeSeason.addTeam(teamA);
		activeSeason.addTeam(teamB);
		seasonRepository.save(activeSeason);
	}

	@Test
	void givenActiveSeason_whenGetStandings_thenReturnsActiveSeasonStandings() throws Exception {
		// when
		mockMvc.perform(get("/admin/standings"))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/standings"))
				.andExpect(model().attributeExists("seasons", "standings", "driverRanking", "selectedSeason"))
				.andExpect(model().attribute("selectedSeason", hasProperty("id", is(activeSeason.getId()))));
	}

	@Test
	void givenSpecificSeasonId_whenGetStandings_thenReturnsSpecificSeasonStandings() throws Exception {
		// when
		mockMvc.perform(get("/admin/standings").param("seasonId", inactiveSeason.getId().toString()))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/standings"))
				.andExpect(model().attributeExists("seasons", "standings", "driverRanking"))
				.andExpect(model().attribute("selectedSeason", hasProperty("id", is(inactiveSeason.getId()))))
				.andExpect(model().attribute("selectedSeasonId", inactiveSeason.getId().toString()));
	}

	@Test
	void whenGetAlltimeStandings_thenReturnsAlltimeView() throws Exception {
		// given - create a matchday and match with scores for activeSeason
		var matchday = org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(activeSeason, "Spieltag 1", 1);
		matchday = matchdayRepository.save(matchday);
		var teamA = activeSeason.getSeasonTeams().stream()
				.map(SeasonTeam::getTeam).findFirst().orElseThrow();
		var teamB = activeSeason.getSeasonTeams().stream()
				.map(SeasonTeam::getTeam).skip(1).findFirst().orElseThrow();
		var match = new Match(matchday, teamA, teamB);
		match.setHomeScore(70);
		match.setAwayScore(46);
		matchRepository.save(match);

		// when
		mockMvc.perform(get("/admin/standings").param("seasonId", "alltime"))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/standings"))
				.andExpect(model().attributeExists("seasons", "standings", "driverRanking"))
				.andExpect(model().attribute("isAlltime", true))
				.andExpect(model().attribute("selectedSeasonId", "alltime"))
				.andExpect(model().attributeDoesNotExist("selectedSeason"))
				.andExpect(model().attribute("standings", hasSize(greaterThan(0))));
	}

	@Test
	void givenNoActiveSeasonAndNoParam_whenGetStandings_thenReturnsSelectSeasonState() throws Exception {
		// given
		activeSeason.setActive(false);
		seasonRepository.save(activeSeason);

		// when
		mockMvc.perform(get("/admin/standings"))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/standings"))
				.andExpect(model().attributeExists("seasons"))
				.andExpect(model().attribute("isAlltime", false))
				.andExpect(model().attributeDoesNotExist("standings", "driverRanking", "selectedSeason"));
	}

	@Test
	void givenSwissSeason_whenGetStandingsForSeason_thenReturnsSwissSeasonStandings() throws Exception {
		// given
		var swissSeason = testHelper.createSeason("Swiss Season " + UUID.randomUUID().toString().substring(0, 8));
		swissSeason = seasonRepository.save(swissSeason);

		// when
		mockMvc.perform(get("/admin/standings").param("seasonId", swissSeason.getId().toString()))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/standings"))
				.andExpect(model().attributeExists("seasons", "standings", "driverRanking"))
				// Season no longer carries `format`; the controller should still
				// resolve the season by id. Validate selectedSeason is the requested season.
				.andExpect(model().attribute("selectedSeason", hasProperty("id", is(swissSeason.getId()))));
	}

	@Test
	void givenMultipleSeasons_whenGetStandings_thenAlwaysPopulatesSeasonsListWithAllSeasons() throws Exception {
		// when
		mockMvc.perform(get("/admin/standings"))
				// then
				.andExpect(status().isOk())
				.andExpect(model().attribute("seasons", hasSize(greaterThanOrEqualTo(2))));
	}


	@Test
	void givenLegacySeasonParam_whenGetStandings_thenResolvesToRegularPhase() throws Exception {
		// given
		var season = testHelper.createSeason("T-Phase60-LegacyURL");

		// when: legacy ?seasonId= param
		mockMvc.perform(get("/admin/standings").param("seasonId", season.getId().toString()))
				// then: Phase 60 implementation must add "phase" to model (D-12 bridge)
				.andExpect(status().isOk())
				.andExpect(view().name("admin/standings"))
				.andExpect(model().attributeExists("phase"));
	}

	@Test
	void givenGroupsPhase_whenGetStandingsWithoutGroup_thenCombinedViewWithGroupColumn() throws Exception {
		// given: GROUPS-layout REGULAR phase with 2 groups
		var season = testHelper.createSeason("T-Phase60-CombinedView");
		var regular = seasonPhaseRepository.findBySeasonIdAndPhaseType(season.getId(), PhaseType.REGULAR).orElseThrow();
		regular.setLayout(PhaseLayout.GROUPS);
		var groupA = seasonPhaseService.createGroup(regular.getId(), "T-Phase60-Group-A", 0);
		var groupB = seasonPhaseService.createGroup(regular.getId(), "T-Phase60-Group-B", 1);

		// when: ?phase=X without &group= → combined view
		mockMvc.perform(get("/admin/standings").param("phase", regular.getId().toString()))
				// then: Phase 60 implementation must add these model attrs (D-30, D-31)
				.andExpect(status().isOk())
				.andExpect(model().attribute("combinedView", true))
				.andExpect(model().attribute("showGroupColumn", true));
	}

	@Test
	void givenSwissPerGroup_whenGetStandings_thenShowBuchholzTrue() throws Exception {
		// given: GROUPS+SWISS phase with a specific group
		var season = testHelper.createSeason("T-Phase60-SwissGroup");
		var regular = seasonPhaseRepository.findBySeasonIdAndPhaseType(season.getId(), PhaseType.REGULAR).orElseThrow();
		regular.setLayout(PhaseLayout.GROUPS);
		// format lives on the phase only.
		regular.setFormat(SeasonFormat.SWISS);
		seasonPhaseRepository.save(regular);
		var group = seasonPhaseService.createGroup(regular.getId(), "T-Phase60-Swiss-Group-A", 0);

		// when: ?phase=X&group=Y → Buchholz mode
		mockMvc.perform(get("/admin/standings")
						.param("phase", regular.getId().toString())
						.param("group", group.getId().toString()))
				// then: Phase 60 implementation must set showBuchholz=true for SWISS
				.andExpect(status().isOk())
				.andExpect(model().attribute("showBuchholz", true));
	}

	@Test
	void givenPlayedRegularPhase_whenGetStandings_thenTheStandingsKitAppears() throws Exception {
		// given
		var fixture = testHelper.createFullSeasonFixture("StSocial");
		fixture.match().setHomeScore(52);
		fixture.match().setAwayScore(38);
		matchRepository.save(fixture.match());
		var phase = fixture.matchday().getPhase();
		phaseTeamRepository.save(new PhaseTeam(phase, fixture.homeTeam()));
		phaseTeamRepository.save(new PhaseTeam(phase, fixture.awayTeam()));

		// when
		mockMvc.perform(get("/admin/standings").param("phase", phase.getId().toString()))
				// then
				.andExpect(status().isOk())
				.andExpect(content().string(containsString("Social media: Standings")))
				.andExpect(content().string(containsString(
						"data-src=\"/admin/standings/" + phase.getId() + "/social/standings.png?format=portrait\"")))
				.andExpect(content().string(containsString("1. StSocial_HOM 3")));
	}

	@Test
	void whenStandingsPortraitsDownloaded_thenTwoPagesComeAsAZip() throws Exception {
		// given
		var phase = testHelper.createFullSeasonFixture("StSocZip").matchday().getPhase();
		org.mockito.Mockito.when(standingsGraphicService.generateStandingsPortraits(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
				.thenReturn(java.util.List.of(new byte[] {1}, new byte[] {2}));

		// when / then
		mockMvc.perform(post("/admin/standings/" + phase.getId() + "/download-social").param("format", "portrait"))
				.andExpect(status().isOk())
				.andExpect(content().contentType("application/zip"))
				.andExpect(header().string("Content-Disposition", endsWith("standings-4x5.zip\"")));
	}

	@Test
	void whenStandingsLandscapePreviewed_thenItIsRenderedUncached() throws Exception {
		// given
		var phase = testHelper.createFullSeasonFixture("StSocPrev").matchday().getPhase();
		org.mockito.Mockito.when(standingsGraphicService.generateCombinedStandings(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
				.thenReturn(new byte[] {3});

		// when / then
		mockMvc.perform(get("/admin/standings/" + phase.getId() + "/social/standings.png").param("format", "landscape"))
				.andExpect(status().isOk())
				.andExpect(header().string("Cache-Control", "no-store"))
				.andExpect(content().bytes(new byte[] {3}));
	}

	@Test
	void givenUnknownPhase_whenStandingsDownloaded_thenServerErrorWithoutFile() throws Exception {
		// when / then
		mockMvc.perform(post("/admin/standings/" + UUID.randomUUID() + "/download-social").param("format", "landscape"))
				.andExpect(status().isInternalServerError());
	}
}
