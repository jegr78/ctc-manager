package org.ctc.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.admin.dto.MatchdayPickView.Overview;
import org.ctc.admin.dto.MatchdayPickView.Row;
import org.ctc.domain.repository.SeasonRepository;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class MatchdayPickSeasonFilterIT {

    @Autowired MockMvc mvc;
    @Autowired TestHelper helper;
    @Autowired SeasonRepository seasons;
    @Autowired EntityManager entityManager;

    TestHelper.SeasonFixture active;
    TestHelper.SeasonFixture other;

    @BeforeEach
    void twoSeasonsWithOpenPicks() {
        seasons.findAll().forEach(season -> season.setActive(false));
        seasons.flush();
        active = helper.createFullSeasonFixture("T-PSA");
        other = helper.createFullSeasonFixture("T-PSO");
        active.season().setActive(true);
        active.matchday().setPicksOpen(true);
        other.matchday().setPicksOpen(true);
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    void givenActiveSeason_whenOpeningTheReviewWithoutASeason_thenOnlyItsRacesAreListed() throws Exception {
        // when
        var overview = overview(page("/admin/matchday-picks"));

        // then
        assertThat(overview.seasonId()).as("preselected season").isEqualTo(active.season().getId());
        assertThat(seasonsOf(overview)).as("listed seasons").containsOnly(active.season().getId());
    }

    @Test
    void givenAllSeasonsChosen_whenFilteringAgain_thenTheChoiceStays() throws Exception {
        // when
        var result = page("/admin/matchday-picks?seasonId=");

        // then
        assertThat(overview(result).seasonId()).as("preselected season").isNull();
        assertThat(seasonsOf(overview(result))).as("listed seasons").contains(active.season().getId(), other.season().getId());
        var kept = Jsoup.parse(result.getResponse().getContentAsString()).select("form:has(#review-matchday) input[name=seasonId]");
        assertThat(kept).as("the filter form submits the season choice").hasSize(1);
        assertThat(kept.val()).as("all seasons").isEmpty();
    }

    @Test
    void givenNoActiveSeason_whenOpeningTheReviewWithoutASeason_thenAllSeasonsAreListed() throws Exception {
        // given
        seasons.findById(active.season().getId()).orElseThrow().setActive(false);
        seasons.flush();

        // when
        var overview = overview(page("/admin/matchday-picks"));

        // then
        assertThat(seasonsOf(overview)).as("listed seasons").contains(active.season().getId(), other.season().getId());
    }

    @Test
    void givenMatchdayOfAnotherSeason_whenOpeningTheReview_thenItsSeasonWins() throws Exception {
        // when
        var overview = overview(page("/admin/matchday-picks?matchdayId=" + other.matchday().getId()));

        // then
        assertThat(overview.seasonId()).as("season of the matchday").isEqualTo(other.season().getId());
    }

    private MvcResult page(String url) throws Exception {
        return mvc.perform(get(url)).andExpect(status().isOk()).andReturn();
    }

    private static Overview overview(MvcResult result) {
        return (Overview) result.getModelAndView().getModel().get("overview");
    }

    private static List<UUID> seasonsOf(Overview overview) {
        return overview.rows().stream().map(Row::seasonId).toList();
    }
}
