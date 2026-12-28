package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.incidents.RecordedIncidentValues;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.RecordedIncidentService;
import org.ctc.sitegen.model.GenerationContext;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@Tag("integration")
class RecordedIncidentPublicPageIT {

    @Autowired IncidentPageGenerator generator;
    @Autowired RecordedIncidentService service;
    @Autowired TestHelper helper;
    @Autowired RaceRepository races;
    @Autowired SeasonRepository seasons;
    @Autowired TeamRepository teams;
    @Autowired TransactionTemplate tx;
    @TempDir Path out;
    private TestHelper.SeasonFixture fixture;

    @BeforeEach
    void seed() {
        fixture = helper.createFullSeasonFixture("TRP" + UUID.randomUUID().toString().substring(0, 6));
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
    void givenDecidedAndOpenIncidents_whenGenerating_thenOnlyDecidedOnesAppearEscapedAndWithoutTheirSource() throws Exception {
        // given
        var raceId = fixture.race().getId();
        service.create(raceId, fixture.homeTeam().getId(), RecordedIncidentValues.of("Lap 3 <i>turn</i>", "Driver <b>One</b>", "Report <script>unsafe()</script>",
                "Analysis\n- fact", "Verdict <img src=x>", LocalDate.of(2025, 3, 30), "https://example.test/clip?a=1&b=2", "https://example.test/PRIVATE-SOURCE"));
        service.create(raceId, null, RecordedIncidentValues.of(null, null, "OPEN-INCIDENT", "OPEN-ANALYSIS", null, null, null, null));
        service.create(raceId, null, RecordedIncidentValues.of(null, null, "Short report", null, "Short verdict", null, null, null));

        // when
        String html = generate();

        // then
        assertThat(html).doesNotContain("PRIVATE-SOURCE", "OPEN-INCIDENT", "OPEN-ANALYSIS", "<script>unsafe", "<img src=x>", "<b>One</b>", "null");
        var page = Jsoup.parse(html);
        var cases = page.select(".public-incident");
        assertThat(cases.select(".public-incident-reference").eachText()).containsExactly("Incident 1", "Incident 3");
        assertThat(page.select(".incident-matchday h2 a").attr("href")).isEqualTo("matchday/" + fixture.matchday().getId() + ".html");
        assertThat(cases.first().text()).contains(fixture.homeTeam().getName(), "Driver <b>One</b>", "Lap 3 <i>turn</i>", "Report <script>unsafe()</script>",
                "Verdict <img src=x>", "30 Mar 2025");
        var link = cases.first().select(".public-incident-links a");
        assertThat(link.attr("href")).isEqualTo("https://example.test/clip?a=1&b=2");
        assertThat(link.attr("rel")).contains("noopener", "noreferrer");
        assertThat(cases.last().select("dl")).as("no empty list").isEmpty();
        assertThat(cases.last().select("dt, time, h5").eachText()).as("absent values leave no label").containsExactly("Description");
    }

    @Test
    void givenIncidentsOfTwoMatches_whenGenerating_thenEachMatchStaysTogetherInTheOrderOfItsNumbers() throws Exception {
        // given
        UUID other = tx.execute(status -> helper.createRace(fixture.matchday(), helper.createMatch(fixture.matchday(), fixture.awayTeam(), fixture.homeTeam())).getId());
        for (UUID raceId : List.of(other, fixture.race().getId(), other, fixture.race().getId())) {
            service.create(raceId, null, RecordedIncidentValues.of(null, null, "Report", null, "Verdict", null, null, null));
        }

        // when
        var cases = Jsoup.parse(generate()).select(".public-incident");

        // then
        String home = fixture.homeTeam().getShortName();
        String away = fixture.awayTeam().getShortName();
        assertThat(cases.select("h3").eachText()).containsExactly(away + " vs " + home, away + " vs " + home, home + " vs " + away, home + " vs " + away);
        assertThat(cases.select(".public-incident-reference").eachText()).containsExactly("Incident 1", "Incident 2", "Incident 1", "Incident 2");
    }

    private String generate() throws Exception {
        tx.executeWithoutResult(status -> {
            try {
                generator.generate(new GenerationContext(out, seasons.findById(fixture.season().getId()).orElseThrow(), "", "", false),
                        new SiteGeneratorService.GenerationResult());
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        });
        return Files.readString(out.resolve("season/" + fixture.season().getId() + "/incidents.html"));
    }
}
