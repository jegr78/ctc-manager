package org.ctc.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RecordedIncident;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.RecordedIncidentRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@AutoConfigureMockMvc
@Tag("integration")
class RecordedIncidentControllerIT {

    @Autowired MockMvc mvc;
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    @Autowired RecordedIncidentRepository incidents;
    @Autowired RaceRepository races;
    @Autowired MatchRepository matches;
    @Autowired MatchdayRepository matchdays;
    @Autowired RaceLineupRepository lineups;
    @Autowired DriverRepository drivers;
    @Autowired SeasonRepository seasons;
    @Autowired TeamRepository teams;

    private TestHelper.SeasonFixture fixture;
    private UUID secondRaceId;
    private Driver driver;
    private String driverLabel;

    @BeforeEach
    void seed() {
        fixture = helper.createFullSeasonFixture("TRC" + UUID.randomUUID().toString().substring(0, 6));
        tx.executeWithoutResult(status -> {
            var race = new Race();
            race.setMatchday(fixture.matchday());
            race.setMatch(matches.findById(fixture.match().getId()).orElseThrow());
            race.setHomeTeamOverride(fixture.awayTeam());
            race.setAwayTeamOverride(fixture.homeTeam());
            secondRaceId = races.save(race).getId();
            String psnId = "Test, Driver <" + UUID.randomUUID().toString().substring(0, 6) + ">";
            driver = drivers.save(new Driver(psnId, psnId));
            lineups.save(new RaceLineup(races.findById(fixture.race().getId()).orElseThrow(), driver, fixture.homeTeam()));
            driverLabel = psnId + " · " + fixture.homeTeam().getShortName();
        });
    }

    @AfterEach
    void cleanUp() {
        tx.executeWithoutResult(status -> {
            helper.deleteSeasonCascade(seasons.findById(fixture.season().getId()).orElseThrow());
            seasons.flush();
            teams.deleteAllById(List.of(fixture.homeTeam().getId(), fixture.awayTeam().getId()));
            drivers.deleteById(driver.getId());
        });
    }

    @Test
    void givenMatchWithoutIncidents_whenOpeningItsPages_thenEachOffersToAddOne() throws Exception {
        // when / then
        for (String path : List.of("/admin/matches/" + fixture.match().getId(), "/admin/races/" + fixture.race().getId())) {
            var section = page(path).select("#incidents");
            assertThat(section.text()).contains("Incidents (0)", "No incidents recorded");
            assertThat(section.select("a[href$=/recorded-incidents/new]")).hasSize(1);
        }
    }

    @Test
    void givenLineup_whenOpeningTheForm_thenRacesTeamsAndDriversOfTheMatchCanBeChosen() throws Exception {
        // when
        var form = page("/admin/races/" + secondRaceId + "/recorded-incidents/new");

        // then
        assertThat(form.select("#raceId option")).hasSize(2);
        assertThat(form.select("#raceId option[selected]").attr("value")).isEqualTo(secondRaceId.toString());
        assertThat(form.select("#reportingTeamId option")).hasSize(3);
        assertThat(form.select("input[name='drivers[0]']").attr("value")).isEqualTo(driverLabel);
        assertThat(form.select("#incident-effect a[href$=/penalties], #incident-effect a[href$=/results]")).hasSize(2);
    }

    @Test
    void givenFilledForm_whenSavingAndAddingAnother_thenTheRaceStaysChosenAndTheMatchShowsBoth() throws Exception {
        // when
        mvc.perform(post(newPath()).param("raceId", secondRaceId.toString()).param("reportingTeamId", fixture.homeTeam().getId().toString())
                        .param("drivers[3]", driverLabel).param("involvedDrivers", "Test Guest\r\n").param("description", "First\r\nreport")
                        .param("decision", "Test verdict").param("decisionDate", "2025-03-30").param("another", "true"))
                .andExpect(redirectedUrl("/admin/races/" + secondRaceId + "/recorded-incidents/new?reportingTeamId=" + fixture.homeTeam().getId()));
        mvc.perform(post(newPath()).param("raceId", fixture.race().getId().toString()).param("description", "Second report"))
                .andExpect(redirectedUrl("/admin/matches/" + fixture.match().getId() + "#incidents"));

        // then
        var stored = stored();
        assertThat(stored).extracting(RecordedIncident::getCaseNumber).containsExactly(1, 2);
        assertThat(stored.getFirst().getInvolvedDrivers()).isEqualTo(driverLabel + "\nTest Guest");
        assertThat(stored.getFirst().getDescription()).isEqualTo("First\nreport");
        var rows = page("/admin/matches/" + fixture.match().getId()).select("[data-testid=recorded-incident]");
        assertThat(rows.eachText()).satisfiesExactly(first -> assertThat(first).contains("Incident 1", "Decided", "First report", driverLabel),
                second -> assertThat(second).contains("Incident 2", "Open", "Second report"));
        assertThat(page("/admin/races/" + fixture.race().getId()).select("[data-testid=recorded-incident]").eachText())
                .as("a race lists its own").singleElement().asString().contains("Incident 2");
    }

