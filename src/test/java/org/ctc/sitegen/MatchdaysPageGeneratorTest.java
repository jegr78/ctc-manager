package org.ctc.sitegen;

import org.ctc.sitegen.util.BaselineHtml;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.ctc.domain.model.Season;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.service.PlayoffBracketViewService;
import org.ctc.domain.service.StatsSeasonService;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import java.util.List;
import java.util.UUID;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.ctc.testsupport.SitegenTestDir;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

@SpringBootTest
@ActiveProfiles("dev")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MatchdaysPageGeneratorTest {

    static final Path tempDir = SitegenTestDir.create("matchdays");

    @DynamicPropertySource
    static void siteOutputDir(DynamicPropertyRegistry registry) {
        registry.add("ctc.site.output-dir", () -> tempDir.toString());
    }

    @Autowired private SiteGeneratorService siteGeneratorService;
    @Autowired private org.ctc.testsupport.SeededSite seeded;
    @Autowired private StatsSeasonService statsSeasons;
    @Autowired private MatchdayRepository matchdayRepository;
    @Autowired private TemplateEngine templateEngine;
    @MockitoBean private YouTubeScraperService youTubeScraperService;

    @BeforeAll
    void setUp() {
        given(youTubeScraperService.scrapeVideoId(anyString(), anyString()))
                .willReturn("dQw4w9WgXcQ");

        try {
            siteGeneratorService.generate();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void givenLeagueOnlySeason_whenGenerateIndex_thenLegacyMatchdaysHtmlExists() throws IOException {
        Path file = seeded.season(tempDir, 2026, 4).resolve("matchdays.html");
        assertThat(file).exists();
        assertThat(Files.readString(file)).doesNotContain("phase-tab-row");
    }

    @Test
    void givenLeagueOnlySeason_whenGenerateIndex_thenLegacyContainsOnlyRegularPhaseMatchdays() throws IOException {
        Path file = seeded.season(tempDir, 2026, 4).resolve("matchdays.html");
        Document doc = Jsoup.parse(Files.readString(file));
        // Season 2026 has no PLAYOFF — its matchdays must all appear; PLAYOFF labels must not.
        assertThat(doc.text()).doesNotContain("Playoffs");
    }

    @Test
    void givenMultiPhaseSeason_whenGenerateIndex_thenLegacyContainsOnlyRegularPhaseMatchdays() throws IOException {
        Path file = seeded.season(tempDir, 2023, 1).resolve("matchdays.html");
        Document doc = Jsoup.parse(Files.readString(file));
        var tableText = doc.select(".matchday-index").text();
        assertThat(tableText).doesNotContain("2023 Playoffs");
        assertThat(doc.select(".matchday-index a").size()).as("matchdays both groups share").isEqualTo(3);
    }

    @Test
    void givenMultiPhaseSeason_whenGenerateIndex_thenPerPhaseVariantsExist() {
        Path seasonDir = seeded.season(tempDir, 2023, 1);
        assertThat(seasonDir.resolve("matchdays-regular.html")).exists();
        assertThat(seasonDir.resolve("matchdays-playoff.html")).doesNotExist();
    }

    @Test
    void givenGroupsLayoutSeason_whenGenerateIndex_thenPerGroupVariantsExist() {
        Path seasonDir = seeded.season(tempDir, 2023, 1);
        assertThat(seasonDir.resolve(seeded.groupFile("matchdays", 2023, 1, "Group A"))).exists();
        assertThat(seasonDir.resolve(seeded.groupFile("matchdays", 2023, 1, "Group B"))).exists();
    }

    @Test
    void givenMultiPhaseSeason_whenGenerateIndex_thenPhaseTabRowVisible() throws IOException {
        Document doc = Jsoup.parse(
                Files.readString(seeded.season(tempDir, 2023, 1).resolve("matchdays.html")));
        var tabRow = doc.selectFirst("nav.phase-tab-row");
        assertNotNull(tabRow, "Multi-phase matchdays.html must contain a phase-tab row");
        assertThat(tabRow.attr("role")).isEqualTo("tablist");
        assertThat(doc.select("nav.phase-tab-row a.phase-tab").size()).isGreaterThanOrEqualTo(2);
        var playoffTab = doc.select("nav.phase-tab-row a.phase-tab").stream()
                .filter(a -> a.attr("href").endsWith("playoff.html"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("PLAYOFF tab href must end with playoff.html"));
        assertThat(playoffTab.attr("href")).endsWith("playoff.html");
    }

    @Test
    void givenMultiPhaseSeason_whenGenerateIndex_thenTabRowHasA11yAttributes() throws IOException {
        Document doc = Jsoup.parse(
                Files.readString(seeded.season(tempDir, 2023, 1).resolve("matchdays.html")));
        var firstTab = doc.selectFirst("nav.phase-tab-row a.phase-tab");
        assertNotNull(firstTab, "At least one .phase-tab anchor must be present");
        assertThat(firstTab.attr("role")).isEqualTo("tab");
        assertThat(firstTab.attr("aria-selected")).isIn("true", "false");
    }

    @Test
    void givenGroupsLayoutSeason_whenGenerateLegacyIndex_thenGroupSubTabHrefsIncludeThePhase() throws IOException {
        Document doc = Jsoup.parse(
                Files.readString(seeded.season(tempDir, 2023, 1).resolve("matchdays.html")));
        var groupTabs = doc.select("nav.group-tab-row a.group-tab");
        assertThat(groupTabs).as("Legacy matchdays.html must render Combined + per-group sub-tabs").hasSizeGreaterThan(1);
        for (var tab : groupTabs) {
            String href = tab.attr("href");
            String label = tab.text();
            if ("Combined".equalsIgnoreCase(label)) {
                assertThat(href).as("Combined sub-tab on legacy matchdays.html").isEqualTo("matchdays.html");
            } else {
                assertThat(href)
                        .as("Group '%s' sub-tab href on legacy matchdays.html must include the phase", label)
                        .matches("matchdays-regular-group-[a-z0-9-]+\\.html")
                        .doesNotMatch("matchdays-group-[a-z0-9-]+\\.html");
                assertThat(seeded.season(tempDir, 2023, 1).resolve(href).toFile())
                        .as("Group sub-tab href '%s' must point to an actually generated file", href)
                        .exists();
            }
        }
    }

    @Test
    void givenLeagueOnlySeason_whenGenerateIndex_thenNoTabRowAndNoGroupRow() throws IOException {
        String html = Files.readString(
                seeded.season(tempDir, 2026, 4).resolve("matchdays.html"));
        assertThat(html).doesNotContain("phase-tab-row");
        assertThat(html).doesNotContain("group-tab-row");
    }

    @Test
    @Transactional
    void givenPublishedSeasons_whenLinkingTheirPages_thenEveryShareLinkNamesAGeneratedPage() {
        // given
        var properties = new SiteProperties();
        properties.setPublicBaseUrl("https://example.test/");
        var links = new SiteProfileLinks(properties);
        var published = statsSeasons.counted().stream().map(Season::getId).toList();
        var matchdays = matchdayRepository.findAll().stream()
                .filter(matchday -> published.contains(matchday.getSeason().getId()))
                .toList();

        // when / then
        assertThat(matchdays).as("seeded matchdays of published seasons").isNotEmpty();
        assertThat(matchdays).allSatisfy(matchday -> assertThat(tempDir.resolve(links
                .matchday(matchday)
                .substring("https://example.test/".length()))).as(matchday.getLabel()).exists());
        assertThat(statsSeasons.counted()).allSatisfy(season -> assertThat(tempDir.resolve(links
                .standings(season.getId()).substring("https://example.test/".length()))).as("standings").exists());
    }

    @Test
    void givenRaceResults_whenGenerateDetails_thenMobileAndFullTableKeepValuesAndProfileLinks() throws IOException {
        Path file = seeded.season(tempDir, 2026, 4).resolve("matchday").resolve(seeded.matchdayFile(2026, 4, "Matchday 1"));
        var doc = Jsoup.parse(Files.readString(file));
        var script = doc.selectFirst("script[src*='/js/race-results.js?v=']");
        assertThat(script).isNotNull();
        assertThat(file.getParent().resolve(BaselineHtml.withoutVersion(script.attr("src"))).normalize()).exists();
        var cards = doc.select(".race-card:has(.race-driver-results)");
        assertThat(cards).isNotEmpty();
        for (var card : cards) {
            var rows = card.select("tbody tr");
            var mobile = card.select(".driver-result");
            assertThat(mobile).hasSameSizeAs(rows);
            for (int i = 0; i < rows.size(); i++) {
                var cells = rows.get(i).select("td");
                var driver = mobile.get(i);
                assertThat(driver.select(".result-driver-name").text()).isEqualTo(cells.get(0).text());
                assertThat(driver.select(".result-team").text()).isEqualTo(cells.get(1).text());
                assertThat(driver.select(".result-position > span:last-child").text()).isEqualTo(cells.get(2).text());
                assertThat(driver.select(".result-quali").text()).isEqualTo(cells.get(3).text());
                assertThat(driver.select(".result-fastest-lap").text())
                        .isEqualTo(cells.get(4).text().isEmpty() ? "No" : "Yes");
                assertThat(driver.select(".result-points-value").text()).isEqualTo(cells.get(5).text());
                var href = driver.selectFirst("a.entity-link").attr("href");
                assertThat(href).isEqualTo(cells.get(0).selectFirst("a").attr("href"));
                assertThat(file.getParent().resolve(href).normalize()).exists();
            }
        }
    }

    @Test
    void givenGroupAndPlayoffMatchdays_whenGenerateDetails_thenReturnLinksRetainContext() throws IOException {
        Path dir = seeded.season(tempDir, 2023, 1).resolve("matchday");
        for (var entry : java.util.Map.of(
                seeded.matchdayFile(2023, 1, "Matchday 1"), "../matchdays-regular.html",
                seeded.matchdayFile(2023, 1, "2023 Playoffs"), "../playoff.html").entrySet()) {
            var doc = Jsoup.parse(Files.readString(dir.resolve(entry.getKey())));
            var link = doc.selectFirst(".matchday-back-link");
            assertThat(link).isNotNull();
            var address = link.attr("href").split("#");
            assertThat(address[0]).isEqualTo(entry.getValue());
            assertThat(dir.resolve(address[0]).normalize()).exists();
            if (address.length > 1) {
                assertThat(Jsoup.parse(Files.readString(dir.resolve(address[0]).normalize())).getElementById(address[1]))
                        .as("round of the races").isNotNull();
            }
        }
    }

    @Test
    void givenSubteamRace_whenGenerateDetails_thenScoreIncludesItsDriverPoints() throws IOException {
        var doc = Jsoup.parse(Files.readString(seeded.season(tempDir, 2026, 4).resolve("matchday").resolve(seeded.matchdayFile(2026, 4, "Matchday 1"))));
        var card = doc.select(".race-card").stream()
                .filter(c -> c.select(".match-team-name").last().text().equals("VRX A"))
                .findFirst().orElseThrow();
        var rows = card.select("tbody tr");
        int home = rows.stream().filter(r -> r.select("td").get(1).text().equals("ADR"))
                .mapToInt(r -> Integer.parseInt(r.select("td").get(5).text())).sum();
        int away = rows.stream().filter(r -> r.select("td").get(1).text().equals("VRX A"))
                .mapToInt(r -> Integer.parseInt(r.select("td").get(5).text())).sum();
        assertThat(away).isPositive();
        assertThat(card.select(".match-score").text()).isEqualTo(home + " : " + away);
    }

    @Test
    void givenArchive_whenGenerate_thenMobileCardsKeepSeasonMetadataAndDestinations() throws IOException {
        Path file = tempDir.resolve("archive.html");
        var doc = Jsoup.parse(Files.readString(file));
        var rows = doc.select("tbody tr");
        var cards = doc.select(".archive-season");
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
            assertThat(card.select(".archive-champion").text()).isEqualTo(champion.isEmpty() ? "" : "Champion: " + champion);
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

    @Test
    void givenPlayoff_whenGenerate_thenRoundNavigationTargetsAllMatchupsAndResultDetails() throws IOException {
        var doc = Jsoup.parse(Files.readString(seeded.season(tempDir, 2023, 1).resolve("playoff.html")));
        var rounds = doc.select(".playoff-round");
        assertThat(rounds).isNotEmpty();
        var links = doc.select(".playoff-round-nav a");
        assertThat(links).hasSameSizeAs(rounds);
        for (int i = 0; i < rounds.size(); i++) {
            assertThat(links.get(i).attr("href")).isEqualTo("#" + rounds.get(i).id());
            assertThat(rounds.get(i).select(".bracket-matchup")).isNotEmpty();
            assertThat(rounds.get(i).selectFirst("summary").text()).contains(links.get(i).text());
        }
        assertThat(doc.select(".bracket-matchup .matchup-status")).hasSameSizeAs(doc.select(".bracket-matchup"));
    }

    @Test
    void givenCompletedAndPendingMatchups_whenRender_thenWinnersAndMissingResultsAreExplicit() {
        var completed = new PlayoffBracketViewService.MatchupView(UUID.randomUUID(), 1,
                UUID.randomUUID(), UUID.randomUUID(), "Alpha", "Bravo", null, null, 1, 2,
                42, 13, true, false, true,
                List.of(new PlayoffBracketViewService.LegView(UUID.randomUUID(), "Race 1", 42, 13, true)));
        var pending = new PlayoffBracketViewService.MatchupView(UUID.randomUUID(), 2,
                UUID.randomUUID(), null, "Charlie", null, null, null, 3, null,
                0, 0, false, false, false,
                List.of(new PlayoffBracketViewService.LegView(UUID.randomUUID(), "Race 1", 0, 0, false)));
        var bye = new PlayoffBracketViewService.MatchupView(UUID.randomUUID(), 3,
                UUID.randomUUID(), null, "Delta", null, null, null, 4, null,
                0, 0, true, false, true, List.of(), null, false, true);
        var byeOfTheFirstSlot = new PlayoffBracketViewService.MatchupView(UUID.randomUUID(), 4,
                null, UUID.randomUUID(), null, "Echo", null, null, null, 5,
                0, 0, false, true, true, List.of(), null, false, true);
        var context = new Context();
        context.setVariable("brackets", List.of(new PlayoffBracketViewService.PlayoffBracketView(UUID.randomUUID(),
                "Fixture playoffs", List.of(new PlayoffBracketViewService.RoundView("Final", 1,
                        List.of(completed, pending, bye, byeOfTheFirstSlot))), List.of())));
        context.setVariable("season", new Season("Fixture season", 2026, 98));
        context.setVariable("pageTitle", "Fixture playoffs");
        context.setVariable("currentPage", "playoff");
        context.setVariable("rootPath", ".");
        context.setVariable("assetsPath", "assets");
        var doc = Jsoup.parse(templateEngine.process("site/playoff-bracket", context));
        var matches = doc.select(".bracket-matchup");
        assertThat(matches.get(0).select(".bracket-winner").text()).isEqualTo("Winner");
        assertThat(matches.get(0).select(".winner .bracket-team-name").text()).contains("Alpha");
        assertThat(matches.get(0).select(".bracket-team-score").eachText()).containsExactly("42", "13");
        assertThat(matches.get(0).select(".playoff-legs tbody td").eachText()).containsExactly("42", "13");
        assertThat(matches.get(1).select(".bracket-winner")).isEmpty();
        assertThat(matches.get(1).select(".bracket-team-score").eachText()).containsExactly("-");
        assertThat(matches.get(1).select(".matchup-status").text()).isEqualTo("Pending");
        assertThat(matches.get(1).select(".bracket-team").last().text()).isEqualTo("TBD");
        assertThat(matches.get(1).select(".playoff-legs tbody td").eachText()).containsExactly("-", "-");
        assertThat(matches.get(2).select(".matchup-status").text()).isEqualTo("Bye");
        assertThat(matches.get(2).select(".bracket-team").eachText()).as("a bye has no score and no opponent to come").containsExactly("(4)Delta", "Bye");
        assertThat(matches.get(3).select(".bracket-team").eachText()).containsExactly("Bye", "(5)Echo");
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
        assertThat(doc.select("#archiveTable tbody tr").eachText()).containsExactly("Active season Current season Standings",
                "Decided season Test <b>Champions</b> Standings", "Open season Standings");
        assertThat(doc.select("#archiveTable th").get(2).text()).isEqualTo("Champion");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void givenFinishedFixedOrCategoryRace_whenGeneratingDetail_thenPrepareBothNamesWithoutAnEmptyPoolPlaceholder(boolean category) throws Exception {
        // given
        var season = new Season("Test presentation", 2031, 99);
        season.setId(UUID.randomUUID());
        var matchday = org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(season, "Test car display", 0);
        matchday.setId(UUID.randomUUID());
        var race = new org.ctc.domain.model.Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(matchday);
        race.setHomeTeamOverride(new org.ctc.domain.model.Team("Test home", "T-DHOME"));
        race.setAwayTeamOverride(new org.ctc.domain.model.Team("Test away", "T-DAWAY"));
        race.getHomeTeam().setId(UUID.randomUUID());
        race.getAwayTeam().setId(UUID.randomUUID());
        race.setCar(new org.ctc.domain.model.Car("Test Honda", "NSX Gr.3 MR"));
        var played = new org.ctc.domain.model.Match(matchday, race.getHomeTeam(), race.getAwayTeam());
        played.setHomeScore(10); played.setAwayScore(8); race.setMatch(played);
        if (category) {
            var entry = new org.ctc.domain.model.SeasonCarPoolEntry();
            entry.setLabel("Gr.3 MR + Gr.3 RR");
            race.setCarPoolEntry(entry);
        }
        var writer = org.mockito.Mockito.mock(TemplateWriter.class);
        var titles = org.mockito.Mockito.mock(MatchdayTitles.class);
        var days = org.mockito.Mockito.mock(org.ctc.domain.repository.MatchdayRepository.class);
        var races = org.mockito.Mockito.mock(org.ctc.domain.repository.RaceRepository.class);
        var lineups = org.mockito.Mockito.mock(org.ctc.domain.repository.RaceLineupRepository.class);
        org.mockito.Mockito.when(days.findBySeasonIdOrderBySortIndexAsc(season.getId())).thenReturn(List.of(matchday));
        org.mockito.Mockito.when(races.findByMatchdayId(matchday.getId())).thenReturn(List.of(race));
        org.mockito.Mockito.when(races.findById(race.getId())).thenReturn(java.util.Optional.of(race));
        var generator = new MatchdaysPageGenerator(writer, titles, days, races, lineups, null, null,
                new org.ctc.domain.service.PickDisclosureService(races, publications(races)),
                org.mockito.Mockito.mock(org.ctc.domain.service.ScoringService.class),
                org.mockito.Mockito.mock(org.ctc.domain.service.MatchdayService.class), org.mockito.Mockito.mock(org.ctc.domain.service.MatchGroupService.class));
        var generation = new org.ctc.sitegen.model.GenerationContext(tempDir, season, "test", "Test display", false);
        // when
        generator.generateDetails(generation, new SiteGeneratorService.GenerationResult());
        var contexts = org.mockito.ArgumentCaptor.forClass(Context.class);
        org.mockito.Mockito.verify(writer).write(org.mockito.ArgumentMatchers.eq("site/matchday"), contexts.capture(),
                org.mockito.ArgumentMatchers.any(Path.class), org.mockito.ArgumentMatchers.eq(tempDir),
                org.mockito.ArgumentMatchers.eq("test"), org.mockito.ArgumentMatchers.eq("Test display"));
        var context = contexts.getValue();
        context.setVariable("rootPath", ".");
        context.setVariable("assetsPath", "assets");
        var document = Jsoup.parse(templateEngine.process("site/matchday", context));
        // then
        assertThat(document.select(".race-card").text()).contains("Test Honda — NSX Gr.3 MR");
        if (category) assertThat(document.select(".race-card").text()).contains("Gr.3 MR + Gr.3 RR");
        else assertThat(document.select(".race-card").text()).doesNotContain("Pool entry", "Gr.3 MR + Gr.3 RR");
    }

    @Test
    void givenQuickScoreOfAMatchWithTwoRaces_whenGeneratingDetails_thenEachCardShowsTheMatchScoreFromItsSide() throws Exception {
        // given
        var season = new Season("Test quick score", 2033, 99);
        season.setId(UUID.randomUUID());
        var day = org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(season, "Test quick day", 0);
        day.setId(UUID.randomUUID());
        var alpha = new org.ctc.domain.model.Team("Test Alpha", "T-ALF");
        var bravo = new org.ctc.domain.model.Team("Test Bravo", "T-BRV");
        alpha.setId(UUID.randomUUID());
        bravo.setId(UUID.randomUUID());
        var match = new org.ctc.domain.model.Match(day, alpha, bravo);
        match.setId(UUID.randomUUID());
        match.setHomeScore(12);
        match.setAwayScore(30);
        for (int i = 0; i < 2; i++) {
            var race = new org.ctc.domain.model.Race();
            race.setId(UUID.randomUUID());
            race.setMatchday(day);
            race.setMatch(match);
            race.setDateTime(java.time.Instant.parse("2033-03-07T20:00:00Z").plusSeconds(3600L * i));
            match.getRaces().add(race);
        }
        match.getRaces().getLast().setHomeTeamOverride(bravo);
        match.getRaces().getLast().setAwayTeamOverride(alpha);
        var writer = org.mockito.Mockito.mock(TemplateWriter.class);
        var days = org.mockito.Mockito.mock(org.ctc.domain.repository.MatchdayRepository.class);
        var races = org.mockito.Mockito.mock(org.ctc.domain.repository.RaceRepository.class);
        org.mockito.Mockito.when(days.findBySeasonIdOrderBySortIndexAsc(season.getId())).thenReturn(List.of(day));
        org.mockito.Mockito.when(races.findByMatchdayId(day.getId())).thenReturn(match.getRaces());
        match.getRaces().forEach(race -> org.mockito.Mockito.when(races.findById(race.getId())).thenReturn(java.util.Optional.of(race)));
        var generator = new MatchdaysPageGenerator(writer, new MatchdayTitles(), days, races,
                org.mockito.Mockito.mock(org.ctc.domain.repository.RaceLineupRepository.class), null, null,
                new org.ctc.domain.service.PickDisclosureService(races, publications(races)),
                org.mockito.Mockito.mock(org.ctc.domain.service.ScoringService.class),
                org.mockito.Mockito.mock(org.ctc.domain.service.MatchdayService.class), org.mockito.Mockito.mock(org.ctc.domain.service.MatchGroupService.class));

        // when
        generator.generateDetails(new org.ctc.sitegen.model.GenerationContext(tempDir, season, "", "", false), new SiteGeneratorService.GenerationResult());

        // then
        var context = org.mockito.ArgumentCaptor.forClass(Context.class);
        org.mockito.Mockito.verify(writer).write(org.mockito.ArgumentMatchers.eq("site/matchday"), context.capture(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), anyString(), anyString());
        var cards = ((List<?>) context.getValue().getVariable("races")).stream().map(org.ctc.sitegen.model.RaceView.class::cast).toList();
        assertThat(cards).extracting(org.ctc.sitegen.model.RaceView::homeTeamShortName).containsExactly("T-ALF", "T-BRV");
        assertThat(cards).extracting(org.ctc.sitegen.model.RaceView::getScore).containsExactly("12 : 30", "30 : 12");
        assertThat(cards).extracting(org.ctc.sitegen.model.RaceView::homeTeamWon).as("Bravo won, away and at home").containsExactly(false, true);
        assertThat(cards).as("the score belongs to the whole match").allMatch(org.ctc.sitegen.model.RaceView::isMatchScore);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void givenUnfinishedUnpublishedRace_whenGeneratingDetails_thenWithholdLiveCarTrackAndPoolLabel(boolean category) throws Exception {
        // given
        var season = new Season("Test private publication", 2032, 99); season.setId(UUID.randomUUID());
        var day = org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(season, "Test private choices", 0);
        day.setId(UUID.randomUUID());
        var race = new org.ctc.domain.model.Race(); race.setId(UUID.randomUUID()); race.setMatchday(day);
        race.setHomeTeamOverride(new org.ctc.domain.model.Team("Test home", "T-PHOME"));
        race.setAwayTeamOverride(new org.ctc.domain.model.Team("Test away", "T-PAWAY"));
        race.setCar(new org.ctc.domain.model.Car("PRIVATE-MANUFACTURER", "PRIVATE-CAR-7d3a"));
        race.setTrack(new org.ctc.domain.model.Track("PRIVATE-TRACK-82bf"));
        if (category) {
            var entry = new org.ctc.domain.model.SeasonCarPoolEntry(); entry.setLabel("PRIVATE-ENTRY-4fe2"); race.setCarPoolEntry(entry);
        }
        var writer = org.mockito.Mockito.mock(TemplateWriter.class);
        var titles = org.mockito.Mockito.mock(MatchdayTitles.class);
        var days = org.mockito.Mockito.mock(org.ctc.domain.repository.MatchdayRepository.class);
        var races = org.mockito.Mockito.mock(org.ctc.domain.repository.RaceRepository.class);
        var lineups = org.mockito.Mockito.mock(org.ctc.domain.repository.RaceLineupRepository.class);
        org.mockito.Mockito.when(days.findBySeasonIdOrderBySortIndexAsc(season.getId())).thenReturn(List.of(day));
        org.mockito.Mockito.when(races.findByMatchdayId(day.getId())).thenReturn(List.of(race));
        org.mockito.Mockito.when(races.findById(race.getId())).thenReturn(java.util.Optional.of(race));
        var generator = new MatchdaysPageGenerator(writer, titles, days, races, lineups, null, null,
                new org.ctc.domain.service.PickDisclosureService(races, publications(races)),
                org.mockito.Mockito.mock(org.ctc.domain.service.ScoringService.class),
                org.mockito.Mockito.mock(org.ctc.domain.service.MatchdayService.class), org.mockito.Mockito.mock(org.ctc.domain.service.MatchGroupService.class));
        var generation = new org.ctc.sitegen.model.GenerationContext(tempDir, season, "test-private", "Test private", false);
        // when
        generator.generateDetails(generation, new SiteGeneratorService.GenerationResult());
        var contexts = org.mockito.ArgumentCaptor.forClass(Context.class);
        org.mockito.Mockito.verify(writer).write(org.mockito.ArgumentMatchers.eq("site/matchday"), contexts.capture(),
                org.mockito.ArgumentMatchers.any(Path.class), org.mockito.ArgumentMatchers.eq(tempDir),
                org.mockito.ArgumentMatchers.eq("test-private"), org.mockito.ArgumentMatchers.eq("Test private"));
        var context = contexts.getValue(); context.setVariable("rootPath", "."); context.setVariable("assetsPath", "assets");
        var document = Jsoup.parse(templateEngine.process("site/matchday", context));
        // then
        assertThat(document.select(".race-card").text()).contains("T-PHOME", "T-PAWAY")
                .doesNotContain("PRIVATE-CAR-7d3a", "PRIVATE-TRACK-82bf", "PRIVATE-ENTRY-4fe2");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void givenOptionalCategoryContext_whenRenderingLegacyMatchCard_thenKeepCarAndOnlyShowPresentPoolLabel(boolean category) {
        // given
        String label = "Gr.3 MR + Gr.3 RR <img src=x onerror='window.injected=1'>";
        var race = new org.ctc.sitegen.model.RaceView("Test home", "Test away", "Test track", "Test Honda MR", 0, 0,
                false, false, false, List.of(), category ? label : null, org.ctc.domain.model.RacePenaltyTotals.calculate(0, 0, 0, 0));
        var context = new Context();
        context.setVariable("race", race);
        // when
        var document = Jsoup.parse(templateEngine.process("site/fragments/match-card", context));
        // then
        assertThat(document.text()).contains("Test Honda MR");
        if (category) assertThat(document.select(".pool-entry-label").text()).isEqualTo(label);
        else assertThat(document.select(".pool-entry-label")).isEmpty();
    }


    private static org.ctc.domain.service.PickPublicationService publications(org.ctc.domain.repository.RaceRepository races) {
        return new org.ctc.domain.service.PickPublicationService(org.mockito.Mockito.mock(org.ctc.backup.lock.ImportLockService.class),
                org.mockito.Mockito.mock(org.springframework.transaction.PlatformTransactionManager.class),
                org.mockito.Mockito.mock(org.ctc.domain.repository.SeasonRepository.class), races,
                org.mockito.Mockito.mock(org.ctc.domain.repository.PickPublicationAttemptRepository.class),
                org.mockito.Mockito.mock(org.ctc.domain.repository.PickPublicationSnapshotRepository.class),
                new org.ctc.domain.service.PickSessionEpoch(), org.mockito.Mockito.mock(jakarta.persistence.EntityManager.class),
                java.time.Clock.systemUTC());
    }
}
