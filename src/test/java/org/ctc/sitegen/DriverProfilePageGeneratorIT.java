package org.ctc.sitegen;

import org.ctc.sitegen.util.BaselineHtml;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.sql.DataSource;
import org.ctc.admin.TestDataService;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.sitegen.model.GenerationContext;
import org.flywaydb.core.Flyway;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.ctc.testsupport.SitegenTestDir;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

/**
 * Phase 62 Plan 4 — phase-aware driver-profile page tests.
 *
 * <p>Verifies the rewritten {@link DriverProfilePageGenerator} + {@code templates/site/driver-profile.html}
 * against:
 * <ul>
 *   <li>D-15: per-phase results sectioning visible only when driver's season has &ge;2 phases.</li>
 *   <li>SC4 byte-identity for single-REGULAR-LEAGUE seasons (Season 2026 ADR_Driver01 fixture).</li>
 *   <li>D-16: single driver-profile URL — no per-phase URL forks
 *       ({@code driver-profile-regular.html} / {@code driver-profile-playoff.html} must NOT exist).</li>
 *   <li>Per-phase heading order: REGULAR &rarr; PLAYOFF &rarr; PLACEMENT (LinkedHashMap insertion).</li>
 * </ul>
 */
@SpringBootTest
@ActiveProfiles("dev")
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DriverProfilePageGeneratorIT {

    private static final List<String> PER_PHASE_HEADINGS = List.of(
            "Regular Season Results", "Playoff Results", "Placement Phase Results");

    static final Path tempDir = SitegenTestDir.create("driver-profile");

    @DynamicPropertySource
    static void siteOutputDir(DynamicPropertyRegistry registry) {
        registry.add("ctc.site.output-dir", () -> tempDir.toString());
    }

    @Autowired private SiteGeneratorService siteGeneratorService;
    @Autowired private org.ctc.testsupport.SeededSite seeded;
    @Autowired private TestDataService testDataService;
    @Autowired private DataSource dataSource;
    @Autowired private DriverProfilePageGenerator driverProfilePageGenerator;
    @Autowired private org.ctc.domain.repository.SeasonPhaseRepository seasonPhases;
    @Autowired private DriverRankingPageGenerator rankings;
    @Autowired private MatchdaysPageGenerator matchdayPages;
    @Autowired private SeasonRepository seasonRepository;
    @Autowired private DriverRepository driverRepository;
    @Autowired private RaceLineupRepository raceLineupRepository;
    @Autowired private org.ctc.TestHelper testHelper;
    @Autowired private org.springframework.transaction.support.TransactionTemplate transactions;
    @Autowired private org.ctc.domain.repository.MatchdayRepository matchdays;
    @Autowired private org.ctc.domain.repository.RaceResultRepository raceResults;
    @Autowired private org.ctc.domain.repository.TrackRepository tracks;

    @Test
    @Transactional
    void givenFinishedResults_whenGeneratingHistory_thenShowTheTrackOfTheFinishedRace() throws IOException {
        // given
        var season = seasonRepository.findByYearAndNumber(2026, 99).getFirst();
        var guest = driverRepository.findByPsnId("Test_Guest_1").orElseThrow();
        var results = raceResults.findByDriverId(guest.getId()).stream()
                .filter(row -> row.getRace().getMatchday().getSeason().getId().equals(season.getId())).toList();
        assertThat(results).isNotEmpty();
        var track = tracks.save(new org.ctc.domain.model.Track("TEST-FINISHED-HISTORY-TRACK-81bf"));
        results.forEach(row -> {  row.getRace().setTrack(track); });
        var output = SitegenTestDir.create("private-driver-history");
        var context = new GenerationContext(output, season, "", season.getName(), false);
        // when
        driverProfilePageGenerator.generate(context, new SiteGeneratorService.GenerationResult());
        // then
        var profile = output.resolve(SiteAddresses.seasonDirectory(season.getId())).resolve("driver")
                .resolve(SiteAddresses.file(guest.getId()));
        var document = Jsoup.parse(Files.readString(profile));
        assertThat(document.select(".history-track")).isNotEmpty();
        assertThat(document.text()).as("a finished race no longer withholds its setup")
                .contains(guest.getPsnId(), "TEST-FINISHED-HISTORY-TRACK-81bf");
    }

    @MockitoBean private YouTubeScraperService youTubeScraperService;

    @BeforeAll
    void setUp() {
        given(youTubeScraperService.scrapeVideoId(anyString(), anyString()))
                .willReturn("dQw4w9WgXcQ");

        Flyway.configure()
                .dataSource(dataSource)
                .cleanDisabled(false)
                .locations("classpath:db/migration")
                .load()
                .clean();
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load()
                .migrate();

        testDataService.seed();
        saveResultInFirstPlayoffLeg();
        try {
            siteGeneratorService.generate();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** The seed only fields drivers in the playoffs, and lineups without a result stay private. */
    private void saveResultInFirstPlayoffLeg() {
        transactions.executeWithoutResult(status -> {
            var season = seasonRepository.findByYearAndNumber(2023, 1).getFirst();
            var driver = driverRepository.findByPsnId("ADR_Driver01").orElseThrow();
            var race = raceLineupRepository.findByDriverIdAndRaceMatchdaySeasonId(driver.getId(), season.getId()).stream()
                    .map(RaceLineup::getRace)
                    .filter(leg -> leg.getMatchday().getPhase().getPhaseType() == org.ctc.domain.model.PhaseType.PLAYOFF)
                    .findFirst().orElseThrow();
            raceResults.save(new org.ctc.domain.model.RaceResult(race, driver, 1, 1, false));
            var played = raceResults.findByRaceMatchdaySeasonId(seasonRepository.findByYearAndNumber(2026, 4).getFirst().getId()).getFirst().getRace();
            raceResults.save(new org.ctc.domain.model.RaceResult(played, testHelper.createDriver("Test_Unregistered", "Test Unregistered"), 11, 11, false));
        });
    }

    /**
     * D-15 / SC4: a driver in a single-REGULAR-LEAGUE season's profile MUST NOT contain any of the
     * per-phase result headings. Season 2026 ADR_Driver01 is the
     * canonical single-LEAGUE driver fixture.
     */
    @Test
    void givenLeagueOnlySeasonDriver_whenGenerate_thenNoPhaseHeadings() throws IOException {
        Path driverProfile = seeded.season(tempDir, 2026, 4)
                .resolve("driver").resolve(driverFile("ADR_Driver01"));
        assertThat(driverProfile).exists();
        String html = Files.readString(driverProfile);
        for (String heading : PER_PHASE_HEADINGS) {
            assertThat(html).as("LEAGUE-only driver profile must not contain '%s'", heading)
                    .doesNotContain(heading);
        }
    }

    /**
     * A pure guest — a driver who appears only in a RaceLineup for the season with no
     * SeasonDriver row — must still get a public driver-profile page (D-05). Driven directly
     * because the full SiteGeneratorService filters out "Test" seasons from the public site.
     */
    @Test
    @Transactional(readOnly = true)
    void givenPureGuestDriver_whenGenerate_thenProfilePageExists() throws IOException {
        // given — Test-Season 2026 (year=2026, number=99) seeded with pure guest Test_Guest_1
        var season = seasonRepository.findByYearAndNumber(2026, 99).getFirst();
        var ctx = new GenerationContext(tempDir, season, "", season.getName(), false);
        var result = new SiteGeneratorService.GenerationResult();

        // when
        driverProfilePageGenerator.generate(ctx, result);

        // then — a profile page exists for the lineup-only guest
        Path driverProfile = tempDir.resolve(SiteAddresses.seasonDirectory(season.getId()))
                .resolve("driver").resolve(driverFile("Test_Guest_1"));
        assertThat(driverProfile).exists();
        String html = Files.readString(driverProfile);
        assertThat(html).contains("Test_Guest_1");
    }

    /**
     * MARK-06: a guest race on the public driver-profile is marked with the star glyph and an
     * inline "as guest for &lt;SubTeamName&gt;" sub-label naming the actual fielding sub-team.
     */
    @Test
    @Transactional(readOnly = true)
    void givenPureGuestDriver_whenGenerate_thenGuestRaceMarkedWithStarAndSubLabel() throws IOException {
        // given
        var season = seasonRepository.findByYearAndNumber(2026, 99).getFirst();
        var ctx = new GenerationContext(tempDir, season, "", season.getName(), false);
        var genResult = new SiteGeneratorService.GenerationResult();
        var guest = driverRepository.findByPsnId("Test_Guest_1").orElseThrow();
        // The actual fielding sub-team names, scoped to the season (same source the generator uses).
        var guestSubTeams = raceLineupRepository.findByRaceMatchdaySeasonId(season.getId()).stream()
                .filter(RaceLineup::isGuest)
                .filter(rl -> rl.getDriver().getId().equals(guest.getId()))
                .map(rl -> rl.getTeam().getShortName())
                .distinct().toList();

        // when
        driverProfilePageGenerator.generate(ctx, genResult);

        // then — star glyph + inline sub-label naming the actual fielding sub-team
        Path profile = tempDir.resolve(SiteAddresses.seasonDirectory(season.getId()))
                .resolve("driver").resolve(driverFile("Test_Guest_1"));
        String html = Files.readString(profile);
        assertThat(html).contains("guest-marker");
        assertThat(html).contains("&#x2605;");
        assertThat(html).contains("as guest for");
        assertThat(guestSubTeams).isNotEmpty();
        assertThat(guestSubTeams).anyMatch(html::contains);
    }

    /**
     * SC4 byte-identity: the rendered driver-profile.html for a single-REGULAR-LEAGUE-season
     * driver MUST equal the captured baseline byte-for-byte.
     */
    @Test
    void givenLeagueOnlySeasonDriver_whenGenerate_thenLegacyByteIdentical() throws IOException {
        Path baseline = Path.of("src/test/resources/sitegen/baseline/single-league-driver-profile.html");
        Path generated = seeded.season(tempDir, 2026, 4)
                .resolve("driver").resolve(driverFile("ADR_Driver01"));
        assertThat(generated).exists();
        assertThat(BaselineHtml.unversioned(generated)).isEqualTo(Files.readString(baseline));
    }

    /**
     * D-15: a driver who participated in REGULAR + PLAYOFF (Season 2023 — ADR_Driver01 was assigned
     * via assignSeasonDrivers and the playoff results were created via createPlayoffRaces for
     * the 2023 semifinal Top-4 teams) MUST see per-phase headings on the page.
     *
     * <p>2023 has no PLACEMENT phase, so only REGULAR + PLAYOFF headings are expected.
     */
    @Test
    void givenMultiPhaseSeasonDriver_whenGenerate_thenPerPhaseHeadingsVisible() throws IOException {
        Path driverProfile = seeded.season(tempDir, 2023, 1)
                .resolve("driver").resolve(driverFile("ADR_Driver01"));
        assertThat(driverProfile).exists();
        Document doc = Jsoup.parse(Files.readString(driverProfile));
        var headingTexts = doc.select("h2.section-title, h3.section-title").stream()
                .map(e -> e.text())
                .toList();
        assertThat(headingTexts).contains("Regular Season Results");
        assertThat(headingTexts).contains("Playoff Results");
        // 2023 has no PLACEMENT phase
        assertThat(headingTexts).doesNotContain("Placement Phase Results");
    }

    /**
     * D-15: under each per-phase heading, only results from that phase should appear. The legacy
     * "Race History" section MUST disappear in favor of the per-phase sections.
     */
    @Test
    void givenMultiPhaseSeasonDriver_whenGenerate_thenResultsSectionedByPhase() throws IOException {
        Path driverProfile = seeded.season(tempDir, 2023, 1)
                .resolve("driver").resolve(driverFile("ADR_Driver01"));
        Document doc = Jsoup.parse(Files.readString(driverProfile));
        // Combined "Race History — ..." legacy heading must NOT appear when phase breakdown is on
        boolean legacyHeadingPresent = doc.select("h2.section-title, h3.section-title").stream()
                .anyMatch(h -> h.text().startsWith("Race History"));
        assertThat(legacyHeadingPresent)
                .as("Multi-phase driver-profile must NOT render the legacy 'Race History — ...' heading")
                .isFalse();
        // At least one results table should be present (per-phase). Each per-phase section has its
        // own results table — pick the first one as a smoke check.
        assertThat(doc.select("table tbody tr").size())
                .as("Per-phase results sectioning must still emit at least one result row")
                .isGreaterThanOrEqualTo(1);
    }

    /**
     * D-16: single driver-profile URL preserved per (season, entity) — no per-phase URL forks. The
     * generator MUST NOT emit {@code driver-profile-regular.html} or {@code driver-profile-playoff.html}
     * (or any other phase-suffixed variant) for any season.
     */
    @Test
    void givenMultiPhaseSeasonDriver_whenGenerate_thenSingleProfileUrl() {
        Path driverDir = seeded.season(tempDir, 2023, 1).resolve("driver");
        assertThat(driverDir.resolve(driverFile("ADR_Driver01").replace(".html", "-regular.html"))).doesNotExist();
        assertThat(driverDir.resolve(driverFile("ADR_Driver01").replace(".html", "-playoff.html"))).doesNotExist();
        assertThat(driverDir.resolve(driverFile("ADR_Driver01").replace(".html", "-placement.html"))).doesNotExist();
        // Also verify the stable canonical file IS present
        assertThat(driverDir.resolve(driverFile("ADR_Driver01"))).exists();
    }

    /**
     * D-15: when multiple per-phase sections are emitted, they must appear in canonical order:
     * REGULAR &rarr; PLAYOFF &rarr; PLACEMENT (LinkedHashMap insertion order from the helper).
     */
    @Test
    void givenMultiPhaseSeasonDriver_whenGenerate_thenPhaseHeadingsOrderedRegularPlayoffPlacement() throws IOException {
        Path driverProfile = seeded.season(tempDir, 2023, 1)
                .resolve("driver").resolve(driverFile("ADR_Driver01"));
        Document doc = Jsoup.parse(Files.readString(driverProfile));
        var perPhaseHeadings = doc.select("h2.section-title, h3.section-title").stream()
                .map(e -> e.text())
                .filter(PER_PHASE_HEADINGS::contains)
                .toList();
        // Expected order: REGULAR before PLAYOFF (2023 has no PLACEMENT)
        assertThat(perPhaseHeadings).containsExactly("Regular Season Results", "Playoff Results");
    }

    @Test
    @Transactional(readOnly = true)
    void givenGuestStarts_whenGenerate_thenOpponentIsOnlyTheOtherTeam() throws IOException {
        // given
        var season = seasonRepository.findByYearAndNumber(2026, 99).getFirst();
        var output = SitegenTestDir.create("guest-opponents");
        var context = new GenerationContext(output, season, "", season.getName(), false);

        // when
        driverProfilePageGenerator.generate(context, new SiteGeneratorService.GenerationResult());

        // then
        for (String psnId : List.of("Test_Guest_1", "Test_DualRole_1")) {
            var document = Jsoup.parse(Files.readString(output.resolve(SiteAddresses.seasonDirectory(season.getId())).resolve("driver")
                    .resolve(driverFile(psnId))));
            assertThat(document.select(".history-opponent").eachText())
                    .as(psnId + " started for a Bravo sub-team against Alpha").containsExactly("T-ALF");
            assertThat(document.select(".history-full-table tbody td:nth-child(2)").eachText()).containsExactly("T-ALF");
        }
    }

    @Test
    @Transactional
    void givenGuestFieldedOnlyForAnUpcomingRace_whenGenerate_thenNoProfileRevealsHim() throws IOException {
        // given
        var season = seasonRepository.findByYearAndNumber(2026, 4).getFirst();
        var guest = driverRepository.findByPsnId("Test_Guest_1").orElseThrow();
        fieldForUpcomingRace(testHelper.createMatchdayInRegularPhase(season, "Test Upcoming", 90), guest);

        // when
        var drivers = generate(season, "upcoming-guest");

        // then
        assertThat(drivers.resolve(SiteAddresses.file(guest.getId()))).doesNotExist();
    }

    @Test
    @Transactional
    void givenLineupForAnUpcomingPlayoffRace_whenGenerate_thenProfileShowsNoPlayoffSection() throws IOException {
        // given
        var season = seasonRepository.findByYearAndNumber(2023, 1).getFirst();
        var playoff = season.getPhases().stream()
                .filter(phase -> phase.getPhaseType() == org.ctc.domain.model.PhaseType.PLAYOFF).findFirst().orElseThrow();
        var lineups = raceLineupRepository.findByRaceMatchdaySeasonId(season.getId());
        var fieldedInPlayoff = lineups.stream().filter(row -> row.getRace().getMatchday().getPhase().getId().equals(playoff.getId()))
                .map(row -> row.getDriver().getId()).toList();
        var driver = lineups.stream().map(RaceLineup::getDriver)
                .filter(row -> !fieldedInPlayoff.contains(row.getId())).findFirst().orElseThrow();
        fieldForUpcomingRace(matchdays.save(new org.ctc.domain.model.Matchday(playoff, "Test Upcoming Final", 90)), driver);

        // when
        var drivers = generate(season, "upcoming-playoff");

        // then
        assertThat(Files.readString(drivers.resolve(SiteAddresses.file(driver.getId()))))
                .as("the playoff lineup stays private").doesNotContain("Playoff Results");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = org.ctc.domain.model.RaceOutcome.class, names = {"FINISHED", "DNS"})
    @Transactional
    void givenResultWithoutRegistrationAndLineup_whenGenerate_thenEveryDriverLinkOfTheSeasonLeadsToAPage(org.ctc.domain.model.RaceOutcome outcome) throws IOException {
        // given
        var season = seasonRepository.findByYearAndNumber(2026, 4).getFirst();
        var driver = testHelper.createDriver("Test_Result_Only", "Test Result Only");
        var race = raceResults.findByRaceMatchdaySeasonId(season.getId()).getFirst().getRace();
        var raceResult = new org.ctc.domain.model.RaceResult(race, driver, 0, 0, false);
        raceResult.setOutcome(outcome);
        race.getResults().add(raceResults.saveAndFlush(raceResult));
        var output = SitegenTestDir.create("result-only-driver-" + outcome);
        var context = new GenerationContext(output, season, "", season.getName(), false);

        // when
        var written = new SiteGeneratorService.GenerationResult();
        driverProfilePageGenerator.generate(context, written);
        rankings.generate(context, written);
        matchdayPages.generateDetails(context, written);

        // then
        var links = new java.util.TreeSet<Path>();
        for (var folder : List.of(context.directory(), context.directory().resolve("matchday"))) {
            try (var pages = Files.newDirectoryStream(folder, "*.html")) {
                for (var page : pages) {
                    Jsoup.parse(Files.readString(page)).select("main a[href*=driver/]").eachAttr("href")
                            .forEach(href -> links.add(folder.resolve(href).normalize()));
                }
            }
        }
        var profile = context.directory().resolve("driver").resolve(SiteAddresses.file(driver.getId()));
        assertThat(links).as("links to the driver").contains(profile).as("pages behind the links").allMatch(Files::exists);
        assertThat(Jsoup.parse(Files.readString(profile)).select(".history-opponent").eachText()).as("his side is unknown")
                .containsExactlyElementsOf(outcome == org.ctc.domain.model.RaceOutcome.DNS ? List.of()
                        : List.of(race.getHomeTeam().getShortName() + " vs " + race.getAwayTeam().getShortName()));
    }

    @Test
    @Transactional
    void givenResultWithoutLineupRowInAnotherPhase_whenGenerate_thenTheHistoryShowsEveryPhase() throws IOException {
        // given
        var season = seasonRepository.findByYearAndNumber(2023, 1).getFirst();
        var phases = season.getPhases().stream().collect(java.util.stream.Collectors.toMap(phase -> phase.getPhaseType(), phase -> phase));
        var driver = testHelper.createDriver("Test_Two_Phases", "Test Two Phases");
        var teams = raceLineupRepository.findByRaceMatchdaySeasonId(season.getId()).stream().map(RaceLineup::getTeam).distinct().limit(2).toList();
        phases.put(org.ctc.domain.model.PhaseType.PLACEMENT, seasonPhases.save(new org.ctc.domain.model.SeasonPhase(season,
                org.ctc.domain.model.PhaseType.PLACEMENT, org.ctc.domain.model.PhaseLayout.LEAGUE, 9)));
        for (var phase : phases.values()) {
            var day = matchdays.save(new org.ctc.domain.model.Matchday(phase, "Test Day " + phase.getPhaseType(), 90));
            var race = testHelper.createRace(day, testHelper.createMatch(day, teams.get(0), teams.get(1)));
            race.getResults().add(raceResults.save(new org.ctc.domain.model.RaceResult(race, driver, 1, 1, false)));
            if (phase.getPhaseType() != org.ctc.domain.model.PhaseType.PLAYOFF) raceLineupRepository.save(new RaceLineup(race, driver, teams.get(0)));
        }
        raceResults.flush();

        // when
        var profile = Jsoup.parse(Files.readString(generate(season, "two-phases").resolve(SiteAddresses.file(driver.getId()))));

        // then
        assertThat(profile.text()).contains("Test Day REGULAR", "Test Day PLAYOFF", "Test Day PLACEMENT");
        assertThat(profile.select(".profile-total-races").text()).isEqualTo("3");
    }

    @Test
    @Transactional
    void givenDriverFieldedOnlyInARaceWithoutAnyStart_whenGenerate_thenTheProfileNamesHisTeam() throws IOException {
        // given
        var season = seasonRepository.findByYearAndNumber(2026, 4).getFirst();
        var driver = testHelper.createDriver("Test_Only_DNS", "Test Only DNS");
        fieldForUpcomingRace(testHelper.createMatchdayInRegularPhase(season, "Test No Start", 90), driver);
        var row = raceLineupRepository.findByDriverIdAndRaceMatchdaySeasonId(driver.getId(), season.getId()).getFirst();
        var missed = new org.ctc.domain.model.RaceResult(row.getRace(), driver, 0, 0, false);
        missed.setOutcome(org.ctc.domain.model.RaceOutcome.DNS);
        raceResults.saveAndFlush(missed);

        // when
        var profile = Jsoup.parse(Files.readString(generate(season, "only-dns").resolve(SiteAddresses.file(driver.getId()))));

        // then
        assertThat(profile.select(".driver-header").text()).contains("Team: " + row.getTeam().getParentOrSelf().getShortName());
    }

    @Test
    void givenDriverWithoutRegistration_whenGenerate_thenTheDriverDirectoryListsHim() throws IOException {
        // when
        var row = Jsoup.parse(Files.readString(tempDir.resolve("drivers.html"))).select(".overview-row")
                .stream().filter(entry -> entry.select(".overview-row-name").text().equals("Test_Unregistered")).findFirst().orElseThrow();

        // then
        assertThat(tempDir.resolve(row.select(".overview-row-name").attr("href"))).exists();
        assertThat(row.select(".overview-row-team").text()).as("no team is known").isEmpty();
        assertThat(row.select(".season-tag")).hasSize(1);
    }

    private void fieldForUpcomingRace(org.ctc.domain.model.Matchday matchday, org.ctc.domain.model.Driver driver) {
        var teams = raceLineupRepository.findByRaceMatchdaySeasonId(matchday.getSeason().getId()).stream()
                .map(RaceLineup::getTeam).distinct().limit(2).toList();
        var race = testHelper.createRace(matchday, testHelper.createMatch(matchday, teams.get(0), teams.get(1)));
        raceLineupRepository.saveAndFlush(new RaceLineup(race, driver, teams.get(0), true));
    }

    private Path generate(org.ctc.domain.model.Season season, String folder) throws IOException {
        var output = SitegenTestDir.create(folder);
        driverProfilePageGenerator.generate(new GenerationContext(output, season, "", season.getName(), false), new SiteGeneratorService.GenerationResult());
        return output.resolve(SiteAddresses.seasonDirectory(season.getId())).resolve("driver");
    }

    private String driverFile(String psnId) {
        return SiteAddresses.file(driverRepository.findByPsnId(psnId).orElseThrow().getId());
    }
}
