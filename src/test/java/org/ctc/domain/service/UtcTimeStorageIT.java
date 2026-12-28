package org.ctc.domain.service;

import java.time.Instant;
import java.util.TimeZone;
import java.util.UUID;
import org.ctc.CtcManagerApplication;
import org.ctc.TestHelper;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;

@SpringBootTest(classes = CtcManagerApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
class UtcTimeStorageIT {

    @Autowired private MockMvc mvc;
    @Autowired private TestHelper helper;
    @Autowired private TransactionTemplate tx;
    @Autowired private RaceRepository races;
    @Autowired private SeasonRepository seasons;
    @Autowired private TeamRepository teams;
    private final TimeZone original = TimeZone.getDefault();
    private TestHelper.SeasonFixture fixture;

    @BeforeEach
    void setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"));
        fixture = helper.createFullSeasonFixture("T-UTC" + UUID.randomUUID().toString().substring(0, 6));
    }

    @AfterEach
    void cleanUp() {
        TimeZone.setDefault(original);
        if (fixture == null) return;
        helper.deleteSeasonCascade(fixture.season());
        teams.deleteAllById(java.util.List.of(fixture.homeTeam().getId(), fixture.awayTeam().getId()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-03-29T01:30:00Z", "2026-03-29T02:00:00Z", "2026-03-29T02:59:00Z", "2026-10-25T00:30:00Z", "2026-10-25T01:30:00Z", "2026-10-25T02:30:00Z"})
    void givenTimeAroundTheClockChange_whenStoringAndSavingTheFormUnchanged_thenItStays(String time) throws Exception {
        // given
        var instant = Instant.parse(time);
        tx.executeWithoutResult(status -> {
            races.findById(fixture.race().getId()).orElseThrow().setDateTime(instant);
            seasons.findById(fixture.season().getId()).orElseThrow().setSignupClosesAt(instant);
        });
        assertThat(races.findById(fixture.race().getId()).orElseThrow().getDateTime()).as("stored start").isEqualTo(instant);
        assertThat(seasons.findById(fixture.season().getId()).orElseThrow().getSignupClosesAt()).as("stored closing time").isEqualTo(instant);

        // when
        String loaded = Jsoup.parse(mvc.perform(get("/admin/races/{id}/edit", fixture.race().getId())).andReturn().getResponse().getContentAsString())
                .select("#dateTime").val();
        mvc.perform(post("/admin/races/save").param("lobbyRulesProfile", "LEGACY").param("startType", "GRID_FALSE_START").param("slipstream", "REAL")
                .param("id", fixture.race().getId().toString()).param("matchdayId", fixture.matchday().getId().toString())
                .param("homeTeamId", fixture.homeTeam().getId().toString()).param("awayTeamId", fixture.awayTeam().getId().toString())
                .param("dateTime", loaded)).andExpect(flash().attributeExists("successMessage"));

        // then
        assertThat(races.findById(fixture.race().getId()).orElseThrow().getDateTime()).as("start after an unchanged save").isEqualTo(instant);
    }
}
