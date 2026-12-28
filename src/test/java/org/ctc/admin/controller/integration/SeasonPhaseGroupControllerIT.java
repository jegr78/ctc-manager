package org.ctc.admin.controller.integration;

import org.ctc.TestHelper;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.repository.SeasonPhaseRepository;
import org.ctc.domain.service.SeasonPhaseService;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Integration tests for Group CRUD + roster bulk save (UI-04).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
@Tag("integration")
class SeasonPhaseGroupControllerIT {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private SeasonPhaseRepository seasonPhaseRepository;
    @Autowired
    private SeasonPhaseService seasonPhaseService;
    @Autowired
    private TestHelper testHelper;

    // UI-04: GET new group form renders correctly
    @Test
    void givenGroupsPhase_whenGetNewGroupForm_thenReturnsGroupForm() throws Exception {
        // given
        var season = testHelper.createSeason("T-Phase60-NewGroupForm");
        var regular = seasonPhaseRepository.findBySeasonIdAndPhaseType(season.getId(), PhaseType.REGULAR).orElseThrow();
        regular.setLayout(PhaseLayout.GROUPS);
        seasonPhaseRepository.save(regular);

        // when
        mockMvc.perform(get("/admin/seasons/{sid}/phases/{pid}/groups/new",
                        season.getId(), regular.getId()))
                // then
                .andExpect(status().isOk())
                .andExpect(view().name("admin/season-phase-group-form"))
                .andExpect(model().attributeExists("form"));
    }

    // UI-04: GET edit group form with existing group
    @Test
    void givenExistingGroup_whenGetEditGroupForm_thenReturnsGroupFormWithData() throws Exception {
        // given
        var season = testHelper.createSeason("T-Phase60-EditGroupForm");
        var regular = seasonPhaseRepository.findBySeasonIdAndPhaseType(season.getId(), PhaseType.REGULAR).orElseThrow();
        var group = seasonPhaseService.createGroup(regular.getId(), "T-Phase60-Group-A", 0);

        // when
        mockMvc.perform(get("/admin/seasons/{sid}/phases/{pid}/groups/{gid}/edit",
                        season.getId(), regular.getId(), group.getId()))
                // then
                .andExpect(status().isOk())
                .andExpect(view().name("admin/season-phase-group-form"))
                .andExpect(model().attributeExists("form"));
    }

    @Test
    void givenGroupTab_whenItsEditLinkIsFollowedAndSaved_thenTheRenamedGroupIsShownAgain() throws Exception {
        // given
        var season = testHelper.createSeason("Test Edit Group Link");
        var regular = seasonPhaseRepository.findBySeasonIdAndPhaseType(season.getId(), PhaseType.REGULAR).orElseThrow();
        regular.setLayout(PhaseLayout.GROUPS);
        seasonPhaseRepository.save(regular);
        var group = seasonPhaseService.createGroup(regular.getId(), "Test Group North", 3);
        var phaseTab = "/admin/seasons/" + season.getId() + "/phases/" + regular.getId();
        var groupTab = phaseTab + "/groups/" + group.getId();

        // when
        var link = page(groupTab).select("a:containsOwn(Edit Group)");

        // then
        assertThat(link.eachAttr("href")).containsExactly(groupTab + "/edit");
        assertThat(page(phaseTab).select("a:containsOwn(Edit Group)")).as("the combined view has no single group").isEmpty();

        // when
        var form = page(link.attr("href"));

        // then
        assertThat(form.select("#name").val()).isEqualTo("Test Group North");
        assertThat(form.select("#sortIndex-hint").text()).isEqualTo("Leave blank to keep the current position.");
        assertThat(form.select("a.back-link, a:containsOwn(Cancel)").eachAttr("href")).containsExactly(groupTab, groupTab);

        // when / then
        mockMvc.perform(post(form.select("form.entity-editor-form").attr("action"))
                        .param("id", form.select("#id").val()).param("phaseId", form.select("#phaseId").val())
                        .param("name", "Test Group South").param("sortIndex", ""))
                .andExpect(redirectedUrl(groupTab));
        assertThat(page(groupTab).select(".tabs-secondary .tab-active").text()).isEqualTo("Test Group South");
        assertThat(seasonPhaseService.findGroup(group.getId()).getSortIndex()).isEqualTo(3);
    }

    @Test
    void givenGroupOfAnotherPhase_whenSavedOrDeleted_thenNotFoundAndUnchanged() throws Exception {
        // given
        var season = testHelper.createSeason("Test Group Own Phase");
        var other = testHelper.createSeason("Test Group Other Phase");
        var phase = seasonPhaseRepository.findBySeasonIdAndPhaseType(season.getId(), PhaseType.REGULAR).orElseThrow();
        var foreign = seasonPhaseRepository.findBySeasonIdAndPhaseType(other.getId(), PhaseType.REGULAR).orElseThrow();
        var group = seasonPhaseService.createGroup(foreign.getId(), "Test Foreign Group", 0);
        var groups = "/admin/seasons/" + season.getId() + "/phases/" + phase.getId() + "/groups/";

        // when / then
        mockMvc.perform(post(groups + "save").param("id", group.getId().toString()).param("phaseId", phase.getId().toString())
                .param("name", "Test Renamed")).andExpect(status().isNotFound());
        mockMvc.perform(post(groups + group.getId() + "/delete")).andExpect(status().isNotFound());
        assertThat(seasonPhaseService.findGroup(group.getId()).getName()).isEqualTo("Test Foreign Group");
    }

    private org.jsoup.nodes.Document page(String path) throws Exception {
        return org.jsoup.Jsoup.parse(mockMvc.perform(get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    // UI-04 (D-28 strict guard): delete group with teams must flash error
    @Test
    void givenGroupWithTeams_whenDeleteGroup_thenFlashError() throws Exception {
        // given
        var season = testHelper.createSeason("T-Phase60-DeleteGroupGuard");
        var team = testHelper.createTeam("T-Phase60-DG-Team", "P60DG");
        season.addTeam(team);
        var regular = seasonPhaseRepository.findBySeasonIdAndPhaseType(season.getId(), PhaseType.REGULAR).orElseThrow();
        var group = seasonPhaseService.createGroup(regular.getId(), "T-Phase60-Group-B", 0);
        // Assign team to group via roster diff (assignTeamsToPhase)
        seasonPhaseService.assignTeamToPhase(regular.getId(), team.getId(), group.getId());

        // when
        mockMvc.perform(post("/admin/seasons/{sid}/phases/{pid}/groups/{gid}/delete",
                        season.getId(), regular.getId(), group.getId()))
                // then: strict guard fires, flash error shown
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("errorMessage"));
    }
}