    @Test
    void givenInvalidValues_whenSaving_thenTheFormReturnsWithEveryTextAndNothingIsStored() throws Exception {
        // when
        var form = Jsoup.parse(mvc.perform(post(newPath()).param("raceId", secondRaceId.toString()).param("drivers[0]", driverLabel).param("description", " ")
                        .param("decision", "Kept <b>verdict</b>").param("sourceUrl", "http://example.test/plain"))
                .andExpect(status().isOk()).andExpect(model().attributeHasFieldErrors("recordedIncidentForm", "description", "sourceUrl"))
                .andReturn().getResponse().getContentAsString());

        // then
        assertThat(form.select("#decision").val()).isEqualTo("Kept <b>verdict</b>");
        assertThat(form.select("#raceId option[selected]").attr("value")).isEqualTo(secondRaceId.toString());
        assertThat(form.select("input[name='drivers[0]']").hasAttr("checked")).isTrue();
        assertThat(form.select("#description-error").text()).isNotBlank();
        assertThat(stored()).isEmpty();
        mvc.perform(post(newPath()).param("description", "Test report").param("decision", "Test").param("decisionDate", "30.03.2025"))
                .andExpect(status().isOk()).andExpect(model().attributeHasFieldErrors("recordedIncidentForm", "decisionDate"));
    }

    @Test
    void givenStoredIncident_whenEditingAndDeleting_thenTheFormHoldsItAndTheRowGoes() throws Exception {
        // given
        mvc.perform(post(newPath()).param("drivers[0]", driverLabel).param("involvedDrivers", "Test Guest").param("description", "Test report")
                .param("decision", "Test verdict").param("decisionDate", "2025-03-30").param("sourceUrl", "https://example.test/source"));
        var id = stored().getFirst().getId();

        // when
        var form = page("/admin/recorded-incidents/" + id + "/edit");
        mvc.perform(post("/admin/recorded-incidents/" + id).param("raceId", secondRaceId.toString()).param("description", "Changed"))
                .andExpect(redirectedUrl("/admin/matches/" + fixture.match().getId() + "#incidents"));

        // then
        assertThat(form.select("input[name='drivers[0]']").hasAttr("checked")).isTrue();
        assertThat(form.select("#involvedDrivers").val().strip()).as("only the driver outside the lineup").isEqualTo("Test Guest");
        assertThat(form.select("#decisionDate").val()).isEqualTo("2025-03-30");
        assertThat(form.select("button[name=another]")).isEmpty();
        assertThat(form.select("form[action$=/delete]").attr("onsubmit")).contains("confirm");
        assertThat(stored()).singleElement().satisfies(changed -> {
            assertThat(changed.getDescription()).isEqualTo("Changed");
            assertThat(changed.isDecided()).isFalse();
        });
        mvc.perform(post("/admin/recorded-incidents/" + id + "/delete")).andExpect(redirectedUrl("/admin/matches/" + fixture.match().getId() + "#incidents"));
        assertThat(stored()).isEmpty();
        mvc.perform(get("/admin/recorded-incidents/" + id + "/edit")).andExpect(status().isNotFound());
    }

    @Test
    void givenNumberInTheForm_whenSaving_thenItIsUniqueInTheMatchAndTheNextOneFollows() throws Exception {
        // given
        assertThat(page(newPath() + "/new").select("#number").val()).isEqualTo("1");
        mvc.perform(post(newPath()).param("number", "7").param("description", "Seven")).andExpect(status().is3xxRedirection());

        // when / then
        assertThat(page(newPath() + "/new").select("#number").val()).isEqualTo("8");
        for (String number : List.of("7", "0", "10000", "x")) {
            mvc.perform(post(newPath()).param("raceId", secondRaceId.toString()).param("number", number).param("description", "Refused"))
                    .andExpect(status().isOk()).andExpect(model().attributeHasFieldErrors("recordedIncidentForm", "number"));
        }
        mvc.perform(post(newPath()).param("raceId", secondRaceId.toString()).param("number", "2").param("description", "Two")).andExpect(status().is3xxRedirection());
        mvc.perform(post("/admin/recorded-incidents/" + stored().getFirst().getId()).param("raceId", secondRaceId.toString()).param("number", "3").param("description", "Two"))
                .andExpect(status().is3xxRedirection());
        assertThat(stored()).extracting(RecordedIncident::getCaseNumber).containsExactly(3, 7);
    }

