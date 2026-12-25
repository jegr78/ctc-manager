package org.ctc.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.service.RaceService;
import org.ctc.live.LiveEntryService;
import org.ctc.live.LiveEntryService.LiveEntryRow;
import org.ctc.live.LiveMode;
import org.ctc.live.LiveScoreService;
import org.ctc.live.LiveTelemetryFixtures;
import org.ctc.live.LiveTelemetryMemory;
import org.ctc.racecast.RacecastQualifyingMemory;
import org.ctc.racecast.RacecastReference;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

@CtcDevSpringBootContext
@AutoConfigureMockMvc
@Tag("integration")
@Transactional
class LiveEntryControllerIT {

    @Autowired MockMvc mvc;
    @Autowired TestHelper helper;
    @Autowired RaceRepository races;
    @Autowired RaceLineupRepository lineups;
    @Autowired RaceService raceService;
    @Autowired LiveEntryService entries;
    @Autowired LiveTelemetryMemory telemetry;
    @Autowired LiveScoreService scores;
    @Autowired RacecastQualifyingMemory qualifying;
    @Autowired org.ctc.domain.repository.MatchRepository matches;
    @PersistenceContext EntityManager entityManager;

    Race first;
    UUID matchId;
    Driver home1;
    Driver home2;
    Driver away1;
    Driver away2;
    String homeShort;
    String awayShort;

