package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.ctc.domain.model.Season;
import org.ctc.testsupport.SitegenTestDir;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

/** The archive and the driver directory of the seeded seasons. */
@SpringBootTest
@ActiveProfiles("dev")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OverviewPagesTest {

    static final Path tempDir = SitegenTestDir.create("overview-pages");

    @DynamicPropertySource
    static void siteOutputDir(DynamicPropertyRegistry registry) {
        registry.add("ctc.site.output-dir", () -> tempDir.toString());
    }

    @Autowired private SiteGeneratorService siteGeneratorService;
    @Autowired private TemplateEngine templateEngine;
    @MockitoBean private YouTubeScraperService youTubeScraperService;

    @BeforeAll
    void generate() {
        given(youTubeScraperService.scrapeVideoId(anyString(), anyString())).willReturn("dQw4w9WgXcQ");
        assertThat(siteGeneratorService.generate().getErrors()).isEmpty();
    }

    @Test
    void givenArchive_whenGenerate_thenMobileCardsKeepSeasonMetadataAndDestinations() throws IOException {
        // when
        Path file = tempDir.resolve("archive.html");
        var doc = Jsoup.parse(Files.readString(file));
        var rows = doc.select("tbody tr");
        var cards = doc.select(".archive-season");

        // then
        assertThat(rows).isNotEmpty();
        assertThat(cards).hasSameSizeAs(rows);
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            var card = cards.get(i);
            assertThat(card.attr("data-year")).isEqualTo(row.attr("data-year"));
            assertThat(card.attr("data-number")).isEqualTo(row.attr("data-number"));
            assertThat(card.select(".season-meta").text()).isEqualTo(row.select(".season-meta").text());
            assertThat(card.select(".archive-period").text()).isEqualTo(row.select("td").get(1).text());
            assertThat(card.select(".archive-status:not(.archive-champion)").text()).isEqualTo(row.select(".archive-status").text());
            var champion = row.selectFirst("td.archive-champion").text();
            assertThat(card.select(".archive-champion").text()).isEqualTo(champion.equals("-") ? "" : "Champion: " + champion);
            var href = card.selectFirst("a").attr("href");
            assertThat(href).isEqualTo(row.selectFirst("a").attr("href"));
            assertThat(file.getParent().resolve(href)).exists();
        }
        assertThat(rows.select(".archive-status").eachText()).as("only the active season is marked").containsExactly("Current season");
        assertThat(doc.text()).doesNotContain("Inactive");
        assertThat(doc.selectFirst("th.sortable").attr("aria-sort")).isEqualTo("descending");
        assertThat(doc.selectFirst("th.sortable button")).isNotNull();
    }

    @Test
    void givenDecidedActiveAndOpenSeasons_whenRenderingTheArchive_thenOnlyTheChampionAndTheCurrentSeasonAreNamed() {
        // given
        var active = new Season("Test active", 2027, 1);
        active.setActive(true);
        var context = new Context();
        context.setVariable("seasonEntries", List.of(new SiteGeneratorService.SeasonEntry(active, "a", "a.html", "Active season", "a", null, null, null),
                new SiteGeneratorService.SeasonEntry(new Season("Test decided", 2026, 1), "b", "b.html", "Decided season", "b", null, null, "Test <b>Champions</b>"),
                new SiteGeneratorService.SeasonEntry(new Season("Test open", 2025, 1), "c", "c.html", "Open season", "c", null, null, null)));
        context.setVariable("currentPage", "archive");
        context.setVariable("rootPath", ".");
        context.setVariable("assetsPath", "assets");

        // when
        var doc = Jsoup.parse(templateEngine.process("site/archive", context));

        // then
        assertThat(doc.select(".archive-notes").eachText()).containsExactly("Current season", "Champion: Test <b>Champions</b>");
        assertThat(doc.select("#archiveTable tbody tr").eachText()).containsExactly("Active season Current season - Standings",
                "Decided season Test <b>Champions</b> Standings", "Open season - Standings");
        assertThat(doc.select("#archiveTable th").get(2).text()).isEqualTo("Champion");
    }

    @Test
    void whenGenerate_thenTheDirectoryListsDriversByTheirAlltimePointsAndThenByName() throws IOException {
        // when
        var directory = Jsoup.parse(Files.readString(tempDir.resolve("drivers.html"))).select(".overview-row");
        var points = new java.util.LinkedHashMap<String, Integer>();
        directory.forEach(row -> points.put(row.select(".overview-row-name").text(), Integer.valueOf(row.selectFirst(".directory-points > span:last-child").text())));
        var ranking = new java.util.HashMap<String, Integer>();
        Jsoup.parse(Files.readString(tempDir.resolve("alltime-driver-ranking.html"))).select("tbody tr").forEach(row ->
                ranking.put(row.select("a").first().text(), Integer.valueOf(row.select("td").last().text())));

        // then
        assertThat(ranking).isNotEmpty();
        ranking.forEach((driver, total) -> assertThat(points.get(driver)).as("points of " + driver).isEqualTo(total));
        assertThat(points.entrySet().stream().filter(entry -> !ranking.containsKey(entry.getKey())).map(java.util.Map.Entry::getValue))
                .as("a driver outside the ranking has no points").allMatch(total -> total == 0);
        assertThat(List.copyOf(points.entrySet())).isSortedAccordingTo(java.util.Map.Entry.<String, Integer>comparingByValue().reversed()
                .thenComparing(java.util.Map.Entry.comparingByKey(String.CASE_INSENSITIVE_ORDER)));
    }
}
