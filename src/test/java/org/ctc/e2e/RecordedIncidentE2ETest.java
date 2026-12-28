package org.ctc.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.incidents.RecordedIncidentValues;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.PlayoffSeedingService;
import org.ctc.domain.service.PlayoffSeedingService.SeedEntry;
import org.ctc.domain.service.PlayoffService;
import org.ctc.domain.service.RecordedIncidentService;
import org.ctc.sitegen.SiteGeneratorService;
import org.ctc.sitegen.SiteProperties;
import org.ctc.testsupport.SitegenTestDir;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

@Tag("e2e")
class RecordedIncidentE2ETest extends PlaywrightConfig {

    private static final Path SITE = SitegenTestDir.create("recorded-incident-e2e").resolve("site");
    private static final Path SCREENSHOTS = Path.of(".screenshots");
    private static final String FINDINGS = "Facts\n- Driver One brakes at the 100 m board.\n- Driver Two is alongside at the turn-in point.\n\nFindings\n"
            + "- Driver Two leaves too little space at the apex and causes the contact. ".repeat(4);

    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    @Autowired RaceRepository races;
    @Autowired MatchRepository matches;
    @Autowired RaceLineupRepository lineups;
    @Autowired DriverRepository drivers;
    @Autowired SeasonRepository seasons;
    @Autowired TeamRepository teams;
    @Autowired PlayoffService playoffs;
    @Autowired PlayoffSeedingService seeding;
    @Autowired PlayoffMatchupRepository matchups;
    @Autowired RecordedIncidentService incidents;
    @Autowired SiteGeneratorService generator;
    @Autowired SiteProperties properties;

    private TestHelper.SeasonFixture fixture;
    private List<UUID> driverIds;
    private String outputDir;
    private boolean includeTestSeasons;

    @BeforeEach
    void seed() {
        outputDir = properties.getOutputDir();
        includeTestSeasons = properties.isIncludeTestSeasons();
        fixture = helper.createFullSeasonFixture("TRE" + UUID.randomUUID().toString().substring(0, 4));
        driverIds = tx.execute(status -> {
            var second = new Race();
            second.setMatchday(fixture.matchday());
            second.setMatch(matches.findById(fixture.match().getId()).orElseThrow());
            second.setHomeTeamOverride(fixture.awayTeam());
            second.setAwayTeamOverride(fixture.homeTeam());
            races.save(second);
            var race = races.findById(fixture.race().getId()).orElseThrow();
            race.setDateTime(Instant.parse("2035-01-01T19:00:00Z"));
            return List.of("One", "Two", "Three", "Four").stream().map(name -> {
                var driver = drivers.save(new Driver("Test_Driver_" + name + "_" + UUID.randomUUID().toString().substring(0, 4), name));
                lineups.save(new RaceLineup(race, driver, driver.getNickname().startsWith("T") ? fixture.awayTeam() : fixture.homeTeam()));
                return driver.getId();
            }).toList();
        });
        setupPage();
    }

    @AfterEach
    void cleanUp() {
        teardownPage();
        properties.setOutputDir(outputDir);
        properties.setIncludeTestSeasons(includeTestSeasons);
        tx.executeWithoutResult(status -> {
            helper.deleteSeasonCascade(seasons.findById(fixture.season().getId()).orElseThrow());
            seasons.flush();
            teams.deleteAllById(List.of(fixture.homeTeam().getId(), fixture.awayTeam().getId()));
            drivers.deleteAllById(driverIds);
        });
    }

