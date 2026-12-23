package org.ctc.admin.controller.integration;

import java.time.LocalDate;
import org.ctc.TestHelper;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.repository.SeasonPhaseRepository;
import org.ctc.domain.service.SeasonManagementService;
import org.ctc.domain.service.SeasonPhaseService;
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
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Integration tests for Phase CRUD with persistent test data (UI-02, UI-03).
 * All tests are RED in Wave 0 — SeasonPhaseController does not yet exist.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
@Tag("integration")
class SeasonPhaseControllerIT {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private SeasonPhaseRepository seasonPhaseRepository;
    @Autowired
    private SeasonPhaseService seasonPhaseService;
    @Autowired
    private SeasonManagementService seasonManagementService;
    @Autowired
    private TestHelper testHelper;

    // UI-02 (D-29): GROUPS-layout phase shows group sub-tabs
    @Test
    void givenGroupsLayoutPhase_whenGetSeasonDetail_thenGroupSubTabsRendered() throws Exception {
        // given: season with a GROUPS-layout REGULAR phase + 2 groups
        var season = testHelper.createSeason("T-Phase60-GroupSubTabs");
        var regular = seasonPhaseRepository.findBySeasonIdAndPhaseType(season.getId(), PhaseType.REGULAR).orElseThrow();

        // Create two groups (via service — will fail RED until service method exists)
        seasonPhaseService.createGroup(regular.getId(), "Group A", 0);
        seasonPhaseService.createGroup(regular.getId(), "Group B", 1);

        // when: GET phase-detail tab
        mockMvc.perform(get("/admin/seasons/{sid}/phases/{pid}", season.getId(), regular.getId()))
                // then: model must contain groups list with 2 entries
                .andExpect(status().isOk())
                .andExpect(model().attribute("groups", hasSize(2)));
    }

    // UI-02: Phase detail page renders phase information
    @Test
    void givenSeasonWithRegularPhase_whenGetPhaseDetail_thenReturnsPhaseDetailView() throws Exception {
        // given
        var season = testHelper.createSeason("T-Phase60-PhaseDetail");
        var regular = seasonPhaseRepository.findBySeasonIdAndPhaseType(season.getId(), PhaseType.REGULAR).orElseThrow();

        // when
        mockMvc.perform(get("/admin/seasons/{sid}/phases/{pid}", season.getId(), regular.getId()))
                // then
                .andExpect(status().isOk())
                .andExpect(model().attributeExists("phase"))
                .andExpect(model().attributeExists("season"));
    }

    @Test
    void givenReplacedTeam_whenGetPhaseDetail_thenRosterNamesItsSuccessorAndDateAndLocksItsPlace() throws Exception {
        // given
        var season = testHelper.createSeason("Test_Replaced_Roster");
        var replaced = testHelper.createTeam("Test Replaced Roster Old", "Test_RRO");
        var successor = testHelper.createTeam("Test Replaced Roster New", "Test_RRN");
        seasonManagementService.addTeamToSeason(season.getId(), replaced.getId());
        seasonManagementService.replaceTeam(season.getId(), replaced.getId(), successor.getId(), LocalDate.of(2023, 3, 12));
        var regular = seasonPhaseRepository.findBySeasonIdAndPhaseType(season.getId(), PhaseType.REGULAR).orElseThrow();

        // when
        var html = mockMvc.perform(get("/admin/seasons/{sid}/phases/{pid}", season.getId(), regular.getId()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // then
        var page = Jsoup.parse(html);
        assertThat(page.select("#roster > table tbody tr").eachText())
                .containsExactly("Test_RRN", "Test_RRO Replaced by Test_RRN from 12.03.2023");
        assertThat(page.select("input[aria-label='Include Test_RRO']").hasAttr("disabled"))
                .as("a replaced team cannot take a second place").isTrue();
        assertThat(page.select("input[aria-label='Include Test_RRN']").hasAttr("disabled")).isFalse();
    }

    // The phase-edit form must render non-empty option labels for the
    // phase-type / layout / format dropdowns. The Thymeleaf `[enumKey]` indexer
    // into `Map<Enum, String>` once regressed and rendered empty labels.
    @Test
    void givenExistingPhase_whenGetEditForm_thenDropdownOptionsHaveNonEmptyLabels() throws Exception {
        // given
        var season = testHelper.createSeason("T-Phase61-EditFormLabels");
        var regular = seasonPhaseRepository.findBySeasonIdAndPhaseType(season.getId(), PhaseType.REGULAR).orElseThrow();

        // when / then
        mockMvc.perform(get("/admin/seasons/{sid}/phases/{pid}/edit", season.getId(), regular.getId()))
                .andExpect(status().isOk())
                // PhaseType labels
                .andExpect(content().string(containsString(">Regular Season</option>")))
                .andExpect(content().string(containsString(">Playoff</option>")))
                .andExpect(content().string(containsString(">Placement</option>")))
                // Layout labels
                .andExpect(content().string(containsString(">League</option>")))
                .andExpect(content().string(containsString(">Groups</option>")))
                // Format labels
                .andExpect(content().string(containsString(">Swiss</option>")))
                .andExpect(content().string(containsString(">Round Robin</option>")));
    }
}
