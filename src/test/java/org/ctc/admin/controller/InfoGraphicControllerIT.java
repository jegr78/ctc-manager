package org.ctc.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import java.util.Collections;
import java.util.UUID;
import org.ctc.domain.model.InfoGraphic;
import org.ctc.domain.model.Season;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.service.InfoGraphicService;
import org.ctc.domain.service.SeasonManagementService;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

@CtcDevSpringBootContext
@AutoConfigureMockMvc
@Tag("integration")
class InfoGraphicControllerIT {

    @Autowired MockMvc mvc;
    @Autowired SeasonRepository seasons;
    @Autowired SeasonManagementService seasonManagement;
    @Autowired InfoGraphicService graphics;

    private Season season;
    private Season source;

    @BeforeEach
    void setUp() {
        season = season("Test-Info UI " + UUID.randomUUID(), 2096);
        source = season("Test-Info UI Source " + UUID.randomUUID(), 2095);
    }

    @AfterEach
    void tearDown() {
        seasonManagement.delete(season.getId());
        seasonManagement.delete(source.getId());
    }

    @Test
    void givenSeasonWithoutGraphics_whenOpeningTheList_thenEmptyStateAndSetupActions() throws Exception {
        // when
        var html = mvc.perform(get("/admin/info-graphics").param("seasonId", season.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(view().name("admin/info-graphics"))
                .andReturn().getResponse().getContentAsString();

        // then
        var page = Jsoup.parse(html);
        assertThat(page.select(".empty-state").text()).contains("no info graphics yet");
        assertThat(page.select("#info-graphic-default-set option")).extracting(o -> o.attr("value")).containsExactly("CTC_2026", "CTC_2027");
        assertThat(page.select("a[aria-current=page]").text()).isEqualTo("Info graphics");
    }

    @Test
    void givenDefaultSet_whenCreatingDefaults_thenListShowsThreeGraphicsInOrder() throws Exception {
        // when
        mvc.perform(post("/admin/info-graphics/defaults").param("seasonId", season.getId().toString()).param("set", "CTC_2027"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("successMessage"));

        // then
        var html = mvc.perform(get("/admin/info-graphics").param("seasonId", season.getId().toString()))
                .andReturn().getResponse().getContentAsString();
        assertThat(Jsoup.parse(html).select("[data-info-graphic] h3")).extracting(e -> e.text())
                .containsExactly("Quick Facts", "Lobby Host", "Race Director");
    }

    @Test
    void givenValidForm_whenSaving_thenStoredAndRedirectedToTheList() throws Exception {
        // when
        mvc.perform(post("/admin/info-graphics/save")
                        .param("seasonId", season.getId().toString())
                        .param("titleLine1", "Steward").param("titleLine2", "Duties")
                        .param("footer", "Cheat Sheet").param("bullets", "Review reports\n\nPublish rulings")
                        .param("showInStream", "true"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/info-graphics?seasonId=" + season.getId()));

        // then
        var stored = graphics.list(season.getId());
        assertThat(stored).extracting(InfoGraphic::getSlug).containsExactly("steward-duties");
        assertThat(stored.getFirst().getBullets()).isEqualTo("Review reports\nPublish rulings");
        assertThat(stored.getFirst().isShowInStream()).isTrue();
    }

    @Test
    void givenTextThatDoesNotFit_whenSaving_thenFormShowsTheErrorAndKeepsTheInput() throws Exception {
        // given
        String tooMuch = String.join("\n", Collections.nCopies(14, "x ".repeat(140).strip()));

        // when
        var html = mvc.perform(post("/admin/info-graphics/save")
                        .param("seasonId", season.getId().toString())
                        .param("titleLine1", "Too").param("bullets", tooMuch))
                .andExpect(status().isOk())
                .andExpect(view().name("admin/info-graphic-form"))
                .andExpect(model().attributeHasFieldErrors("infoGraphicForm", "bullets"))
                .andReturn().getResponse().getContentAsString();

        // then
        var page = Jsoup.parse(html);
        assertThat(page.select("#info-bullets-error").text()).contains("does not fit");
        assertThat(page.select("#info-title-line1").val()).isEqualTo("Too");
        assertThat(graphics.list(season.getId())).isEmpty();
    }

    @Test
    void givenTextThatDoesNotFit_whenPreviewing_thenFormShowsTheErrorInsteadOfAnImage() throws Exception {
        // given
        String tooMuch = String.join("\n", Collections.nCopies(14, "x ".repeat(140).strip()));

        // when / then
        mvc.perform(post("/admin/info-graphics/preview")
                        .param("seasonId", season.getId().toString())
                        .param("titleLine1", "Too").param("bullets", tooMuch))
                .andExpect(status().isOk())
                .andExpect(view().name("admin/info-graphic-form"))
                .andExpect(model().attributeHasFieldErrors("infoGraphicForm", "bullets"));
    }

    @Test
    void givenMissingTitle_whenSaving_thenFieldError() throws Exception {
        // when / then
        mvc.perform(post("/admin/info-graphics/save")
                        .param("seasonId", season.getId().toString())
                        .param("titleLine1", " ").param("bullets", "One"))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrors("infoGraphicForm", "titleLine1"));
    }

    @Test
    void givenGraphicsInAnotherSeason_whenCopying_thenAppended() throws Exception {
        // given
        graphics.createDefaults(source.getId(), org.ctc.domain.service.InfoGraphicDefaults.CTC_2026);

        // when
        mvc.perform(post("/admin/info-graphics/copy")
                        .param("seasonId", season.getId().toString()).param("sourceSeasonId", source.getId().toString()))
                .andExpect(status().is3xxRedirection());

        // then
        assertThat(graphics.list(season.getId())).hasSize(3);
    }

    @Test
    void givenTwoGraphics_whenMovingTheSecondUp_thenOrderSwaps() throws Exception {
        // given
        var defaults = graphics.createDefaults(season.getId(), org.ctc.domain.service.InfoGraphicDefaults.CTC_2027);

        // when
        mvc.perform(post("/admin/info-graphics/{id}/move", defaults.get(1).getId()).param("direction", "up"))
                .andExpect(status().is3xxRedirection());

        // then
        assertThat(graphics.list(season.getId())).extracting(InfoGraphic::getSlug)
                .containsExactly("lobby-host", "quick-facts", "race-director");
    }

    @Test
    void givenGraphic_whenEditing_thenFormIsPrefilled() throws Exception {
        // given
        var graphic = graphics.createDefaults(season.getId(), org.ctc.domain.service.InfoGraphicDefaults.CTC_2027).getFirst();

        // when
        var html = mvc.perform(get("/admin/info-graphics/{id}/edit", graphic.getId()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // then
        var page = Jsoup.parse(html);
        assertThat(page.select("#info-title-line1").val()).isEqualTo("Quick");
        assertThat(page.select("#info-bullets").text()).contains("Grand Final in December");
        assertThat(page.select("#info-stream").hasAttr("checked")).isTrue();
    }

    @Test
    void givenGraphicWithoutDiscordPost_whenDeleting_thenRemoved() throws Exception {
        // given
        var graphic = graphics.createDefaults(season.getId(), org.ctc.domain.service.InfoGraphicDefaults.CTC_2027).getFirst();

        // when
        mvc.perform(post("/admin/info-graphics/{id}/delete", graphic.getId()).param("seasonId", season.getId().toString()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("successMessage", "Info graphic deleted."));

        // then
        assertThat(graphics.list(season.getId())).hasSize(2);
    }

    private Season season(String name, int year) {
        var value = new Season();
        value.setName(name);
        value.setYear(year);
        value.setNumber(1);
        return seasons.saveAndFlush(value);
    }
}
