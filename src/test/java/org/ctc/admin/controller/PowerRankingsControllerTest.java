package org.ctc.admin.controller;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipInputStream;
import org.ctc.TestHelper;
import org.ctc.admin.service.BroadcastGraphicStore;
import org.ctc.admin.service.PowerRankingsGraphicService;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.PowerRankingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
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

	@Autowired
	private PowerRankingService powerRankings;
	@Autowired
	private BroadcastGraphicStore store;

	private static final String PATH = "/admin/tools/power-rankings";
	private Season season;
	private Matchday matchday;
	private Team teamA;
	private Team teamB;

	@BeforeEach
	void setUp() {
		season = testHelper.createSeason("PR Test Season", 2097, 7);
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
		stA.setRating(90);
		seasonTeamRepository.save(stA);
		var stB = seasonTeamRepository.findBySeasonIdAndTeamId(season.getId(), teamB.getId()).orElseThrow();
		stB.setRating(80);
		seasonTeamRepository.save(stB);
		matchday = testHelper.createMatchdayInRegularPhase(season, "MD-PR", 0);
	}

	@Test
	void givenSeason_whenGetPowerRankings_thenStandsAndTeamsAreShown() throws Exception {
		// when / then
		mockMvc.perform(get(PATH).param("seasonId", season.getId().toString()))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/power-rankings"))
				.andExpect(content().string(containsString("Pre Season")))
				.andExpect(content().string(containsString("MD-PR")))
				.andExpect(content().string(containsString("2 teams, best first.")));
	}

	@Test
	void givenLinkWithYearAndNumber_whenGetPowerRankings_thenTheSeasonOpens() throws Exception {
		// when / then
		mockMvc.perform(get(PATH).param("year", "2097").param("number", "7"))
				.andExpect(status().isOk())
				.andExpect(content().string(containsString("PR Alpha Racing")));
	}

	@Test
	void givenUnknownSeason_whenGetPowerRankings_thenTheChoiceIsOffered() throws Exception {
		// when / then
		mockMvc.perform(get(PATH).param("seasonId", UUID.randomUUID().toString()))
				.andExpect(status().isOk())
				.andExpect(model().attributeDoesNotExist("ranking"))
				.andExpect(content().string(containsString("Choose a season to start")));
	}

	@Test
	void givenAnotherOrder_whenSaved_thenItIsStoredAndTheOldBroadcastGraphicIsGone() throws Exception {
		// given
		store.storePowerRankings(matchday.getId(), new byte[] {1});

		// when
		mockMvc.perform(order(PATH + "/save"))
				.andExpect(redirectedUrl(PATH + "?seasonId=" + season.getId() + "&stand=" + matchday.getId()))
				.andExpect(flash().attribute("successMessage", "Power rankings saved"));

		// then
		assertThat(powerRankings.view(season.getId(), matchday.getId()).teams())
				.extracting(ranked -> ranked.seasonTeam().getTeam().getShortName()).containsExactly("PR-BET", "PR-ALF");
		assertThat(store.powerRankings(matchday.getId())).isEmpty();
	}

	@Test
	void givenRatings_whenSaved_thenEachTeamGetsItsOwn() throws Exception {
		// when
		mockMvc.perform(order(PATH + "/save").param("ratings", "77", "")).andExpect(flash().attributeExists("successMessage"));

		// then
		assertThat(powerRankings.view(season.getId(), matchday.getId()).teams())
				.extracting(PowerRankingService.RankedTeam::rating).containsExactly(77, null);
	}

	@Test
	void givenInvalidRating_whenSaved_thenTheReasonIsShown() throws Exception {
		// when / then
		mockMvc.perform(order(PATH + "/save").param("ratings", "7.5", "1"))
				.andExpect(flash().attribute("errorMessage", "A rating must be a whole number"));
	}

	@Test
	void givenTooLongSubtitle_whenSaved_thenTheReasonIsShown() throws Exception {
		// when / then
		mockMvc.perform(order(PATH + "/save").param("subtitle", "x".repeat(121)))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attribute("errorMessage", containsString("120")));
	}

	@Test
	void givenOrder_whenDownloaded_thenItIsStoredToo() throws Exception {
		// given
		when(powerRankingsGraphicService.generateRankings(any())).thenReturn(new byte[] {3});

		// when
		mockMvc.perform(order(PATH + "/download"))
				.andExpect(status().isOk()).andExpect(content().bytes(new byte[] {3}));

		// then
		assertThat(powerRankings.view(season.getId(), matchday.getId()).saved()).isTrue();
		assertThat(store.powerRankings(matchday.getId())).isPresent();
		store.deletePowerRankings(matchday.getId());
	}

	@Test
	void givenRenderingFails_whenDownloaded_thenReturns500() throws Exception {
		// given
		when(powerRankingsGraphicService.generateRankings(any())).thenThrow(new RuntimeException("Playwright failure"));

		// when / then
		mockMvc.perform(order(PATH + "/download")).andExpect(status().isInternalServerError());
	}

	@Test
	void givenIncompleteOrder_whenRequestingSocialPreview_thenRejectItAsBadRequest() throws Exception {
		// when / then
		mockMvc.perform(get(PATH + "/social/preview.png").param("seasonId", "").param("format", "portrait"))
				.andExpect(status().isBadRequest());
		mockMvc.perform(get(PATH + "/social/preview.png").param("seasonId", season.getId().toString())
						.param("stand", matchday.getId().toString()).param("format", "portrait"))
				.andExpect(status().isBadRequest());
	}

	@Test
	void givenOrder_whenPreparingSocialMedia_thenTextsAndLinksFollowIt() throws Exception {
		// when / then
		mockMvc.perform(order(PATH + "/social").param("subtitle", "Week 3"))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/power-rankings-social"))
				.andExpect(content().string(containsString("Power Rankings 2097 · Week 3: 1. PR-BET, 2. PR-ALF")))
				.andExpect(content().string(containsString(
						"teamIds=" + teamB.getId() + "&amp;teamIds=" + teamA.getId() + "&amp;format=portrait")));
	}

	@Test
	void whenSocialPortraitsDownloadedForTwoPages_thenTheyComeAsANumberedZip() throws Exception {
		// given
		when(powerRankingsGraphicService.generateRankingsPortraits(any())).thenReturn(List.of(new byte[] {1}, new byte[] {2}));

		// when
		var response = mockMvc.perform(order(PATH + "/social/download").param("format", "portrait"))
				.andExpect(status().isOk())
				.andExpect(header().string("Content-Disposition", "attachment; filename=\"power-rankings-2097-7-md-pr-4x5.zip\""))
				.andReturn().getResponse().getContentAsByteArray();

		// then
		var names = new ArrayList<String>();
		try (var zip = new ZipInputStream(new ByteArrayInputStream(response))) {
			for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) names.add(entry.getName());
		}
		assertThat(names).containsExactly("power-rankings-2097-7-md-pr-4x5-1.png", "power-rankings-2097-7-md-pr-4x5-2.png");
	}

	@Test
	void whenSocialLandscapePreviewed_thenItIsRenderedUncachedWithoutSavingOrBroadcastCopy() throws Exception {
		// given
		when(powerRankingsGraphicService.generateRankings(any())).thenReturn(new byte[] {3});

		// when
		mockMvc.perform(get(PATH + "/social/preview.png").param("seasonId", season.getId().toString())
						.param("stand", matchday.getId().toString()).param("teamIds", teamA.getId().toString()).param("format", "landscape"))
				.andExpect(status().isOk())
				.andExpect(header().string("Cache-Control", "no-store"))
				.andExpect(content().bytes(new byte[] {3}));

		// then
		assertThat(powerRankings.view(season.getId(), matchday.getId()).saved()).isFalse();
		assertThat(store.powerRankings(matchday.getId())).isEmpty();
	}

	@Test
	void givenUnknownFormat_whenSocialDownloadRequested_thenBadRequest() throws Exception {
		// when / then
		mockMvc.perform(order(PATH + "/social/download").param("format", "square")).andExpect(status().isBadRequest());
	}

	private MockHttpServletRequestBuilder order(String path) {
		return post(path).param("seasonId", season.getId().toString()).param("stand", matchday.getId().toString())
				.param("teamIds", teamB.getId().toString(), teamA.getId().toString());
	}
}