    @BeforeEach
    void pairing() {
        var prefix = "Test_LiveEntry" + UUID.randomUUID().toString().substring(0, 6);
        var fixture = helper.createFullSeasonFixture(prefix);
        homeShort = fixture.homeTeam().getShortName();
        awayShort = fixture.awayTeam().getShortName();
        first = fixture.race();
        matchId = fixture.match().getId();
        first.setDateTime(Instant.parse("2026-12-01T20:00:00Z"));
        var second = helper.createRace(fixture.matchday(), fixture.match());
        second.setHomeTeamOverride(fixture.awayTeam());
        second.setAwayTeamOverride(fixture.homeTeam());
        second.setDateTime(Instant.parse("2026-12-08T20:00:00Z"));
        races.save(first);
        races.save(second);
        fixture.match().getRaces().add(first);
        fixture.match().getRaces().add(second);
        home1 = helper.createDriver(prefix + "_H1", "H1");
        home2 = helper.createDriver(prefix + "_H2", "H2");
        away1 = helper.createDriver(prefix + "_A1", "A1");
        away2 = helper.createDriver(prefix + "_A2", "A2");
        lineups.save(new RaceLineup(first, home1, fixture.homeTeam()));
        lineups.save(new RaceLineup(first, home2, fixture.homeTeam()));
        lineups.save(new RaceLineup(first, away1, fixture.awayTeam()));
        lineups.save(new RaceLineup(first, away2, fixture.awayTeam()));
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    void givenLeg_whenOpeningLivePage_thenLineupDriversAndChatLineShown() throws Exception {
        // given
        telemetry.remember(first.getId(), Map.of(home1.getId(), 1, away1.getId(), 2), Set.of(), false, null);

        // when / then
        mvc.perform(get(path()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(home1.getPsnId())))
                .andExpect(content().string(containsString(away2.getPsnId())))
                .andExpect(content().string(containsString(">telemetry<")))
                .andExpect(content().string(containsString(">no sender<")))
                .andExpect(content().string(containsString(
                        "Provisional: " + homeShort + " 20 : 17 " + awayShort + " · Race 1 · Total 20 : 17")))
                .andExpect(content().string(containsString("Telemetry 0 s ago")));
    }

    @Test
    void givenTelemetryMode_whenOpeningLivePage_thenOnlyNoSenderRacePositionsEditable() throws Exception {
        // given
        LiveTelemetryFixtures.rememberAt(telemetry, first.getId(), Map.of(away2.getId(), 3), Instant.now().minusSeconds(60));
        telemetry.remember(first.getId(), Map.of(home1.getId(), 1, away1.getId(), 2), Set.of(), false, null);

        // when
        var html = mvc.perform(get(path())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        // then
        assertThat(raceInput(html, home1)).as("a telemetry row keeps its race position read-only").contains("readonly");
        assertThat(raceInput(html, home2)).as("a row without sender takes a race position").doesNotContain("readonly");
        assertThat(raceInput(html, away2)).as("a row whose telemetry is stale takes a race position")
                .doesNotContain("readonly");
        assertThat(html).as("the stale row is labelled stale").contains(">telemetry · stale<");
    }

    @Test
    void givenNoSenderEntryCollidesWithTelemetry_whenOpeningLivePage_thenShiftMarkerOnlyForThatRow() throws Exception {
        // given
        entries.save(first.getId(), 0, LiveMode.TELEMETRY, List.of(
                new LiveEntryRow(home1.getId(), 3, null, false), new LiveEntryRow(home2.getId(), 1, null, false)));
        telemetry.remember(first.getId(), Map.of(home1.getId(), 1, away1.getId(), 2), Set.of(), false, null);

        // when / then
        mvc.perform(get(path())).andExpect(status().isOk())
                .andExpect(content().string(containsString("P1 → P3")))
                .andExpect(content().string(not(containsString("P3 → P1"))));
    }

    @Test
    void givenTelemetryMode_whenSavingPositionsForTelemetryRows_thenOnlyEditableRowsStored() throws Exception {
        // given
        LiveTelemetryFixtures.rememberAt(telemetry, first.getId(), Map.of(away2.getId(), 4), Instant.now().minusSeconds(60));
        telemetry.remember(first.getId(), Map.of(home1.getId(), 1, away1.getId(), 2), Set.of(), false, null);
        var form = new LinkedMultiValueMap<String, String>();
        form.add("revision", "0");
        form.add("mode", "TELEMETRY");
        var drivers = List.of(home1, away1, home2, away2);
        var typed = List.of(2, 1, 3, 4);
        for (int i = 0; i < drivers.size(); i++) {
            form.add("rows[" + i + "].driverId", drivers.get(i).getId().toString());
            form.add("rows[" + i + "].racePosition", typed.get(i).toString());
        }

        // when
        mvc.perform(post(path()).params(form)).andExpect(status().is3xxRedirection());

        // then
        var stored = entries.stored(first.getId()).orElseThrow().rows();
        assertThat(stored.get(home1.getId()).racePosition()).as("a fresh telemetry row stores no race position").isNull();
        assertThat(stored.get(away1.getId()).racePosition()).isNull();
        assertThat(stored.get(home2.getId()).racePosition()).as("a row without sender stores its position").isEqualTo(3);
        assertThat(stored.get(away2.getId()).racePosition()).as("a stale telemetry row stores its position").isEqualTo(4);
        assertThat(scores.leg(first.getId()).rows()).filteredOn(row -> row.driverId().equals(away2.getId()))
                .extracting(LiveScoreService.Row::source).as("the stale driver now resolves as entered without sender")
                .containsExactly(org.ctc.live.LivePositionResolver.LiveSource.NO_SENDER);
    }

    @Test
    void givenValidForm_whenSaving_thenRedirectWithSuccessAndRevisionRaised() throws Exception {
        // given
        var form = form(0, "MANUAL");
        form.add("fastestLapDriverId", away1.getId().toString());

        // when / then
        mvc.perform(post(path()).params(form))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(path()))
                .andExpect(flash().attribute("successMessage", "Live positions saved."));
        var stored = entries.stored(first.getId()).orElseThrow();
        assertThat(stored.revision()).as("the first save raises the revision to 1").isEqualTo(1);
        assertThat(stored.mode()).isEqualTo(LiveMode.MANUAL);
        assertThat(stored.rows().get(home1.getId()).racePosition()).isEqualTo(2);
        assertThat(stored.rows().get(home1.getId()).qualiPosition()).isEqualTo(1);
        assertThat(stored.rows().get(away1.getId()).fastestLap()).as("the chosen driver holds the fastest lap").isTrue();
        assertThat(stored.rows().get(home1.getId()).fastestLap()).isFalse();
    }

    @Test
    void givenStaleRevision_whenSaving_thenErrorMessageAndInputsKept() throws Exception {
        // given
        entries.save(first.getId(), 0, LiveMode.MANUAL, List.of(new LiveEntryRow(home1.getId(), 1, null, false)));
        var form = form(0, "MANUAL");

        // when / then
        mvc.perform(post(path()).params(form))
                .andExpect(status().isConflict())
                .andExpect(content().string(containsString("The live positions changed meanwhile")))
                .andExpect(content().string(containsString("value=\"4\"")));
        assertThat(entries.stored(first.getId()).orElseThrow().rows().get(home1.getId()).racePosition())
                .as("the stale form leaves the stored entry unchanged").isEqualTo(1);
    }

    @Test
    void givenDuplicateRacePosition_whenSaving_thenBadRequestWithMessageAndInputsKept() throws Exception {
        // given
        var form = form(0, "MANUAL");
        form.set("rows[1].racePosition", "2");

        // when / then
        mvc.perform(post(path()).params(form))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("Race positions must be unique")))
                .andExpect(content().string(containsString("value=\"4\"")));
        assertThat(entries.stored(first.getId())).as("an invalid form stores nothing").isEmpty();
    }

    @Test
    void givenPositionOutOfRange_whenSaving_thenBadRequest() throws Exception {
        // given
        var form = form(0, "MANUAL");
        form.set("rows[3].racePosition", "13");

        // when / then
        mvc.perform(post(path()).params(form)).andExpect(status().isBadRequest());
    }

    @Test
    void givenSavedResults_whenSavingLivePositions_thenConflict() throws Exception {
        // given
        saveResults();

        // when / then
        mvc.perform(post(path()).params(form(0, "MANUAL")))
                .andExpect(status().isConflict())
                .andExpect(content().string(containsString("/admin/races/" + first.getId() + "/results")));
    }

    @Test
    void givenTelemetry_whenTakingOver_thenModeManualWithCurrentPositions() throws Exception {
        // given
        entries.save(first.getId(), 0, LiveMode.TELEMETRY, List.of(new LiveEntryRow(away2.getId(), null, 2, false)));
        telemetry.remember(first.getId(),
                Map.of(home1.getId(), 1, away1.getId(), 2, home2.getId(), 3, away2.getId(), 4), Set.of(), true, home1.getId());
        var before = scores.leg(first.getId()).legPoints();

        // when / then
        mvc.perform(post(path() + "/take-over"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(path()))
                .andExpect(flash().attributeExists("successMessage"));
        var stored = entries.stored(first.getId()).orElseThrow();
        assertThat(stored.mode()).isEqualTo(LiveMode.MANUAL);
        assertThat(stored.revision()).isEqualTo(2);
        assertThat(stored.rows().get(home1.getId()).racePosition()).isEqualTo(1);
        assertThat(stored.rows().get(away1.getId()).racePosition()).isEqualTo(2);
        assertThat(stored.rows().get(home2.getId()).racePosition()).isEqualTo(3);
        assertThat(stored.rows().get(away2.getId()).racePosition()).isEqualTo(4);
        assertThat(stored.rows().get(away2.getId()).qualiPosition()).as("the qualifying position is copied").isEqualTo(2);
        assertThat(stored.rows().get(home1.getId()).fastestLap())
                .as("telemetry's fastest driver becomes the stored fastest lap").isTrue();
        assertThat(stored.rows().values()).filteredOn(LiveEntryRow::fastestLap).as("one stored fastest lap").hasSize(1);
        assertThat(scores.leg(first.getId()).legPoints()).as("take-over keeps the leg points").containsExactly(before);
    }

    @Test
    void givenStaleAndFreshDriverShareAPosition_whenTakingOver_thenFreshKeepsItAndOtherIsNamed() throws Exception {
        // given
        LiveTelemetryFixtures.rememberAt(telemetry, first.getId(), Map.of(home1.getId(), 3), Instant.now().minusSeconds(60));
        telemetry.remember(first.getId(), Map.of(away1.getId(), 1, home2.getId(), 2, away2.getId(), 3), Set.of(), false, null);

        // when / then
        mvc.perform(post(path() + "/take-over"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("successMessage", "Took over the current order in manual mode. "
                        + "Enter the race position of " + home1.getPsnId() + ", another driver holds it too."));
        var stored = entries.stored(first.getId()).orElseThrow();
        assertThat(stored.mode()).isEqualTo(LiveMode.MANUAL);
        assertThat(stored.rows().get(away2.getId()).racePosition()).as("the fresh driver keeps P3").isEqualTo(3);
        assertThat(stored.rows().get(away1.getId()).racePosition()).isEqualTo(1);
        assertThat(stored.rows().get(home2.getId()).racePosition()).isEqualTo(2);
        assertThat(stored.rows().get(home1.getId())).as("the stale driver has nothing to store").isNull();
    }

    @Test
    void givenQualifyingPositionReportedTwice_whenTakingOver_thenOnlyOneDriverKeepsIt() throws Exception {
        // given
        telemetry.remember(first.getId(), Map.of(home1.getId(), 1, away1.getId(), 2), Set.of(), false, null);
        qualifying.remember(RacecastReference.match(matchId).value(), first.getId(),
                Map.of(home1.getId(), 1, away1.getId(), 1));

        // when / then
        mvc.perform(post(path() + "/take-over"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("successMessage", "Took over the current order in manual mode. "
                        + "Enter the qualifying position of " + away1.getPsnId() + ", another driver holds it too."));
        var rows = entries.stored(first.getId()).orElseThrow().rows();
        assertThat(rows.get(home1.getId()).qualiPosition()).isEqualTo(1);
        assertThat(rows.get(away1.getId()).qualiPosition()).as("the second driver's position stays empty").isNull();
        assertThat(rows.get(away1.getId()).racePosition()).as("his race position is still copied").isEqualTo(2);
    }

    @Test
    void givenSavedResults_whenTakingOver_thenErrorFlash() throws Exception {
        // given
        saveResults();

        // when / then
        mvc.perform(post(path() + "/take-over"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("errorMessage",
                        "This race already has results. Change them in the results editor."));
    }

    @Test
    void givenSavedResults_whenOpeningLivePage_thenReadOnlyRowsWithResultsLink() throws Exception {
        // given
        saveResults();

        // when / then
        mvc.perform(get(path())).andExpect(status().isOk())
                .andExpect(content().string(containsString(home1.getPsnId())))
                .andExpect(content().string(containsString("/admin/races/" + first.getId() + "/results")))
                .andExpect(content().string(not(containsString("id=\"live-form\""))));
    }

    @Test
    void givenTelemetry_whenPollingState_thenJsonCarriesRowsAndChatLine() throws Exception {
        // given
        telemetry.remember(first.getId(), Map.of(home1.getId(), 1, away1.getId(), 2), Set.of(), false, null);

        // when / then
        mvc.perform(get(path() + "/state.json"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.chatLine").value(
                        "Provisional: " + homeShort + " 20 : 17 " + awayShort + " · Race 1 · Total 20 : 17"))
                .andExpect(jsonPath("$.rows[0].driverId").value(home1.getId().toString()))
                .andExpect(jsonPath("$.rows[0].sourceLabel").value("telemetry"))
                .andExpect(jsonPath("$.legPoints[0]").value(20));
    }

    @Test
    void givenBroadcastableLeg_whenOpeningRaceAndMatchDetail_thenLivePositionsLinkShown() throws Exception {
        // when / then
        var link = "href=\"/admin/races/" + first.getId() + "/live\"";
        mvc.perform(get("/admin/races/{id}", first.getId())).andExpect(status().isOk())
                .andExpect(content().string(containsString(link)));
        mvc.perform(get("/admin/matches/{id}", matchId)).andExpect(status().isOk())
                .andExpect(content().string(containsString(link)));
    }

    @Test
    void givenWalkoverLeg_whenOpeningRaceAndMatchDetail_thenNoLivePositionsLink() throws Exception {
        // given
        var match = matches.findById(matchId).orElseThrow();
        match.setWalkoverTeam(match.getHomeTeam());
        matches.saveAndFlush(match);
        entityManager.clear();

        // when / then
        var link = "/admin/races/" + first.getId() + "/live";
        mvc.perform(get("/admin/races/{id}", first.getId())).andExpect(status().isOk())
                .andExpect(content().string(not(containsString(link))));
        mvc.perform(get("/admin/matches/{id}", matchId)).andExpect(status().isOk())
                .andExpect(content().string(not(containsString(link))));
    }

    private void saveResults() {
        raceService.saveResults(first.getId(), List.of(
                new RaceService.RaceResultData(home1.getId(), home1.getPsnId(), null, 1, 1, false),
                new RaceService.RaceResultData(away1.getId(), away1.getPsnId(), null, 2, 2, false)));
        entityManager.flush();
        entityManager.clear();
    }

    private String path() {
        return "/admin/races/" + first.getId() + "/live";
    }

    private MultiValueMap<String, String> form(int revision, String mode) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("revision", Integer.toString(revision));
        form.add("mode", mode);
        var drivers = List.of(home1, away1, home2, away2);
        for (int i = 0; i < drivers.size(); i++) {
            form.add("rows[" + i + "].driverId", drivers.get(i).getId().toString());
            form.add("rows[" + i + "].racePosition", Integer.toString(i == 0 ? 2 : i == 1 ? 1 : i + 1));
            form.add("rows[" + i + "].qualiPosition", Integer.toString(i + 1));
        }
        return form;
    }

    private static String raceInput(String html, Driver driver) {
        int id = html.indexOf("id=\"race-position-" + driver.getId() + "\"");
        assertThat(id).as("the page has a race position input for " + driver.getPsnId()).isNotNegative();
        int start = html.lastIndexOf("<input", id);
        return html.substring(start, html.indexOf('>', id));
    }
}
