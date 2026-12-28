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
import java.util.stream.IntStream;
import org.ctc.TestHelper;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RecordedIncident;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.MatchdayRepository;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@AutoConfigureMockMvc
@Tag("integration")
class IncidentImportIT {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired MockMvc mvc;
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;
    @Autowired RecordedIncidentRepository incidents;
    @Autowired RaceRepository races;
    @Autowired MatchRepository matches;
    @Autowired MatchdayRepository matchdays;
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
            "sourceLink | javascript:alert(1) | sourceLink", "sourceLink | | reference", "reportingTeam | Other | reporting team", "verdict | x | Unknown field",
            "number | 0 | number", "number | x | number"})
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

    @Test
    void givenNumbersInTheFile_whenImporting_thenTheyArePreviewedKeptAndMayBeSwapped() throws Exception {
        // given
        String first = file(entry(1).put("number", 2), entry(2).put("number", 1), entry(1).put("sourceLink", source + "third"));
        var preview = preview(first);
        assertThat(rows(preview)).satisfiesExactly(row -> assertThat(row).contains("Incident 2"), row -> assertThat(row).contains("Incident 1"), row -> assertThat(row).contains("Incident 3"));
        save(first, preview);
        assertThat(stored()).extracting(RecordedIncident::getSourceUrl).containsExactly(source + 2, source + 1, source + "third");

        // when
        String swapped = file(entry(1).put("number", 1), entry(2).put("number", 2));
        var again = preview(swapped);
        save(swapped, again);

        // then
        assertThat(rows(again)).allSatisfy(row -> assertThat(row).contains("Update", "Number"));
        assertThat(stored()).extracting(RecordedIncident::getSourceUrl).containsExactly(source + 1, source + 2, source + "third");
        assertThat(rows(preview(file(entry(1), entry(2))))).as("an entry without a number keeps the stored one").allMatch(row -> row.contains("Unchanged"));
    }

    @Test
    void givenNumberThatAnotherIncidentHas_whenPreviewing_thenItIsAProblem() throws Exception {
        // given
        String stored = file(entry(1).put("number", 4));
        save(stored, preview(stored));

        // when / then
        assertThat(rows(preview(file(entry(2).put("number", 4))))).as("a stored incident").singleElement().asString().contains("Problem", "number 4");
        assertThat(rows(preview(file(entry(2).put("number", 5), entry(2).put("number", 5).put("sourceLink", source + "x")))).getLast()).as("another entry").contains("Problem", "number 5");
        assertThat(rows(preview(file(entry(1), entry(2).put("number", 4)))).getLast()).as("an entry that keeps its number").contains("Problem", "number 4");
    }

    @Test
    void givenHighestNumberTaken_whenImportingWithoutANumber_thenTheLowestFreeNumberIsPreviewedAndStored() throws Exception {
        // given
        String stored = file(entry(1).put("number", 9999));
        save(stored, preview(stored));
        String next = file(entry(2));

        // when
        var preview = preview(next);
        save(next, preview);

        // then
        assertThat(rows(preview)).singleElement().asString().contains("New", "Incident 1");
        assertThat(stored()).extracting(RecordedIncident::getCaseNumber).containsExactly(1, 9999);
    }

    @Test
    void givenMatchWithoutAFreeNumber_whenPreviewing_thenItIsAProblem() throws Exception {
        // given
        jdbc.batchUpdate("INSERT INTO recorded_incidents (id, race_id, case_number, description, created_at, updated_at) VALUES (?, ?, ?, 'Test report', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                IntStream.rangeClosed(1, 9999).boxed().toList(), 1000, (statement, number) -> {
                    statement.setObject(1, UUID.randomUUID());
                    statement.setObject(2, fixture.race().getId());
                    statement.setInt(3, number);
                });

        // when / then
        assertThat(rows(preview(file(entry(1))))).singleElement().asString().contains("Problem", "no free number");
        var refused = mvc.perform(MockMvcRequestBuilders.post("/admin/races/" + fixture.race().getId() + "/recorded-incidents").param("description", "Test report"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(Jsoup.parse(refused).select("#number-error").text()).contains("no free number");
    }

    @Test
    void givenIncidentImportedByItsSource_whenAReferenceIsAdded_thenItIsUpdatedAndAForeignOneIsAProblem() throws Exception {
        // given
        String bySource = file(entry(1));
        save(bySource, preview(bySource));
        String byReference = file(entry(1).put("reference", "Test-1"));

        // when
        var preview = preview(byReference);
        save(byReference, preview);

        // then
        assertThat(rows(preview)).singleElement().asString().contains("Update", "Reference");
        assertThat(stored()).hasSize(1);
        assertThat(rows(preview(file(entry(1).put("reference", "Test-2"))))).singleElement().asString().contains("Problem", "Test-1");
        assertThat(rows(preview(bySource))).as("back to the source link alone").singleElement().asString().contains("Problem", "Test-1");
    }

    @Test
    void givenTextChangedSinceThePreview_whenSaving_thenItIsNotOverwrittenUnseen() throws Exception {
        // given
        String first = file(entry(1).put("decision", "First"));
        save(first, preview(first));
        String second = file(entry(1).put("decision", "Second"));
        String fingerprint = preview(second).select("input[name=fingerprint]").val();
        tx.executeWithoutResult(status -> incidents.findById(stored().getFirst().getId()).orElseThrow().setDecision("Edited meanwhile"));

        // when
        mvc.perform(multipart("/admin/import/incidents/save").param("json", second).param("fingerprint", fingerprint)).andExpect(status().isOk());

        // then
        assertThat(stored().getFirst().getDecision()).isEqualTo("Edited meanwhile");
    }

    @Test
    void givenEntry_whenPreviewing_thenRaceDriversLocationAndDecisionCanBeChecked() throws Exception {
        // when
        String row = rows(preview(file(entry(1).put("location", "Lap 9").put("decision", "Test verdict")))).getFirst();

        // then
        assertThat(row).contains("Race 1", "01 Jan 2035 19:00 UTC", "Test Driver · T-ALF", "Lap 9", "Test verdict", "Test report 1");
    }

    @Test
    void givenFileWithByteOrderMarkOrOtherEncoding_whenPreviewing_thenTheFirstIsReadAndTheSecondRefused() throws Exception {
        // when / then
        assertThat(rows(preview("\uFEFF" + file(entry(1))))).hasSize(1);
        var file = new MockMultipartFile("file", "incidents.json", "application/json", file(entry(1).put("description", "\u00FC")).getBytes(StandardCharsets.ISO_8859_1));
        var refused = Jsoup.parse(mvc.perform(multipart("/admin/import/incidents/preview").file(file)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(refused.select(".alert-error").text()).contains("UTF-8");
    }

    @Test
    void givenSecondSeasonWithTheName_whenPreviewing_thenTheLabelIsAskedFor() throws Exception {
        // given
        var second = helper.createSeason(fixture.season().getName(), 2027, 2);
        try {
            // when / then
            assertThat(rows(preview(file(entry(1))))).singleElement().asString().contains("Several seasons");
            assertThat(rows(preview(file(entry(1).put("season", fixture.season().getDisplayLabel()))))).singleElement().asString().contains("New");
        } finally {
            tx.executeWithoutResult(status -> helper.deleteSeasonCascade(seasons.findById(second.getId()).orElseThrow()));
        }
    }

    @Test
    void givenParentOfOneTeam_whenPreviewing_thenItsTeamReported() throws Exception {
        // given
        var parent = helper.createTeam("Test parent " + fixture.season().getName(), "P" + fixture.season().getName());
        try {
            tx.executeWithoutResult(status -> teams.findById(fixture.awayTeam().getId()).orElseThrow().setParentTeam(teams.findById(parent.getId()).orElseThrow()));
            String file = file(entry(1).put("reportingTeam", parent.getName()));

            // when
            save(file, preview(file));

            // then
            tx.executeWithoutResult(status -> assertThat(stored().getFirst().getReportingTeam().getId()).isEqualTo(fixture.awayTeam().getId()));
        } finally {
            tx.executeWithoutResult(status -> teams.findById(fixture.awayTeam().getId()).orElseThrow().setParentTeam(null));
            tx.executeWithoutResult(status -> incidents.deleteAll(incidents.findByRaceMatchdayPhaseSeasonId(fixture.season().getId())));
            teams.deleteById(parent.getId());
        }
    }

    @Test
    void givenPlayoffOfTwoRaces_whenImporting_thenTheRoundOrTheMatchdayNamesTheRace() throws Exception {
        // given
        var final2 = tx.execute(status -> {
            var playoff = helper.createPlayoffInPhase(seasons.findById(fixture.season().getId()).orElseThrow(), "Test cup", 2);
            var round = playoff.getRounds().getFirst();
            round.setLabel("Test Final");
            round.setBestOfLegs(2);
            var matchup = round.getMatchups().getFirst();
            matchup.setTeam1(fixture.homeTeam());
            matchup.setTeam2(fixture.awayTeam());
            UUID last = null;
            for (int number = 1; number <= 2; number++) {
                var race = new Race();
                race.setMatchday(matchdays.save(new Matchday(playoff.getPhase(), "Test Final - Race " + number, 100 + number)));
                race.setPlayoffMatchup(matchup);
                last = races.save(race).getId();
            }
            return last;
        });
        String byRound = file(entry(2).put("matchday", "test final"));

        // when
        var preview = preview(byRound);
        save(byRound, preview);

        // then
        assertThat(rows(preview)).singleElement().asString().contains("Test Final - Race 2");
        assertThat(incidents.existsByRaceId(final2)).isTrue();
        var byDay = entry(2).put("matchday", "Test Final - Race 2");
        byDay.remove("race");
        assertThat(rows(preview(file(byDay)))).singleElement().asString().contains("Unchanged");
        assertThat(rows(preview(file(entry(1).put("matchday", "Test Final - Race 2"))))).singleElement().asString().contains("no race 1");
    }

    @Test
    void givenEntryMappedToAnotherMatch_whenImportingAgain_thenTheIncidentMovesWithANumberOfThatMatch() throws Exception {
        // given
        String first = file(entry(1), entry(2));
        save(first, preview(first));
        var other = tx.execute(status -> {
            var day = helper.createMatchday(fixture.season(), "Test other day", 2);
            return helper.createRace(day, helper.createMatch(day, fixture.homeTeam(), fixture.awayTeam())).getId();
        });
        var moved = entry(2).put("matchday", "Test other day");
        moved.remove("race");
        String second = file(entry(1), moved);

        // when
        var preview = preview(second);
        save(second, preview);

        // then
        assertThat(rows(preview).getLast()).contains("Update", "Race", "Incident 1");
        assertThat(incidents.findByRaceIdInOrderByCaseNumberAscIdAsc(List.of(other))).singleElement()
                .satisfies(incident -> assertThat(incident.getCaseNumber()).isEqualTo(1));
        assertThat(stored()).hasSize(1);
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