    @Test
    void givenHighestNumberTaken_whenRecordingWithoutChoosingOne_thenTheLowestFreeNumberIsUsed() throws Exception {
        // given
        for (String number : List.of("1", "9999")) mvc.perform(post(newPath()).param("number", number).param("description", "Test report"));

        // when
        var offered = page(newPath() + "/new").select("#number").val();
        mvc.perform(post(newPath()).param("description", "Test report")).andExpect(status().is3xxRedirection());

        // then
        assertThat(offered).isEqualTo("2");
        assertThat(stored()).extracting(RecordedIncident::getCaseNumber).containsExactly(1, 2, 9999);
    }

    @Test
    void givenSuggestedNumberTakenMeanwhile_whenSavingWithoutChangingIt_thenTheNextFreeOneIsUsed() throws Exception {
        // given
        mvc.perform(post(newPath()).param("number", "1").param("suggestedNumber", "1").param("description", "First"));

        // when
        mvc.perform(post(newPath()).param("number", "1").param("suggestedNumber", "1").param("description", "Second")).andExpect(status().is3xxRedirection());

        // then
        assertThat(stored()).extracting(RecordedIncident::getCaseNumber).containsExactly(1, 2);
    }

    @Test
    void givenRaceOfAnotherMatch_whenRecording_thenRefusedAtTheRace() throws Exception {
        // given
        UUID other = tx.execute(status -> helper.createRace(fixture.matchday(), helper.createMatch(fixture.matchday(), fixture.awayTeam(), fixture.homeTeam())).getId());

        // when / then
        mvc.perform(post(newPath()).param("raceId", other.toString()).param("description", "Test report"))
                .andExpect(status().isOk()).andExpect(model().attributeHasFieldErrors("recordedIncidentForm", "raceId"));
        assertThat(incidents.existsByRaceId(other)).isFalse();
    }

    @Test
    void givenByeRace_whenRecording_thenTheReasonIsShownWithoutPointingToAField() throws Exception {
        // given
        UUID bye = tx.execute(status -> helper.createRace(fixture.matchday(), helper.createMatch(fixture.matchday(), fixture.homeTeam(), null)).getId());

        // when
        var form = Jsoup.parse(mvc.perform(post("/admin/races/" + bye + "/recorded-incidents").param("description", "Test report"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());

        // then
        assertThat(form.select("[role=alert]").text()).contains("two teams").doesNotContain("marked fields");
    }

    @Test
    void givenTickedDriverWhoLeftTheLineup_whenTheSaveIsRefused_thenHeStaysAsOtherDriver() throws Exception {
        // when
        var form = Jsoup.parse(mvc.perform(post(newPath()).param("drivers[0]", "Test Gone · T-ALF").param("involvedDrivers", "Test Guest").param("description", " "))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());

        // then
        assertThat(form.select("#involvedDrivers").val().lines().map(String::strip)).containsExactly("Test Guest", "Test Gone · T-ALF");
    }

    @Test
    void givenForm_whenReadingItsHints_thenThePublicFieldsAreNamed() throws Exception {
        // when
        var form = page(newPath() + "/new");

        // then
        for (String field : List.of("description", "analysis", "evidenceLinks")) {
            assertThat(form.select("#" + field + "-hint").text()).as(field).contains("website once the incident is decided");
            assertThat(form.select("#" + field).attr("aria-describedby")).contains(field + "-hint");
        }
    }

    @Test
    void givenPlayoffRace_whenRecording_thenTheMatchupPageListsTheIncident() throws Exception {
        // given
        var ids = tx.execute(status -> {
            var playoff = helper.createPlayoffInPhase(seasons.findById(fixture.season().getId()).orElseThrow(), "Test cup", 2);
            var matchup = playoff.getRounds().getFirst().getMatchups().getFirst();
            matchup.setTeam1(fixture.homeTeam());
            matchup.setTeam2(fixture.awayTeam());
            var race = new Race();
            race.setMatchday(matchdays.save(new Matchday(playoff.getPhase(), "Test final", 100)));
            race.setPlayoffMatchup(matchup);
            return List.of(matchup.getId(), races.save(race).getId());
        });

        // when
        mvc.perform(post("/admin/races/" + ids.getLast() + "/recorded-incidents").param("description", "Final report"))
                .andExpect(redirectedUrl("/admin/playoffs/matchup/" + ids.getFirst() + "#incidents"));

        // then
        assertThat(page("/admin/playoffs/matchup/" + ids.getFirst()).select("[data-testid=recorded-incident]").text()).contains("Incident 1", "Final report");
    }

    private String newPath() {
        return "/admin/races/" + fixture.race().getId() + "/recorded-incidents";
    }

    private Document page(String path) throws Exception {
        return Jsoup.parse(mvc.perform(get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private List<RecordedIncident> stored() {
        return incidents.findByRaceIdInOrderByCaseNumberAscIdAsc(List.of(fixture.race().getId(), secondRaceId));
    }
}
