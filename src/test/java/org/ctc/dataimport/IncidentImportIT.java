package org.ctc.dataimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RecordedIncident;
import org.ctc.domain.repository.MatchRepository;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@AutoConfigureMockMvc
@Tag("integration")
class IncidentImportIT {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired MockMvc mvc;
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    @Autowired RecordedIncidentRepository incidents;
    @Autowired RaceRepository races;
    @Autowired MatchRepository matches;
    @Autowired SeasonRepository seasons;
    @Autowired TeamRepository teams;

    private TestHelper.SeasonFixture fixture;
    private UUID secondRaceId;
    private String source;

    @BeforeEach
    void seed() {
        String prefix = "TII" + UUID.randomUUID().toString().substring(0, 6);
        fixture = helper.createFullSeasonFixture(prefix);
        source = "https://example.test/" + prefix + "/";
        secondRaceId = tx.execute(status -> {
            races.findById(fixture.race().getId()).orElseThrow().setDateTime(Instant.parse("2035-01-01T19:00:00Z"));
            var race = new Race();
            race.setMatchday(fixture.matchday());
            race.setMatch(matches.findById(fixture.match().getId()).orElseThrow());
            race.setHomeTeamOverride(fixture.awayTeam());
            race.setAwayTeamOverride(fixture.homeTeam());
            return races.save(race).getId();
        });
    }

    @AfterEach
    void cleanUp() {
        tx.executeWithoutResult(status -> {
            helper.deleteSeasonCascade(seasons.findById(fixture.season().getId()).orElseThrow());
            seasons.flush();
            teams.deleteAllById(List.of(fixture.homeTeam().getId(), fixture.awayTeam().getId()));
        });
    }

    @Test
    void givenTwoIncidents_whenImportingTwice_thenTheSecondImportUpdatesInsteadOfAdding() throws Exception {
        // given
        String first = file(entry(1).put("decision", "Test verdict\n- item").put("decisionDate", "2025-03-30").put("reportingTeam", fixture.homeTeam().getName()), entry(2));

        // when
        var preview = preview(first);
        assertThat(stored()).as("a preview stores nothing").isEmpty();
        save(first, preview);

        // then
        assertThat(rows(preview)).allSatisfy(row -> assertThat(row).contains("New", fixture.homeTeam().getShortName()));
        assertThat(stored()).extracting(RecordedIncident::getCaseNumber).containsExactly(1, 2);
        assertThat(stored()).extracting(incident -> incident.getRace().getId()).containsExactly(fixture.race().getId(), secondRaceId);
        assertThat(stored().getFirst().getDecision()).isEqualTo("Test verdict\n- item");

        // when
        String second = file(entry(1).put("decision", "Test correction"), entry(2));
        var again = preview(second);
        save(second, again);

        // then
        assertThat(rows(again).getFirst()).contains("Update", "Decision, Decision date (removed)").contains("Reporting team (removed)");
        assertThat(rows(again).getLast()).contains("Unchanged");
        assertThat(stored()).hasSize(2);
        assertThat(stored().getFirst().getDecision()).isEqualTo("Test correction");
    }

