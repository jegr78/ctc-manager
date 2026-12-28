package org.ctc.admin.controller.integration;

import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonFormat;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.SeasonPhaseRepository;
import org.ctc.domain.service.SeasonPhaseService;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
@Tag("integration")
class MatchdayGeneratorLinkIT {

	@Autowired MockMvc mockMvc;
	@Autowired TestHelper helper;
	@Autowired SeasonPhaseRepository phases;
	@Autowired SeasonPhaseService phaseService;
	@Autowired MatchdayRepository matchdays;
	@Autowired EntityManager entityManager;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private Season season;
	private SeasonPhase regular;

	@BeforeEach
	void createSeasonWithARegularPhase() {
		season = helper.createSeason("Test_Generator_" + id);
		regular = phases.findBySeasonIdAndPhaseType(season.getId(), PhaseType.REGULAR).orElseThrow();
	}

	@Test
	void givenLeagueWithoutMatchdays_whenTheLinkIsFollowed_thenTheScheduleIsCreatedAndTheLinkIsGone() throws Exception {
		// given
		addTeams(4, null);

		// when
		var tab = phaseTab();
		var link = tab.select("[data-testid=generate-matchdays]");

		// then
		assertThat(link.eachText()).containsExactly("Generate matchdays");
		assertThat(tab.select("#matchdays").text()).contains("The generator creates a round robin: one matchday per round with its matches and races.");

		// when
		var form = page(link.attr("href")).select("form#matchday-generator-form");
		mockMvc.perform(post(form.attr("action")).param("numberOfRounds", form.select("#numberOfRounds").val()))
				.andExpect(redirectedUrl("/admin/seasons/" + season.getId()));
		entityManager.flush();
		entityManager.clear();

		// then
		assertThat(matchdays.findByPhaseIdOrderBySortIndexAsc(regular.getId())).hasSize(3);
		assertThat(phaseTab().select("[data-testid=generate-matchdays]")).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = {"swiss", "one team", "matchday"})
	void givenPhaseTheGeneratorRefuses_whenOpened_thenNoLinkIsShown(String obstacle) throws Exception {
		// given
		addTeams(obstacle.equals("one team") ? 1 : 4, null);
		if (obstacle.equals("swiss")) regular.setFormat(SeasonFormat.SWISS);
		if (obstacle.equals("matchday")) helper.createMatchday(season, "Test MD", 1);
		phases.saveAndFlush(regular);

		// when / then
		assertThat(phaseTab().select("[data-testid=generate-matchdays]")).as(obstacle).isEmpty();
	}

	@Test
	void givenPlacementPhase_whenOpened_thenNoLinkLeadsToTheRegularOne() throws Exception {
		// given
		addTeams(4, null);
		var placement = new SeasonPhase(season, PhaseType.PLACEMENT, PhaseLayout.LEAGUE, 5);
		placement = phases.saveAndFlush(placement);

		// when / then
		assertThat(page("/admin/seasons/" + season.getId() + "/phases/" + placement.getId())
				.select("[data-testid=generate-matchdays]")).isEmpty();
	}

	@Test
	void givenOneScheduledAndOneOpenGroup_whenTheLinkIsFollowed_thenTheOpenGroupIsChosen() throws Exception {
		// given
		regular.setLayout(PhaseLayout.GROUPS);
		phases.saveAndFlush(regular);
		var north = phaseService.createGroup(regular.getId(), "Test North", 0);
		var south = phaseService.createGroup(regular.getId(), "Test South", 1);
		addTeams(2, north);
		addTeams(4, south);
		mockMvc.perform(post("/admin/seasons/" + season.getId() + "/generate").param("groupId", north.getId().toString())
				.param("numberOfRounds", "1")).andExpect(status().is3xxRedirection());
		entityManager.flush();
		entityManager.clear();

		// when
		var combined = phaseTab().select("[data-testid=generate-matchdays]");
		var scheduled = groupTab(north).select("[data-testid=generate-matchdays]");
		var open = groupTab(south).select("[data-testid=generate-matchdays]");

		// then
		assertThat(scheduled).as("a scheduled group").isEmpty();
		assertThat(open).as("an open group").hasSize(1);
		var form = page(combined.attr("href"));
		assertThat(form.select("#groupId option[selected]").val()).isEqualTo(south.getId().toString());
		assertThat(form.select("#numberOfRounds").val()).isEqualTo("3");
	}

