package org.ctc.admin.controller;

import java.util.UUID;
import org.ctc.CtcManagerApplication;
import org.ctc.TestHelper;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.repository.RaceRepository;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

@SpringBootTest(classes = CtcManagerApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class MatchdayDeletionWarningIT {

	@Autowired private MockMvc mockMvc;
	@Autowired private TestHelper testHelper;
	@Autowired private RaceRepository raceRepository;

	private final String id = UUID.randomUUID().toString().substring(0, 8);

	@Test
	void givenResultsAndALinkedChannel_whenEitherPageOffersTheDeletion_thenTheConfirmationNamesThem() throws Exception {
		// given
		var fixture = testHelper.createFullSeasonFixture("T-DEL" + id);
		fixture.match().setDiscordChannelId("99" + id.hashCode());
		var driver = testHelper.createDriver("Test_DEL_" + id, "Test Deletion Warning");
		fixture.race().getResults().add(new RaceResult(fixture.race(), driver, 1, 1, false));
		raceRepository.saveAndFlush(fixture.race());
		var empty = testHelper.createMatchdayInRegularPhase(fixture.season(), "Test empty " + id, 7);
		var full = "Really delete this matchday? 1 race with recorded results is deleted with it. "
				+ "The Discord channel of " + fixture.homeTeam().getShortName() + " vs " + fixture.awayTeam().getShortName()
				+ " stays. Discord posts and calendar events are not removed.";

		// when / then
		String list = "/admin/matchdays?seasonId=" + fixture.season().getId();
		assertThat(confirmation(list, fixture.matchday().getId())).as("list page").isEqualTo(full);
		assertThat(confirmation("/admin/matchdays/" + fixture.matchday().getId(), fixture.matchday().getId())).as("detail page").isEqualTo(full);
		assertThat(confirmation(list, empty.getId())).as("empty matchday").isEqualTo("Really delete this matchday?");
	}

	@Test
	void givenAQuickScoreAndAWalkover_whenTheDeletionIsOffered_thenTheConfirmationCountsBothMatches() throws Exception {
		// given
		var fixture = testHelper.createFullSeasonFixture("T-DEL" + id);
		fixture.match().setHomeScore(30);
		fixture.match().setAwayScore(10);
		var walkover = testHelper.createMatch(fixture.matchday(), fixture.awayTeam(), fixture.homeTeam());
		walkover.setWalkoverTeam(fixture.homeTeam());
		raceRepository.flush();

		// when / then
		assertThat(confirmation("/admin/matchdays/" + fixture.matchday().getId(), fixture.matchday().getId()))
				.as("decided matches without driver results").isEqualTo("Really delete this matchday? "
						+ "2 matches decided by a quick score or walkover are deleted with it. "
						+ "Discord posts and calendar events are not removed.");
	}

	private String confirmation(String page, UUID matchdayId) throws Exception {
		var form = Jsoup.parse(mockMvc.perform(get(page)).andReturn().getResponse().getContentAsString())
				.selectFirst("form[action$=/admin/matchdays/" + matchdayId + "/delete]");
		assertThat(form).as("deletion form on " + page).isNotNull();
		assertThat(form.attr("onsubmit")).as("the dialog shows the prepared text").isEqualTo("return confirm(this.dataset.confirm)");
		return form.attr("data-confirm");
	}
}
