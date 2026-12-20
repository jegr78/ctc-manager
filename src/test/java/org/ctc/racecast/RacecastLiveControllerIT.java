package org.ctc.racecast;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.ctc.TestHelper;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.repository.RaceLineupRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class RacecastLiveControllerIT {

    @Autowired MockMvc mvc;
    @Autowired TestHelper helper;
    @Autowired RaceLineupRepository lineups;

    @Test
    void givenRacecastLiveBody_whenPosting_thenAnswerTheLegScoreAndIgnoreUnknownFields() throws Exception {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcLiveWeb");
        fixture.match().getRaces().add(fixture.race());
        lineups.save(new RaceLineup(fixture.race(), helper.createDriver("Test_RcLiveWeb_Ann", "Ann"), fixture.homeTeam()));
        var ref = RacecastReference.match(fixture.match().getId()).value();
        // The shape racecast's league_service.live_state sends, including fields this service does not read.
        var body = """
                {"v": 1, "ref": "%s", "race": "%s", "mode": "race", "state": "racing", "red_flag": false,
                 "stint": 2, "lap": 7, "remaining": 1200, "track_name": "Spa",
                 "fastest": {"entry": "e1", "driver": "Test_RcLiveWeb_Ann", "team": "A", "ms": 138000},
                 "entries": [{"pos": 1, "game_pos": 1, "entry": "e1", "number": "7", "driver": "Test_RcLiveWeb_Ann", "team": "A",
                              "class": "Gr.3", "class_pos": 1, "laps": 7, "gap_s": 0, "interval_s": null,
                              "gap_ms": null, "interval_ms": null, "lapped": 0, "status": "racing", "pit_stops": 1,
                              "last_lap_ms": 139000, "best_ms": null, "finished": false, "driver_ref": ""}]}
                """.formatted(ref, fixture.race().getId());

        // when / then
        mvc.perform(post("/racecast/v1/live").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.v").value(1))
                .andExpect(jsonPath("$.widgets.live-score.provisional").value(true))
                .andExpect(jsonPath("$.widgets.live-score.values[0].label").value("Test_RcLiveWeb_HOM"))
                .andExpect(jsonPath("$.widgets.live-score.values[0].value").value("25"))
                .andExpect(jsonPath("$.widgets.live-score.values[1].value").value("0"));
    }

    @Test
    void givenEventOfAPairing_whenLoading_thenOfferTheLiveScoreWidgetWithSampleValues() throws Exception {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcLiveEvent");
        fixture.match().getRaces().add(fixture.race());

        // when / then
        mvc.perform(get("/racecast/v1/event").param("ref", RacecastReference.match(fixture.match().getId()).value()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.widgets[0].id").value("live-score"))
                .andExpect(jsonPath("$.widgets[0].form").value("score"))
                .andExpect(jsonPath("$.widgets[0].title").value("Live score"))
                .andExpect(jsonPath("$.widgets[0].sample.values[0].label").value("Test_RcLiveEvent_HOM"))
                .andExpect(jsonPath("$.widgets[0].sample.values[1].value").value("0"));
    }

    @Test
    void givenRequestNoEndpointAnswers_whenCalling_thenTheStatusAsVersionedJson() throws Exception {
        // when / then
        mvc.perform(get("/racecast/v1/live"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.v").value(1))
                .andExpect(jsonPath("$.error").value("method not allowed"));
        mvc.perform(post("/racecast/v1/live").contentType(MediaType.TEXT_PLAIN).content("x"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.v").value(1))
                .andExpect(jsonPath("$.error").value("unsupported content type"));
        mvc.perform(get("/racecast/v1/nothing-here"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.v").value(1))
                .andExpect(jsonPath("$.error").value("unknown path"));
    }

    @Test
    void givenAdminPathWithoutEndpoint_whenCalling_thenTheAdminErrorPageStays() throws Exception {
        // when / then
        mvc.perform(get("/admin/nothing-here"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML));
    }

    @Test
    void givenMalformedOrInvalidBody_whenPosting_thenBadRequestAsVersionedJson() throws Exception {
        // when / then
        mvc.perform(post("/racecast/v1/live").contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.v").value(1))
                .andExpect(jsonPath("$.error").value("the body does not match the contract"));
        mvc.perform(post("/racecast/v1/live").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"v\": 1, \"ref\": \"match-x\", \"race\": \"r\", \"mode\": \"warmup\", \"entries\": []}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("mode must be race or qualifying"));
    }
}