    @Test
    void givenSwappedTeamsOtherCaseAndFullNames_whenPreviewing_thenTheMatchIsFound() throws Exception {
        // given
        var entry = entry(2).put("match", (fixture.awayTeam().getName() + "  V  " + fixture.homeTeam().getShortName()).toLowerCase(java.util.Locale.ROOT))
                .put("season", fixture.season().getDisplayLabel()).put("matchday", " " + fixture.matchday().getLabel().toUpperCase(java.util.Locale.ROOT));

        // when / then
        assertThat(rows(preview(file(entry)))).singleElement().asString().contains("New", "Race 2");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "season | Unknown | No season", "matchday | Unknown | no matchday", "match | AAA vs BBB | No such match", "match | AAA | No such match",
            "race | 3 | no race 3", "race | | has 2 races", "race | x | number from 1", "description | | description", "decisionDate | 2025-02-30 | decisionDate",
            "sourceLink | javascript:alert(1) | sourceLink", "sourceLink | | reference", "reportingTeam | Other | reporting team", "verdict | x | Unknown field"})
    void givenOneWrongEntry_whenPreviewing_thenItIsNamedAndNothingCanBeStored(String field, String value, String problem) throws Exception {
        // given
        var wrong = entry(2);
        if (value == null) wrong.remove(field);
        else if (value.matches("\\d")) wrong.put(field, Integer.parseInt(value));
        else wrong.put(field, value);
        String file = file(entry(1), wrong);

        // when
        var preview = preview(file);

        // then
        assertThat(rows(preview).getFirst()).contains("New");
        assertThat(rows(preview).getLast()).contains("Problem").containsIgnoringCase(problem);
        assertThat(preview.select("form[action$=/save]")).isEmpty();
        mvc.perform(multipart("/admin/import/incidents/save").param("json", file).param("fingerprint", "x")).andExpect(status().isOk());
        assertThat(stored()).isEmpty();
    }

    @Test
    void givenChangedLeagueDataSinceThePreview_whenSaving_thenTheNewPreviewIsShownFirst() throws Exception {
        // given
        String file = file(entry(1));
        String fingerprint = preview(file).select("input[name=fingerprint]").val();
        tx.executeWithoutResult(status -> {
            var byHand = new RecordedIncident();
            byHand.setRace(races.findById(fixture.race().getId()).orElseThrow());
            byHand.setCaseNumber(1);
            byHand.setDescription("By hand");
            byHand.setSourceUrl(source + 1);
            incidents.save(byHand);
        });

        // when
        var shown = Jsoup.parse(mvc.perform(multipart("/admin/import/incidents/save").param("json", file).param("fingerprint", fingerprint))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());

        // then
        assertThat(rows(shown)).as("an incident entered by hand with the same source is updated").singleElement().asString().contains("Update", "Description");
        assertThat(stored()).singleElement().satisfies(incident -> assertThat(incident.getDescription()).isEqualTo("By hand"));
        save(file, shown);
        assertThat(stored()).singleElement().satisfies(incident -> assertThat(incident.getDescription()).isEqualTo("Test report 1"));
    }

    @Test
    void givenSharedSource_whenPreviewing_thenOnlyOwnReferencesAreAccepted() throws Exception {
        // when / then
        assertThat(rows(preview(file(entry(1), entry(2).put("sourceLink", source + 1)))).getLast()).contains("same reference");
        assertThat(rows(preview(file(entry(1), entry(2).put("sourceLink", source + 1).put("reference", source + "own"))))).allMatch(row -> row.contains("New"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"{ | not valid JSON", "[] | one JSON object", "{} | incidents", "{\"incidents\":[]} | incidents", "{\"incidents\":[1]} {} | not valid JSON"})
    void givenUnreadableFile_whenPreviewing_thenTheReasonIsShown(String file, String reason) throws Exception {
        // when / then
        assertThat(preview(file).select(".alert-error").text()).contains(reason);
    }

    @Test
    void givenTooLargeOrTooLongFile_whenPreviewing_thenRefused() throws Exception {
        // given
        String large = file(entry(1).put("description", "x".repeat(1024 * 1024)));
        var many = JSON.createObjectNode();
        var list = many.putArray("incidents");
        for (int index = 0; index < 501; index++) list.addObject();

        // when / then
        assertThat(preview(large).select(".alert-error").text()).contains("larger than 1 MB");
        assertThat(preview(many.toString()).select(".alert-error").text()).contains("more than 500");
    }

    private ObjectNode entry(int race) {
        var entry = JSON.createObjectNode().put("season", fixture.season().getName()).put("matchday", fixture.matchday().getLabel())
                .put("match", fixture.homeTeam().getShortName() + " vs " + fixture.awayTeam().getShortName()).put("race", race)
                .put("description", "Test report " + race).put("sourceLink", source + race);
        entry.putArray("involvedDrivers").add("Test Driver · T-ALF").add("Test, Other");
        entry.putArray("evidenceLinks").add("https://example.test/clip");
        return entry;
    }

    private static String file(ObjectNode... entries) throws Exception {
        var root = JSON.createObjectNode();
        ArrayNode list = root.putArray("incidents");
        for (var entry : entries) list.add(entry);
        return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(root);
    }

    private Document preview(String json) throws Exception {
        var file = new MockMultipartFile("file", "incidents.json", "application/json", json.getBytes(StandardCharsets.UTF_8));
        return Jsoup.parse(mvc.perform(multipart("/admin/import/incidents/preview").file(file)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private void save(String json, Document preview) throws Exception {
        mvc.perform(multipart("/admin/import/incidents/save").param("json", json.replace("\n", "\r\n"))
                .param("fingerprint", preview.select("input[name=fingerprint]").val())).andExpect(redirectedUrl("/admin/import/incidents"));
    }

    private static List<String> rows(Document preview) {
        return preview.select("[data-testid=incident-row]").eachText();
    }

    private List<RecordedIncident> stored() {
        return incidents.findByRaceIdInOrderByCaseNumberAscIdAsc(List.of(fixture.race().getId(), secondRaceId));
    }
}
