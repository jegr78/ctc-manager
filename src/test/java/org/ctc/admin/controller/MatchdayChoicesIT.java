package org.ctc.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.persistence.EntityManager;
import java.util.List;
import org.ctc.TestHelper;
import org.ctc.domain.model.Matchday;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class MatchdayChoicesIT {

    @Autowired MockMvc mvc;
    @Autowired TestHelper helper;
    @Autowired EntityManager entityManager;

    TestHelper.SeasonFixture fixture;
    Matchday semifinal;

    @BeforeEach
    void seasonWithAKnockoutMatchday() {
        fixture = helper.createFullSeasonFixture("T-MDC");
        var playoff = helper.createPlayoffInPhase(fixture.season(), "Test Playoff", 4);
        semifinal = new Matchday(playoff.getPhase(), "Test Semifinal", 900);
        entityManager.persist(semifinal);
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    void givenKnockoutMatchday_whenFilteringThePicks_thenItHasItsOwnGroupAndStaysSelected() throws Exception {
        // when
        var select = select("/admin/matchday-picks?matchdayId=" + semifinal.getId(), "#review-matchday");

        // then
        assertGrouped(select, semifinal);
    }

    @Test
    void givenKnockoutMatchday_whenFilteringTheLineups_thenItHasItsOwnGroupAndStaysSelected() throws Exception {
        // when
        var select = select("/admin/matchday-lineups?matchdayId=" + semifinal.getId(), "#lineup-matchday");

        // then
        assertGrouped(select, semifinal);
    }

    @Test
    void givenKnockoutMatchday_whenEditingARace_thenItHasItsOwnGroupAndTheRacesMatchdayStaysSelected() throws Exception {
        // when
        var select = select("/admin/races/" + fixture.race().getId() + "/edit", "#matchdayId");

        // then
        assertGrouped(select, fixture.matchday());
        assertThat(select.select("option[selected]").attr("data-season-id")).as("season for the dependent fields")
                .isEqualTo(fixture.season().getId().toString());
    }

    @Test
    void givenSeveralSeasons_whenCreatingARaceWithoutAMatchday_thenEachChoiceNamesItsSeason() throws Exception {
        // given
        var other = helper.createFullSeasonFixture("T-MDO");

        // when
        var select = select("/admin/races/new", "#matchdayId");

        // then
        for (var each : List.of(fixture, other)) {
            var option = select.selectFirst("optgroup option[value=" + each.matchday().getId() + "]");
            assertThat(option.text()).as("closed select").startsWith(each.season().getDisplayLabel()).endsWith(each.matchday().getLabel());
            assertThat(option.parent().attr("label")).as("group").startsWith(each.season().getDisplayLabel());
        }
    }

    private Element select(String url, String selector) throws Exception {
        var html = mvc.perform(get(url)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return Jsoup.parse(html).selectFirst(selector);
    }

    private void assertGrouped(Element select, Matchday selected) {
        var groups = select.select("optgroup");
        assertThat(groups.eachAttr("label")).as("groups").hasSize(2);
        assertThat(groups.first().select("option").eachText()).as("regular matchdays come first").contains(fixture.matchday().getLabel())
                .doesNotContain("Test Semifinal");
        assertThat(groups.last().select("option").eachText()).as("knockout matchdays").contains("Test Semifinal");
        assertThat(select.select("option[selected]").eachAttr("value")).as("selected matchday").containsExactly(selected.getId().toString());
    }
}
