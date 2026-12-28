package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.ctc.admin.dto.MatchdayGraphicData;
import org.ctc.admin.dto.MatchdayGraphicData.MatchGraphicRow;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

class GraphicStandingsTemplateTest {

    @ParameterizedTest
    @ValueSource(strings = {"matchday-overview", "matchday-pairings"})
    void givenPositions_whenRenderingAMatchdayGraphic_thenPositionAndRecordAreShown(String template) {
        // when
        var page = matchday(template, 1, "2-0-0");

        // then
        assertThat(page.select(".seed").eachText()).as("positions").containsExactly("P1", "P1");
        assertThat(page.select(".team-record").eachText()).as("records").containsExactly("2-0-0", "2-0-0");
    }

    @ParameterizedTest
    @ValueSource(strings = {"matchday-overview", "matchday-pairings", "matchday-pairings-portrait", "matchday-schedule",
            "matchday-results", "matchday-results-portrait"})
    void givenNoResultsYet_whenRenderingAMatchdayGraphic_thenNeitherPositionNorRecordIsShown(String template) {
        // when
        var page = matchday(template, 0, null);

        // then
        assertThat(page.select(".team-name")).as("both teams").hasSize(2);
        assertThat(page.select(".seed").eachText()).as("positions").isEmpty();
        assertThat(page.select(".team-record")).as("records").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"standings", "standings-portrait"})
    void givenStandings_whenRenderingTheTable_thenEveryRowShowsItsPointDifference(String template) {
        // given
        var context = new Context();
        context.setVariable("standings", List.of(new StandingsGraphicService.StandingsRow(1, "Test Alpha", "T-A", null, "#fff", 1, 0, 1, "+42", 3),
                new StandingsGraphicService.StandingsRow(2, "Test Bravo", "T-B", null, "#fff", 1, 0, 1, "-30", 3)));

        // when
        var page = render(template, context);

        // then
        assertThat(page.select("td.diff").eachText()).containsExactly("+42", "-30");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 3})
    void givenSeedOrNone_whenRenderingThePlayoffOverview_thenOnlyAStoredSeedIsShown(int seed) {
        // when
        var page = matchday("playoff-round-overview", seed, null);

        // then
        assertThat(page.select(".seed").eachText()).as("seeds").isEqualTo(seed == 0 ? List.of() : List.of("#3", "#3"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"settings", "lineup"})
    void givenOneTeamWithoutPosition_whenRenderingARaceGraphic_thenOnlyTheOtherPositionIsShown(String template) {
        // given
        var context = new Context();
        context.setVariable("homePositionLabel", "");
        context.setVariable("awayPositionLabel", "P2");

        // when
        var page = render(template, context);

        // then
        assertThat(page.select(".footer .position").eachText()).as("positions").containsExactly("P2");
        assertThat(page.select(".footer .position")).as("the free side keeps the season name centred").hasSize(2);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"2-0-0", "Seed 10"})
    void givenRecordSeedOrNone_whenRenderingTheOverlay_thenOnlyAPreparedLineIsShown(String line) {
        // given
        var context = new Context();
        context.setVariable("homeTeamLine", line);
        context.setVariable("awayTeamLine", line);

        // when
        var page = render("overlay", context);

        // then
        assertThat(page.select(".team-line").eachText()).as("lines under the logos")
                .isEqualTo(line == null ? List.of() : List.of(line, line));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "Race 2")
    void givenRaceNumberOrNone_whenRenderingTheOverlay_thenThePanelNamesMatchdayAndNumber(String number) {
        // given
        var context = new Context();
        context.setVariable("matchdayTitle", "MD 1 · Group 1");
        context.setVariable("raceNumber", number);

        // when
        var page = render("overlay", context);

        // then
        assertThat(page.select(".race-info span").eachText()).isEqualTo(number == null ? List.of("MD 1 · Group 1") : List.of("MD 1 · Group 1", number));
        assertThat(page.select(".session-panel").text()).as("racecast writes the session here").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"match-results", "match-results-portrait"})
    void givenOnlyRaceOfAMatch_whenRenderingTheResults_thenItsScoreHasNoLabel(String template) {
        // given
        var context = new Context();
        context.setVariable("raceRows", List.of(new MatchResultsGraphicService.RaceResultRow(null, 70, 60)));
        context.setVariable("homeIsWinner", true);
        context.setVariable("awayIsWinner", false);

        // when
        var page = render(template, context);

        // then
        assertThat(page.select(".race-label")).isEmpty();
        assertThat(page.text()).contains("70", "60");
    }

    @Test
    void givenSeed_whenRenderingATeamCard_thenItTakesThePlaceOfThePoints() {
        // given
        var context = new Context();
        context.setVariable("points", 12);
        context.setVariable("record", "3 - 1 - 0");
        context.setVariable("seed", 10);
        context.setVariable("bracket", true);

        // when
        var page = render("team-card", context);

        // then
        assertThat(page.select(".stat").eachText()).containsExactly("SEED 10", "RECORD 3 - 1 - 0");

        // when
        context.setVariable("seed", null);

        // then
        var withoutSeed = render("team-card", context);
        assertThat(withoutSeed.select(".stat").eachText()).as("no stored seed").containsExactly("RECORD 3 - 1 - 0");
        assertThat(withoutSeed.select(".vline")).isEmpty();
    }

    @Test
    void givenSeasonStart_whenRenderingATeamCard_thenPointsAndRecordStayWithZeros() {
        // given
        var context = new Context();
        context.setVariable("points", 0);
        context.setVariable("bracket", false);
        context.setVariable("record", "0 - 0 - 0");

        // when
        var page = render("team-card", context);

        // then
        assertThat(page.select(".stat").eachText()).as("points and record").containsExactly("POINTS 0", "RECORD 0 - 0 - 0");
    }

    @ParameterizedTest
    @ValueSource(strings = {"matchday-results", "playoff-round-results"})
    void givenPairingWithoutScore_whenRenderingTheResults_thenItsScoreStaysEmpty(String template) {
        // given
        var open = new MatchGraphicRow("Test Alpha", "T-A", null, "#fff", "#000", "#f00", 0, null,
                "Test Bravo", "T-B", null, "#000", "#fff", "#00f", 0, null, null, null, null, UUID.randomUUID());
        var context = new Context();
        context.setVariable("data", new MatchdayGraphicData("MD 1", "Test Season", "2026", null, null, List.of(open)));

        // when
        var page = render(template, context);

        // then
        assertThat(page.select(".score")).as("score of the open pairing").hasSize(1);
        assertThat(page.select(".score").text()).as("score of the open pairing").isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"playoff-round-schedule, .schedule-time", "playoff-round-results, .score"})
    void givenMatchThatWasNotPlayed_whenRenderingARoundGraphic_thenItSaysSo(String template, String place) {
        // given
        var row = new MatchGraphicRow("Test Alpha", "T-A", null, "#fff", "#000", "#f00", 0, null,
                "Test Bravo", "T-B", null, "#000", "#fff", "#00f", 0, null, null, null, null, UUID.randomUUID(), null, true);
        var context = new Context();
        context.setVariable("data", new MatchdayGraphicData("7th Place Match", "Test Season", "2026", null, null, List.of(row)));

        // when / then
        assertThat(render(template, context).select(place).eachText()).containsExactly("Not played");
    }

    @Test
    void givenEmptyDriverSlot_whenRenderingTheRaceResults_thenItShowsNoPoints() {
        // given
        var context = new Context();
        context.setVariable("homeIsWinner", false);
        context.setVariable("awayIsWinner", false);
        context.setVariable("resultRows", List.of(new ResultsGraphicService.DriverResultRow("Test_Driver", "Test", 0, 0, "n/a", "", false, false)));

        // when
        var page = render("results", context);

        // then
        assertThat(page.select("span.points").eachText()).as("a driver's real 0 stays, the empty slot has none").containsExactly("0");
    }

    @Test
    void givenUnknownQualifyingOrder_whenRenderingTheProvisionalScores_thenThePositionStaysEmpty() {
        // given
        var context = new Context();
        context.setVariable("homeRows", List.of(new ProvisionalScoresGraphicService.ProvisionalRow("Test_Driver", 1, 0, false, 20, 0, 0, 20, false)));
        context.setVariable("awayRows", List.of(new ProvisionalScoresGraphicService.ProvisionalRow("Test_Rival", 2, 3, false, 17, 0, 0, 17, false)));
        context.setVariable("penaltyTotals", null);

        // when
        var page = render("provisional-scores", context);

        // then
        assertThat(page.select("tbody tr td:nth-child(3)")).as("qualifying positions").extracting(org.jsoup.nodes.Element::text)
                .contains("", "3").doesNotContain("0");
    }

    private static Document matchday(String template, int position, String record) {
        var row = new MatchGraphicRow("Test Alpha", "T-A", null, "#fff", "#000", "#f00", position, record,
                "Test Bravo", "T-B", null, "#000", "#fff", "#00f", position, record, null, 1, 2, UUID.randomUUID());
        var context = new Context();
        context.setVariable("data", new MatchdayGraphicData("MD 1", "Test Season", "2026", null, null, List.of(row)));
        return render(template, context);
    }

    private static Document render(String template, Context context) {
        var resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/admin/");
        resolver.setSuffix("-render.html");
        var engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        return Jsoup.parse(engine.process(template, context));
    }
}
