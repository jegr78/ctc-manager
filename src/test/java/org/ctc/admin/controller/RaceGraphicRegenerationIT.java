package org.ctc.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.admin.service.OverlayGraphicService;
import org.ctc.domain.repository.RaceAttachmentRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
class RaceGraphicRegenerationIT {

    @Autowired private MockMvc mockMvc;
    @Autowired private RaceAttachmentRepository attachments;
    @Autowired private SeasonRepository seasons;
    @Autowired private TeamRepository teams;
    @Autowired private TestHelper helper;
    @Autowired private TransactionTemplate tx;
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private OverlayGraphicService overlays;

    private TestHelper.SeasonFixture fixture;

    @AfterEach
    void cleanUp() {
        if (fixture == null) return;
        helper.deleteSeasonCascade(seasons.findById(fixture.season().getId()).orElseThrow());
        teams.deleteAll(List.of(fixture.homeTeam(), fixture.awayTeam()));
    }

    @Test
    void givenAnExistingGraphic_whenItIsGeneratedAgain_thenItsEntryStaysAndShowsTheNewTime() throws Exception {
        // given
        String prefix = "Test_Regen_" + UUID.randomUUID().toString().substring(0, 6);
        fixture = tx.execute(status -> helper.createFullSeasonFixture(prefix));
        String page = "/admin/races/" + fixture.race().getId();
        when(overlays.generateOverlay(any())).thenReturn("/uploads/races/" + fixture.race().getId() + "/overlay.png");
        mockMvc.perform(post(page + "/generate-overlay")).andExpect(status().is3xxRedirection());
        var first = attachments.findAll().stream().filter(row -> row.getUrl().contains(fixture.race().getId().toString())).toList().getFirst();
        jdbc.update("update race_attachments set created_at = '2020-01-01 10:00:00', updated_at = '2020-01-01 10:00:00' where id = ?", first.getId());

        // when
        var before = Jsoup.parse(mockMvc.perform(get(page)).andReturn().getResponse().getContentAsString());
        mockMvc.perform(post(page + "/generate-overlay")).andExpect(status().is3xxRedirection());

        // then
        assertThat(before.select("[data-testid=generate-overlay]").text()).isEqualTo("Regenerate Overlay Graphic");
        assertThat(before.select(".attachment-info").text()).contains("01.01.2020 10:00");
        var after = attachments.findAll().stream().filter(row -> row.getUrl().contains(fixture.race().getId().toString())).toList();
        assertThat(after).singleElement().satisfies(row -> {
            assertThat(row.getId()).isEqualTo(first.getId());
            assertThat(row.getUpdatedAt()).as("time of the new image").isNotNull().hasYear(java.time.LocalDate.now().getYear());
        });
    }
}
