package org.ctc.admin.controller;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipInputStream;
import org.ctc.TestHelper;
import org.ctc.admin.dto.RankedTeamData;
import org.ctc.admin.service.PowerRankingsGraphicService;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.repository.TeamRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
class PowerRankingsControllerTest {

	@Autowired
	private MockMvc mockMvc;
	@Autowired
	private SeasonRepository seasonRepository;
	@Autowired
	private SeasonTeamRepository seasonTeamRepository;
	@Autowired
	private TeamRepository teamRepository;
	@Autowired
	private TestHelper testHelper;

	@MockitoBean
	private PowerRankingsGraphicService powerRankingsGraphicService;

	private Season season;
	private Team teamA;
	private Team teamB;

	@BeforeEach
	void setUp() {
		season = testHelper.createSeason("PR Test Season", 2026, 7);
		teamA = teamRepository.save(new Team("PR Alpha Racing", "PR-ALF"));
		teamA.setPrimaryColor("#FF0000");
		teamA = teamRepository.save(teamA);
		teamB = teamRepository.save(new Team("PR Beta Racing", "PR-BET"));
		teamB.setPrimaryColor("#0000FF");
		teamB = teamRepository.save(teamB);

		season.addTeam(teamA);
		season.addTeam(teamB);
		season = seasonRepository.save(season);

		// Set ratings
		var stA = seasonTeamRepository.findBySeasonIdAndTeamId(season.getId(), teamA.getId()).orElseThrow();
		stA.setRating(1500);
		seasonTeamRepository.save(stA);
		var stB = seasonTeamRepository.findBySeasonIdAndTeamId(season.getId(), teamB.getId()).orElseThrow();
		stB.setRating(1400);
		seasonTeamRepository.save(stB);
	}

	@Test
	void whenGetPowerRankings_thenReturnsPageWithSeasonGroups() throws Exception {
		mockMvc.perform(get("/admin/tools/power-rankings"))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/power-rankings"))
				.andExpect(model().attributeExists("seasonGroups"));
	}

	@Test
	void givenSeasonSelected_whenGetPowerRankings_thenReturnsTeams() throws Exception {
		// given — stub loadTeamsForSeasonGroup since service is mocked
		var entry1 = new RankedTeamData(teamA.getId(), "PR Alpha Racing", "PR-ALF", null, "#FF0000", 1500);
		var entry2 = new RankedTeamData(teamB.getId(), "PR Beta Racing", "PR-BET", null, "#0000FF", 1400);
		when(powerRankingsGraphicService.loadTeamsForSeasonGroup(2026, 7)).thenReturn(List.of(entry1, entry2));

		mockMvc.perform(get("/admin/tools/power-rankings")
						.param("year", "2026")
						.param("number", "7"))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/power-rankings"))
				.andExpect(model().attributeExists("teams"))
				.andExpect(model().attribute("teams", hasSize(2)))
				.andExpect(model().attribute("selectedYear", 2026))
				.andExpect(model().attribute("selectedNumber", 7));
	}

	@Test
	void givenNonExistentSeason_whenGetPowerRankings_thenReturnsEmptyTeams() throws Exception {
		// given — stub loadTeamsForSeasonGroup to return empty list
		when(powerRankingsGraphicService.loadTeamsForSeasonGroup(2099, 99)).thenReturn(List.of());

		mockMvc.perform(get("/admin/tools/power-rankings")
						.param("year", "2099")
						.param("number", "99"))
				.andExpect(status().isOk())
				.andExpect(model().attribute("teams", empty()));
	}

	@Test
	void givenRuntimeException_whenDownloadRankingGraphic_thenReturns500() throws Exception {
		// given
		when(powerRankingsGraphicService.generateRankings(anyInt(), anyInt(), anyString(), any()))
				.thenThrow(new RuntimeException("Playwright failure"));

		// when
		mockMvc.perform(post("/admin/tools/power-rankings/download")
						.param("year", "2026")
						.param("number", "7")
						.param("subtitle", "Test")
						.param("teamIds", UUID.randomUUID().toString()))
				// then
				.andExpect(status().isInternalServerError());
	}

	@Test
	void givenIncompleteOrder_whenRequestingSocialPreview_thenRejectItAsBadRequest() throws Exception {
		// when / then
		mockMvc.perform(get("/admin/tools/power-rankings/social/preview.png").param("year", "").param("format", "portrait"))
				.andExpect(status().isBadRequest());
		mockMvc.perform(get("/admin/tools/power-rankings/social/preview.png")
						.param("year", "2026").param("number", "7").param("format", "portrait"))
				.andExpect(status().isBadRequest());
	}

	@Test
	void givenSubmittedOrder_whenPreparingSocialMedia_thenTextsAndLinksFollowIt() throws Exception {
		// when / then
		mockMvc.perform(post("/admin/tools/power-rankings/social")
						.param("year", "2026").param("number", "7").param("subtitle", "Week 3")
						.param("teamIds", teamB.getId().toString(), teamA.getId().toString()))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/power-rankings-social"))
				.andExpect(content().string(containsString("Power Rankings 2026 · Week 3: 1. PR-BET, 2. PR-ALF")))
				.andExpect(content().string(containsString(
						"teamIds=" + teamB.getId() + "&amp;teamIds=" + teamA.getId() + "&amp;format=portrait")));
	}

	@Test
	void whenSocialPortraitsDownloadedForTwoPages_thenTheyComeAsANumberedZip() throws Exception {
		// given
		when(powerRankingsGraphicService.generateRankingsPortraits(2026, 7, "", List.of(teamA.getId())))
				.thenReturn(List.of(new byte[] {1}, new byte[] {2}));

		// when
		var response = mockMvc.perform(post("/admin/tools/power-rankings/social/download")
						.param("year", "2026").param("number", "7").param("teamIds", teamA.getId().toString())
						.param("format", "portrait"))
				.andExpect(status().isOk())
				.andExpect(header().string("Content-Disposition", "attachment; filename=\"power-rankings-2026-7-4x5.zip\""))
				.andReturn().getResponse().getContentAsByteArray();

		// then
		var names = new ArrayList<String>();
		try (var zip = new ZipInputStream(new ByteArrayInputStream(response))) {
			for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) names.add(entry.getName());
		}
		assertThat(names).containsExactly("power-rankings-2026-7-4x5-1.png", "power-rankings-2026-7-4x5-2.png");
	}

	@Test
	void whenSocialLandscapePreviewed_thenItIsRenderedUncachedWithoutBroadcastCopy() throws Exception {
		// given
		when(powerRankingsGraphicService.generateRankings(2026, 7, "", List.of(teamA.getId()))).thenReturn(new byte[] {3});

		// when / then
		mockMvc.perform(get("/admin/tools/power-rankings/social/preview.png")
						.param("year", "2026").param("number", "7").param("teamIds", teamA.getId().toString())
						.param("format", "landscape"))
				.andExpect(status().isOk())
				.andExpect(header().string("Cache-Control", "no-store"))
				.andExpect(content().bytes(new byte[] {3}));
	}

	@Test
	void givenUnknownFormat_whenSocialDownloadRequested_thenBadRequest() throws Exception {
		// when / then
		mockMvc.perform(post("/admin/tools/power-rankings/social/download")
						.param("year", "2026").param("number", "7").param("teamIds", teamA.getId().toString())
						.param("format", "square"))
				.andExpect(status().isBadRequest());
	}
}
