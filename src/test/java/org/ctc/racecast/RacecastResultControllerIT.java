package org.ctc.racecast;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.ctc.TestHelper;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.racecast.model.RacecastDraftStatus;
import org.ctc.racecast.repository.RacecastResultDraftRepository;
import org.hamcrest.Matchers;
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
class RacecastResultControllerIT {

    @Autowired MockMvc mvc;
    @Autowired TestHelper helper;
    @Autowired RaceLineupRepository lineups;
    @Autowired RaceRepository races;
    @Autowired RacecastResultDraftRepository drafts;
    @Autowired RacecastGraphicFiles files;

    @Test
    void givenRacecastResultBody_whenPostingReviewingAndSaving_thenTheLegIsStoredOnlyAfterTheAdminSaves() throws Exception {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcResultWeb");
        fixture.match().getRaces().add(fixture.race());
        var ann = helper.createDriver("Test_RcResultWeb_Ann", "Ann");
        lineups.save(new RaceLineup(fixture.race(), ann, fixture.homeTeam()));
        var ref = RacecastReference.match(fixture.match().getId()).value();
        var raceId = fixture.race().getId();
        // The shape racecast's league_result.body sends, including fields this service does not keep.
        var body = """
                {"v": 1, "ref": "%s", "race": "%s", "track_name": "Spa", "finished_at": "2026-12-06T20:41:00Z",
                 "fastest": {"entry": "e1", "driver": "Test_RcResultWeb_Ann", "team": "A", "ms": 138000},
                 "events": [{"kind": "red_flag", "at": "2026-12-06T20:20:00Z"}],
                 "entries": [{"pos": 1, "entry": "e1", "number": "7", "driver": "Test_RcResultWeb_Ann", "team": "A",
                              "laps": 20, "gap_s": 0, "lapped": 0, "status": "finished", "pit_stops": 1,
                              "best_ms": 138000, "finished": true, "driver_ref": ""}]}
                """.formatted(ref, raceId);

        // when
        mvc.perform(post("/racecast/v1/result").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.v").value(1))
                .andExpect(jsonPath("$.status").value("pending"))
                .andExpect(jsonPath("$.message").value("Waiting for review"))
                .andExpect(jsonPath("$.link").value(Matchers.startsWith("http://localhost/admin/races/" + raceId + "/results?draft=")));
        var draft = drafts.findByRaceId(raceId).orElseThrow();

        // then
        mvc.perform(get("/admin/races/{id}/results", raceId).param("draft", draft.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("data-testid=\"racecast-review\"")))
                .andExpect(content().string(Matchers.containsString("name=\"racecastRevision\" value=\"1\"")))
                .andExpect(content().string(Matchers.matchesRegex("(?s).*name=\"results\\[0]\\.qualiPosition\"\\s+value=\"\".*")));
        assertThat(races.findById(raceId).orElseThrow().getResults()).as("nothing is stored before saving").isEmpty();

        mvc.perform(post("/admin/races/{id}/results", raceId)
                        .param("results[0].driverId", ann.getId().toString())
                        .param("results[0].driverPsnId", ann.getPsnId())
                        .param("results[0].position", "1").param("results[0].qualiPosition", "1")
                        .param("racecastDraft", draft.getId().toString()).param("racecastRevision", "1"))
                .andExpect(redirectedUrl("/admin/races/" + raceId + "/results"));
        assertThat(drafts.findById(draft.getId()).orElseThrow().getStatus()).isEqualTo(RacecastDraftStatus.CONFIRMED);
        mvc.perform(get("/racecast/v1/result").param("ref", ref).param("race", raceId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("stored"))
                .andExpect(jsonPath("$.link").doesNotExist());
    }

    @Test
    void givenDriverFieldedAfterTheResults_whenReviewingADraftAndSavingRejectedRows_thenHeHasOneRowWithItsPosition() throws Exception {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcResultLate");
        fixture.match().getRaces().add(fixture.race());
        var ann = helper.createDriver("Test_RcResultLate_Ann", "Ann");
        var bob = helper.createDriver("Test_RcResultLate_Bob", "Bob");
        lineups.save(new RaceLineup(fixture.race(), ann, fixture.homeTeam()));
        lineups.save(new RaceLineup(fixture.race(), bob, fixture.awayTeam()));
        var raceId = fixture.race().getId();
        var page = "/admin/races/" + raceId + "/results";
        mvc.perform(post(page).param("results[0].driverId", ann.getId().toString()).param("results[0].driverPsnId", ann.getPsnId())
                .param("results[0].position", "1").param("results[0].qualiPosition", "1")).andExpect(redirectedUrl(page));
        mvc.perform(post("/racecast/v1/result").contentType(MediaType.APPLICATION_JSON).content("""
                {"v": 1, "ref": "%s", "race": "%s", "entries": [
                  {"pos": 1, "entry": "e2", "driver": "Test_RcResultLate_Bob", "status": "finished", "finished": true},
                  {"pos": 2, "entry": "e1", "driver": "Test_RcResultLate_Ann", "status": "finished", "finished": true}]}
                """.formatted(RacecastReference.match(fixture.match().getId()).value(), raceId))).andExpect(status().isOk());
        var draft = drafts.findByRaceId(raceId).orElseThrow();

        // when
        var review = org.jsoup.Jsoup.parse(mvc.perform(get(page).param("draft", draft.getId().toString()))
                .andReturn().getResponse().getContentAsString());

        // then
        assertThat(review.select("input[value='" + bob.getId() + "']")).as("rows of the late driver").hasSize(1);
        assertThat(review.select("[name='results[1].position']").val()).as("position from the draft").isEqualTo("1");

        // when
        var rejected = mvc.perform(post(page)
                .param("results[0].driverId", ann.getId().toString()).param("results[0].driverPsnId", ann.getPsnId())
                .param("results[0].position", "1").param("results[0].qualiPosition", "1")
                .param("results[1].driverId", bob.getId().toString()).param("results[1].driverPsnId", bob.getPsnId())
                .param("results[1].position", "1").param("results[1].qualiPosition", "2").param("results[1].outcome", "DNF")).andReturn();
        var editor = org.jsoup.Jsoup.parse(mvc.perform(get(page).flashAttrs(rejected.getFlashMap()))
                .andReturn().getResponse().getContentAsString());

        // then
        assertThat(editor.select(".result-row")).hasSize(2);
        assertThat(editor.select("[name='results[1].outcome'] option[selected]").val()).as("submitted status").isEqualTo("DNF");
        assertThat(editor.select("[data-testid=drivers-without-result]").text()).contains(bob.getPsnId());
    }

    @Test
    void givenANewerDraftRevision_whenTheOldReviewIsSaved_thenRowsAndReviewedRevisionStay() throws Exception {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcResultOld");
        fixture.match().getRaces().add(fixture.race());
        var ann = helper.createDriver("Test_RcResultOld_Ann", "Ann");
        var raceId = fixture.race().getId();
        var body = "{\"v\": 1, \"ref\": \"%s\", \"race\": \"%s\", \"entries\": []}"
                .formatted(RacecastReference.match(fixture.match().getId()).value(), raceId);
        for (int revision = 1; revision <= 2; revision++) {
            mvc.perform(post("/racecast/v1/result").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
        }
        var draft = drafts.findByRaceId(raceId).orElseThrow();
        var page = "/admin/races/" + raceId + "/results?draft=" + draft.getId();

        // when
        var rejected = mvc.perform(post("/admin/races/{id}/results", raceId)
                        .param("results[0].driverId", ann.getId().toString())
                        .param("results[0].driverPsnId", ann.getPsnId())
                        .param("results[0].position", "4").param("results[0].qualiPosition", "9")
                        .param("racecastDraft", draft.getId().toString()).param("racecastRevision", "1"))
                .andExpect(redirectedUrl(page)).andReturn();

        // then
        var editor = org.jsoup.Jsoup.parse(mvc.perform(get(page).flashAttrs(rejected.getFlashMap()))
                .andReturn().getResponse().getContentAsString());
        assertThat(editor.select("[name=racecastRevision]").val()).as("revision the admin reviewed").isEqualTo("1");
        assertThat(editor.select("[name=racecastDraft]").val()).as("draft").isEqualTo(draft.getId().toString());
        assertThat(editor.select("[name='results[0].position']").val()).as("submitted position").isEqualTo("4");
        assertThat(editor.select("[name='results[0].qualiPosition']").val()).as("submitted qualifying position").isEqualTo("9");
    }

    @Test
    void givenProxyHeaders_whenPostingAResult_thenTheLinkUsesTheAddressRacecastCalled() throws Exception {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcResultProxy");
        fixture.match().getRaces().add(fixture.race());
        var body = "{\"v\": 1, \"ref\": \"%s\", \"race\": \"%s\", \"entries\": []}"
                .formatted(RacecastReference.match(fixture.match().getId()).value(), fixture.race().getId());

        // when / then
        mvc.perform(post("/racecast/v1/result").contentType(MediaType.APPLICATION_JSON).content(body)
                        .header("X-Forwarded-Proto", "https").header("X-Forwarded-Host", "ctc.example"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.link").value(Matchers.startsWith("https://ctc.example/admin/races/")));
    }

    @Test
    void givenRenderedGraphic_whenFetchingIt_thenPngAndAbsoluteUrlInTheStatus() throws Exception {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcResultPng");
        fixture.match().getRaces().add(fixture.race());
        var ref = RacecastReference.match(fixture.match().getId()).value();
        var raceId = fixture.race().getId();
        mvc.perform(post("/racecast/v1/result").contentType(MediaType.APPLICATION_JSON)
                .content("{\"v\": 1, \"ref\": \"%s\", \"race\": \"%s\", \"entries\": []}".formatted(ref, raceId)));
        var draft = drafts.findByRaceId(raceId).orElseThrow();
        var png = files.store(draft.getId(), draft.getRevision(), new byte[]{(byte) 0x89, 'P', 'N', 'G'});

        try {
            // when / then
            mvc.perform(get("/racecast/v1/result").param("ref", ref).param("race", raceId.toString()))
                    .andExpect(jsonPath("$.graphic_url").value("http://localhost/racecast/v1/graphic/" + draft.getId() + "/1.png"));
            mvc.perform(get("/racecast/v1/graphic/{draft}/1.png", draft.getId()))
                    .andExpect(status().isOk())
                    .andExpect(content().contentType(MediaType.IMAGE_PNG))
                    .andExpect(content().bytes(new byte[]{(byte) 0x89, 'P', 'N', 'G'}));
        } finally {
            java.nio.file.Files.deleteIfExists(png);
        }
    }

    @Test
    void givenUnknownDraftOrRevision_whenFetchingAGraphic_thenNotFoundAsVersionedJson() throws Exception {
        // when / then
        mvc.perform(get("/racecast/v1/graphic/{draft}/1.png", java.util.UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("unknown reference"));
    }

    @Test
    void givenNoDraft_whenAskingForTheStatus_thenNotFoundAsVersionedJson() throws Exception {
        // when / then
        mvc.perform(get("/racecast/v1/result").param("ref", "match-00000000-0000-0000-0000-000000000001").param("race", "r1"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("unknown reference"));
    }
}