	@Test
	void givenOtherMatchdayWithSortOrder1_whenAGroupIsGenerated_thenNoSortOrderIsUsedTwice() throws Exception {
		// given
		regular.setLayout(PhaseLayout.GROUPS);
		phases.saveAndFlush(regular);
		var group = phaseService.createGroup(regular.getId(), "Test North", 0);
		helper.createMatchday(season, "Test Matchday 1", 1);
		helper.createMatchday(season, "Test Matchday 3", 3);
		addTeams(4, group);

		// when
		mockMvc.perform(post("/admin/seasons/" + season.getId() + "/generate").param("groupId", group.getId().toString())
				.param("numberOfRounds", "3")).andExpect(status().is3xxRedirection());

		// then
		assertThat(matchdays.findByPhaseIdOrderBySortIndexAsc(regular.getId())).extracting(day -> day.getSortIndex() + " " + day.getLabel())
				.containsExactly("1 Test Matchday 1", "2 MD 1", "3 Test Matchday 3", "4 MD 2", "5 MD 3");
	}

	@ParameterizedTest
	@ValueSource(ints = {4, 2})
	void givenGapBetweenGeneratedMatchdays_whenItIsFilled_thenTheRoundsStayInOrderOrNothingIsGenerated(int orderOfRound3) throws Exception {
		// given
		regular.setLayout(PhaseLayout.GROUPS);
		phases.saveAndFlush(regular);
		var group = phaseService.createGroup(regular.getId(), "Test North", 0);
		helper.createMatchday(season, "MD 1", 1);
		helper.createMatchday(season, "MD 3", orderOfRound3);
		if (orderOfRound3 == 4) helper.createMatchday(season, "Test Break", 2);
		addTeams(4, group);

		// when
		var response = mockMvc.perform(post("/admin/seasons/" + season.getId() + "/generate").param("groupId", group.getId().toString())
				.param("numberOfRounds", "3")).andReturn().getResponse();

		// then
		var stored = matchdays.findByPhaseIdOrderBySortIndexAsc(regular.getId());
		if (orderOfRound3 == 4) {
			assertThat(stored).extracting(day -> day.getSortIndex() + " " + day.getLabel())
					.containsExactly("1 MD 1", "2 Test Break", "3 MD 2", "4 MD 3");
		} else {
			assertThat(response.getContentAsString()).contains("MD 2 needs a free sort order between MD 1 (1) and MD 3 (2)");
			assertThat(stored).extracting(day -> day.getSortIndex() + " " + day.getLabel()).containsExactly("1 MD 1", "2 MD 3");
		}
	}

	private void addTeams(int count, SeasonPhaseGroup group) {
		for (int number = 1; number <= count; number++) {
			var name = (group == null ? "L" : group.getName().substring(5, 6)) + number + "_" + id;
			var team = helper.createTeam("Test Generator " + name, "Test_G" + name);
			season.addTeam(team);
			phaseService.assignTeamToPhase(regular.getId(), team.getId(), group == null ? null : group.getId());
		}
		entityManager.flush();
		entityManager.clear();
		season = entityManager.find(Season.class, season.getId());
		regular = entityManager.find(SeasonPhase.class, regular.getId());
	}

	private Document phaseTab() throws Exception {
		return page("/admin/seasons/" + season.getId() + "/phases/" + regular.getId());
	}

	private Document groupTab(SeasonPhaseGroup group) throws Exception {
		return page("/admin/seasons/" + season.getId() + "/phases/" + regular.getId() + "/groups/" + group.getId());
	}

	private Document page(String path) throws Exception {
		return Jsoup.parse(mockMvc.perform(get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
	}
}