    @ParameterizedTest
    @CsvSource({"1440,1000", "390,844"})
    void givenMatch_whenRecordingTwoIncidentsInARow_thenTheMatchAndTheWebsiteShowThem(int width, int height) throws IOException {
        // given
        page.setViewportSize(width, height);
        page.navigate(url("/admin/matches/" + fixture.match().getId()));
        page.getByTestId("add-incident").click();

        // when
        page.getByLabel("Race", new Page.GetByLabelOptions().setExact(true)).selectOption(new com.microsoft.playwright.options.SelectOption().setIndex(1));
        page.getByLabel("Reporting team").selectOption(fixture.homeTeam().getId().toString());
        page.getByLabel("Location").fill("Lap 3, turn 1, replay 12:30");
        page.locator(".recorded-incident-drivers label").first().click();
        page.locator(".recorded-incident-drivers label").nth(1).click();
        page.getByLabel("Description", new Page.GetByLabelOptions().setExact(true)).fill("Contact in turn 1.\nDriver One spins and loses six places.");
        page.getByLabel("Evidence links").fill("https://example.test/a/rather/long/link/to/a/clip/of/the/incident?start=750");
        page.getByLabel("Analysis").fill(FINDINGS);
        page.getByLabel("Decision", new Page.GetByLabelOptions().setExact(true)).fill("5 seconds penalty for Driver Two (Racing Etiquette Section 2.2.3).");
        page.getByLabel("Decision date").fill("2025-03-30");
        page.getByLabel("Source link").fill("https://example.test/PRIVATE-SOURCE");
        assertFits();
        shot("form", width);
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Save and add another")).click();

        // then
        assertThat(page.locator(".alert-success")).hasText("Incident 1 saved");
        assertThat(page.getByLabel("Race", new Page.GetByLabelOptions().setExact(true))).hasValue(raceId(1));
        assertThat(page.getByLabel("Description", new Page.GetByLabelOptions().setExact(true))).hasValue("");
        page.getByLabel("Description", new Page.GetByLabelOptions().setExact(true)).fill("OPEN-INCIDENT without a ruling");
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Save incident")).click();
        assertThat(page.getByTestId("recorded-incident")).hasCount(2);
        assertThat(page.getByTestId("recorded-incident").first()).containsText("Decided");
        assertFits();
        page.locator("#incidents").screenshot(new com.microsoft.playwright.Locator.ScreenshotOptions().setPath(SCREENSHOTS.resolve("incidents-match-" + width + ".png")));

        // when
        properties.setOutputDir(SITE.toString());
        properties.setIncludeTestSeasons(true);
        assertThat(generator.generate().getErrors()).isEmpty();

        // then
        try (var files = Files.walk(SITE)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".html")).toList()) {
                assertThat(Files.readString(file)).as(file.toString()).doesNotContain("PRIVATE-SOURCE", "OPEN-INCIDENT");
            }
        }
        page.navigate(SITE.resolve("season/" + fixture.season().getId() + "/incidents.html").toUri().toString());
        assertThat(page.locator(".public-incident")).hasCount(1);
        assertThat(page.locator(".public-incident h3")).hasText(fixture.awayTeam().getShortName() + " vs " + fixture.homeTeam().getShortName());
        assertFits();
        shot("public", width);
    }

    @Test
    void givenRecordedIncident_whenTheMatchIsSwappedOnItsPage_thenTheIncidentStays() {
        // given
        recordIncident(fixture.race().getId());

        // when / then
        swapAndShoot("/admin/matches/" + fixture.match().getId(), "match-page");
    }

    @Test
    void givenRecordedIncident_whenTheMatchupIsSwappedOnItsPage_thenTheIncidentStays() {
        // given
        UUID playoff = playoffs.createPlayoff(fixture.season().getId(), "Test final", 2).getId();
        UUID matchup = matchups.findByRoundPlayoffId(playoff).getFirst().getId();
        seeding.saveSeed(playoff, List.of(new SeedEntry(matchup, 1, fixture.homeTeam().getId(), 1), new SeedEntry(matchup, 2, fixture.awayTeam().getId(), 2)));
        recordIncident(playoffs.addRaceToMatchup(matchup, null, null, null).getId());

        // when / then
        swapAndShoot("/admin/playoffs/matchup/" + matchup, "matchup-page");
    }

    private void recordIncident(UUID race) {
        incidents.create(race, fixture.homeTeam().getId(), RecordedIncidentValues.of("Lap 3, turn 1", "Test driver", "Contact in turn 1.", null,
                "Test ruling", null, null, null));
    }

    private void swapAndShoot(String path, String name) {
        page.setViewportSize(1440, 1000);
        page.navigate(url(path));
        assertThat(page.locator("#home-side + #incidents")).isVisible();
        page.getByTestId("swap-home").click();
        assertThat(page.locator(".alert-success")).containsText(fixture.awayTeam().getShortName() + " is at home");
        assertThat(page.getByTestId("home-side")).containsText(fixture.awayTeam().getShortName());
        assertThat(page.getByTestId("recorded-incident")).hasCount(1);
        assertThat(page.getByTestId("recorded-incident")).containsText(fixture.homeTeam().getShortName());
        assertFits();
        shot(name, 1440);
    }

    @ParameterizedTest
    @CsvSource({"1440,1000", "390,844"})
    void givenFileWithOneWrongEntry_whenPreviewing_thenItIsMarkedAndTheCorrectedFileIsImported(int width, int height) {
        // given
        page.setViewportSize(width, height);
        page.navigate(url("/admin/import"));
        page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("Import incidents instead")).click();

        // when
        preview(entry(1) + "," + entry(3));

        // then
        assertThat(page.getByTestId("incident-row").last()).containsText("no race 3");
        assertThat(page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Import all"))).hasCount(0);
        assertFits();
        shot("import-preview", width);

        // when
        preview(entry(1) + "," + entry(2));
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Import all")).click();

        // then
        assertThat(page.locator(".alert-success")).hasText("Imported: 2 new, 0 updated, 0 unchanged");
        page.navigate(url("/admin/matches/" + fixture.match().getId()));
        assertThat(page.getByTestId("recorded-incident")).hasCount(2);
    }

    @Test
    void givenFileOfThreeSeasons_whenImportingTwice_thenAllAreStoredOnce() {
        // given
        String text = "Facts and findings.\\n- item \u00FC ".repeat(80);
        String entries = java.util.stream.IntStream.rangeClosed(1, 180).mapToObj(number -> """
                {"season": "%s", "matchday": "%s", "match": "%s vs %s", "race": 1, "description": "%s", "decision": "%s",
                 "sourceLink": "https://example.test/%s/%d"}""".formatted(fixture.season().getName(), fixture.matchday().getLabel(), fixture.homeTeam().getShortName(),
                fixture.awayTeam().getShortName(), text, text, fixture.season().getId(), number)).collect(java.util.stream.Collectors.joining(","));
        page.navigate(url("/admin/import/incidents"));

        // when
        preview(entries);
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Import all")).click();

        // then
        assertThat(page.locator(".alert-success")).hasText("Imported: 180 new, 0 updated, 0 unchanged");
        preview(entries);
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Import all")).click();
        assertThat(page.locator(".alert-success")).hasText("Imported: 0 new, 0 updated, 180 unchanged");
    }

    @Test
    void givenIncident_whenDeletingIt_thenItGoesOnlyAfterConfirmation() {
        // given
        page.navigate(url("/admin/races/" + fixture.race().getId() + "/recorded-incidents/new"));
        page.getByLabel("Description", new Page.GetByLabelOptions().setExact(true)).fill("Test report");
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Save incident")).click();
        page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("Edit incident 1")).click();
        page.locator("summary", new Page.LocatorOptions().setHasText("Delete incident")).click();
        var button = page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Delete").setExact(true));

        // when
        page.onceDialog(com.microsoft.playwright.Dialog::dismiss);
        button.click();
        assertThat(button).isVisible();
        page.onceDialog(com.microsoft.playwright.Dialog::accept);
        button.click();

        // then
        assertThat(page.locator(".alert-success")).hasText("Incident deleted");
        assertThat(page.getByTestId("recorded-incident")).hasCount(0);
    }

    private void preview(String entries) {
        page.getByLabel("JSON file").setInputFiles(new com.microsoft.playwright.options.FilePayload("incidents.json", "application/json",
                ("{\"incidents\":[" + entries + "]}").getBytes(StandardCharsets.UTF_8)));
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Preview")).click();
    }

    private String entry(int race) {
        return """
                {"season": "%s", "matchday": "%s", "match": "%s vs %s", "race": %d, "description": "Test report\\nsecond line",
                 "decision": "Test verdict", "sourceLink": "https://example.test/%s/%d"}""".formatted(fixture.season().getName(), fixture.matchday().getLabel(),
                fixture.homeTeam().getShortName(), fixture.awayTeam().getShortName(), race, fixture.season().getId(), race);
    }

    private String raceId(int index) {
        return page.locator("#raceId option").nth(index).getAttribute("value");
    }

    private void shot(String name, int width) {
        page.screenshot(new Page.ScreenshotOptions().setPath(SCREENSHOTS.resolve("incidents-" + name + "-" + width + ".png")).setFullPage(true));
    }

    private void assertFits() {
        assertThat((Boolean) page.evaluate("document.documentElement.scrollWidth <= document.documentElement.clientWidth")).as("no sideways scrolling").isTrue();
    }
}
