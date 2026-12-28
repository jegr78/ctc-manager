package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.ctc.domain.service.PngConverter;
import org.ctc.testsupport.TestImages;
import org.springframework.test.util.AopTestUtils;
import org.ctc.sitegen.util.BaselineHtml;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.UUID;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.*;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

@SpringBootTest
@ActiveProfiles("dev")
@Tag("integration")
class SiteGeneratorFixtureIsolationIT {

    private String uniqueSuffix;

    @Autowired JdbcTemplate jdbc;
    private FixtureState initialState;
    @org.junit.jupiter.api.extension.RegisterExtension
    final org.junit.jupiter.api.extension.AfterEachCallback fixtureIsolation = context ->
            assertEquals(initialState, fixtureState(), "JUnit must restore the original fixture after every scenario");
    private record LinkState(UUID id, String name, String url, int position, java.sql.Timestamp createdAt, java.sql.Timestamp updatedAt) { }
    private record FixtureState(Map<String, Set<String>> rows, Set<UUID> activeSeasons, String output,
                                String uploads, List<LinkState> links, Map<UUID, java.time.LocalDateTime> seasonTimestamps) {
        @Override public String toString() {
            return "FixtureState[rows=" + rows.entrySet().stream().map(entry -> entry.getKey() + "=" + entry.getValue().size()).toList()
                    + ", activeSeasons=" + activeSeasons + ", output=" + output + ", uploads=" + uploads + ", links=" + links + "]";
        }
    }
    private List<LinkState> links() {
        return jdbc.query("select * from community_links order by sort_index", (row, index) -> new LinkState(row.getObject("id", UUID.class),
                row.getString("name"), row.getString("url"), row.getInt("sort_index"), row.getTimestamp("created_at"), row.getTimestamp("updated_at")));
    }
    private void restoreLinks() {
        jdbc.update("delete from community_links");
        for (var link : initialState.links()) jdbc.update("insert into community_links (id, name, url, sort_index, created_at, updated_at) values (?, ?, ?, ?, ?, ?)",
                link.id(), link.name(), link.url(), link.position(), link.createdAt(), link.updatedAt());
    }
    private FixtureState fixtureState() {
        var rows = new LinkedHashMap<String, Set<String>>();
        for (String table : List.of("seasons", "season_phases", "phase_teams", "season_teams", "season_drivers",
                "teams", "drivers", "psn_aliases", "cars", "tracks", "race_scorings", "match_scorings", "matchdays",
                "matches", "races", "race_results", "race_lineups", "playoffs", "playoff_rounds", "playoff_matchups", "site_slugs")) {
            rows.put(table, new HashSet<>(jdbc.query("select id from " + table, (row, index) -> row.getObject(1).toString())));
        }
        var active = new HashSet<UUID>();
        var observedSeasons = seasonRepository.findAll();
        observedSeasons.stream().filter(Season::isActive).forEach(row -> active.add(row.getId()));
        var timestamps = new LinkedHashMap<UUID, java.time.LocalDateTime>();
        observedSeasons.forEach(row -> timestamps.put(row.getId(), row.getUpdatedAt()));
        return new FixtureState(rows, active, siteProperties.getOutputDir(),
                (String) ReflectionTestUtils.getField(siteGeneratorService, "uploadDir"),
                links(), timestamps);
    }

    @Autowired org.ctc.TestHelper helper;
    @Autowired org.springframework.transaction.support.TransactionTemplate transactions;
    @Autowired SiteSlugRepository slugs;
    private final Set<UUID> ownedSeasons = new HashSet<>(), ownedTeams = new HashSet<>(), ownedDrivers = new HashSet<>();
    private final Set<UUID> ownedCars = new HashSet<>(), ownedTracks = new HashSet<>(), ownedRaceScorings = new HashSet<>(), ownedMatchScorings = new HashSet<>();
    private String originalOutputDir, originalUploadDir;

    private static <T> T remember(T row, Set<UUID> owned, java.util.function.Function<T, UUID> identifier) {
        owned.add(identifier.apply(row));
        return row;
    }
    private Season ownSeason(Season row) { return remember(seasonRepository.save(row), ownedSeasons, Season::getId); }
    private Team ownTeam(Team row) { return remember(teamRepository.save(row), ownedTeams, Team::getId); }
    private Driver ownDriver(Driver row) { return remember(driverRepository.save(row), ownedDrivers, Driver::getId); }
    private Car ownCar(Car row) { return remember(carRepository.save(row), ownedCars, Car::getId); }
    private Track ownTrack(Track row) { return remember(trackRepository.save(row), ownedTracks, Track::getId); }
    private RaceScoring ownRaceScoring(RaceScoring row) { return remember(raceScoringRepository.save(row), ownedRaceScorings, RaceScoring::getId); }
    private MatchScoring ownMatchScoring(MatchScoring row) { return remember(matchScoringRepository.save(row), ownedMatchScorings, MatchScoring::getId); }

    @AfterEach
    void tearDown() {
        try {
            transactions.executeWithoutResult(status -> {
                for (UUID id : ownedSeasons) {
                    for (var phase : seasonPhaseRepository.findBySeasonIdOrderBySortIndex(id)) {
                        phaseTeamRepository.deleteAll(phaseTeamRepository.findByPhaseId(phase.getId()));
                        phase.setRaceScoring(null);
                        phase.setMatchScoring(null);
                    }
                }
                phaseTeamRepository.flush();
                seasonPhaseRepository.flush();
                for (var row : seasonRepository.findAllById(ownedSeasons)) helper.deleteSeasonCascade(row);
                seasonRepository.flush();
                slugs.deleteAll(slugs.findAll().stream().filter(row -> !initialState.rows().get("site_slugs").contains(row.getId().toString())).toList());
                slugs.flush();
                for (var row : teamRepository.findAllById(ownedTeams)) row.setParentTeam(null);
                teamRepository.flush();
                driverRepository.deleteAllById(ownedDrivers); driverRepository.flush();
                teamRepository.deleteAllById(ownedTeams); teamRepository.flush();
                carRepository.deleteAllById(ownedCars);
                trackRepository.deleteAllById(ownedTracks);
                raceScoringRepository.deleteAllById(ownedRaceScorings);
                matchScoringRepository.deleteAllById(ownedMatchScorings);
                for (UUID id : initialState.activeSeasons()) assertEquals(1, jdbc.update("update seasons set active = true where id = ?", id));
                seasonRepository.flush();
            });
        } finally {
            siteProperties.setOutputDir(originalOutputDir);
            restoreLinks();
            siteGeneratorService.setUploadDir(originalUploadDir);
        }
        ownedSeasons.clear(); ownedTeams.clear(); ownedDrivers.clear(); ownedCars.clear(); ownedTracks.clear();
        ownedRaceScorings.clear(); ownedMatchScorings.clear();
    }


    @Test
    void everyGeneratedSeasonPageKeepsItsOwningRuleDocuments() throws Exception {
        season.setRulebookUrl("https://example.org/current/rules");
        season.setRacingEtiquetteUrl("https://example.org/current/etiquette");
        transactions.executeWithoutResult(status -> {
            var current = seasonRepository.findByIdForUpdate(season.getId()).orElseThrow();
            current.setRulebookUrl(season.getRulebookUrl());
            current.setRacingEtiquetteUrl(season.getRacingEtiquetteUrl());
        });
        var archived = new Season("Gen Archived Documents " + uniqueSuffix, 2025, 2);
        archived.setRulebookUrl("https://example.org/archive/rules");
        archived.setRacingEtiquetteUrl("https://example.org/archive/etiquette");
        ownSeason(archived);
        setupRegularPhase(archived);
        siteGeneratorService.generate();
        for (var owner : List.of(season, archived)) {
            var directory = tempDir.resolve("season").resolve(owner.getId().toString());
            assertTrue(Files.isDirectory(directory));
            try (var paths = Files.walk(directory)) {
                var pages = paths.filter(path -> path.toString().endsWith(".html")).toList();
                assertFalse(pages.isEmpty());
                for (var page : pages) {
                    var document = Jsoup.parse(Files.readString(page));
                    assertEquals(List.of(owner.getRulebookUrl(), owner.getRacingEtiquetteUrl()),
                            document.select(".subnav a[target='_blank']").eachAttr("href"), page.toString());
                }
            }
        }
        var global = Jsoup.parse(Files.readString(tempDir.resolve("index.html")));
        assertTrue(global.select("a[href='https://example.org/current/rules']").isEmpty());
    }

    @Test
    void givenConsecutiveGenerationScenarios_whenCleaningTheirFixtures_thenRestoreOriginalRowsAndActiveSeason() throws IOException {
        var expected = initialState;
        givenDriverWithTeamChange_whenGenerate_thenAlltimeDriverRankingShowsAllTeams();
        tearDown();
        assertEquals(expected, fixtureState(), "The multi-season scenario must restore its original database state");
        setUp();
        givenRaceLineupWithSubTeam_whenGenerate_thenDriverAttributedToSubTeam();
        tearDown();
        assertEquals(expected, fixtureState(), "The subteam scenario must leave no graph or slug rows behind");
        setUp();
    }

    @Autowired
    private SiteGeneratorService siteGeneratorService;

    @Autowired
    private SiteProperties siteProperties;

    @Autowired
    private SeasonRepository seasonRepository;

    @Autowired
    private TeamRepository teamRepository;

    @Autowired
    private DriverRepository driverRepository;

    @Autowired
    private SeasonDriverRepository seasonDriverRepository;

    @Autowired
    private MatchdayRepository matchdayRepository;

    @Autowired
    private RaceRepository raceRepository;

    @Autowired
    private CarRepository carRepository;

    @Autowired
    private TrackRepository trackRepository;

    @Autowired
    private MatchRepository matchRepository;

    @Autowired
    private RaceScoringRepository raceScoringRepository;

    @Autowired
    private MatchScoringRepository matchScoringRepository;

    @Autowired
    private RaceLineupRepository raceLineupRepository;

    @Autowired
    private PlayoffRepository playoffRepository;

    @Autowired
    private org.ctc.domain.service.PlayoffService playoffService;

    @Autowired
    private org.ctc.domain.repository.PlayoffMatchupRepository playoffMatchupRepository;

    @Autowired
    private SeasonTeamRepository seasonTeamRepository;

    @Autowired
    private org.ctc.domain.repository.SeasonTeamPersonRepository seasonTeamPeople;

    @Autowired
    private SeasonPhaseRepository seasonPhaseRepository;

    @Autowired
    private PhaseTeamRepository phaseTeamRepository;

    @Autowired
    private org.ctc.domain.service.ScoringService scoringService;

    @MockitoBean
    private YouTubeScraperService youTubeScraperService;

    @TempDir
    Path tempDir;

    private Season season;
    private Race testRace;
    private Driver driver1;
    private org.ctc.domain.model.RaceScoring raceScoring;
    private org.ctc.domain.model.MatchScoring matchScoring;

    @BeforeEach
    void setUp() {
        initialState = fixtureState();
        originalOutputDir = siteProperties.getOutputDir();
        originalUploadDir = (String) ReflectionTestUtils.getField(siteGeneratorService, "uploadDir");
        given(youTubeScraperService.scrapeVideoId(anyString(), anyString()))
                .willReturn("dQw4w9WgXcQ");

        uniqueSuffix = UUID.randomUUID().toString().substring(0, 8);

        for (UUID id : initialState.activeSeasons()) assertEquals(1, jdbc.update("update seasons set active = false where id = ?", id));

        raceScoring = ownRaceScoring(
                new RaceScoring("Gen RS " + uniqueSuffix, "20,17,14,12,10,8,7,6,5,4,3,2", "3,2,1", 2));
        matchScoring = ownMatchScoring(
                new MatchScoring("Gen MS " + uniqueSuffix, 3, 1, 0));

        // scoring lives on SeasonPhase, attached below.
        season = new Season("Gen Season " + uniqueSuffix, 2026, 1);
        season.setActive(true);
        ownSeason(season);

        var tnr = ownTeam(new Team("The Neutrals Racing " + uniqueSuffix, "GTNR" + uniqueSuffix));
        var p1r = ownTeam(new Team("Project One Racing " + uniqueSuffix, "GP1R" + uniqueSuffix));

        season.addTeam(tnr);
        season.addTeam(p1r);
        ownSeason(season);

        driver1 = ownDriver(new Driver("gen_panic_" + uniqueSuffix, "panicpotato"));
        var driver2 = ownDriver(new Driver("gen_levit_" + uniqueSuffix, "LEVITIUS"));
        var driver3 = ownDriver(new Driver("gen_valky_" + uniqueSuffix, "P1R_Valkyrie"));
        var driver4 = ownDriver(new Driver("gen_motor_" + uniqueSuffix, "motorstormhero"));

        seasonDriverRepository.save(new SeasonDriver(season, driver1, tnr));
        seasonDriverRepository.save(new SeasonDriver(season, driver2, tnr));
        seasonDriverRepository.save(new SeasonDriver(season, driver3, p1r));
        seasonDriverRepository.save(new SeasonDriver(season, driver4, p1r));

        // Phase-setup is required by DriverRankingService + StandingsService (the bridge
        // delegates to findAllPhases). Scoring lives on the SeasonPhase, so the test-class
        // scoring fields are attached here.
        var regularPhase = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.LEAGUE, 1);
        regularPhase.setRaceScoring(raceScoring);
        regularPhase.setMatchScoring(matchScoring);
        regularPhase = seasonPhaseRepository.save(regularPhase);
        // ensure season.getPhases() exposes the persisted phase so that
        // PhaseTestFixtures.matchdayInRegularPhase can find it (avoids a transient phase reference).
        season.getPhases().add(regularPhase);
        // PhaseTeam rows required by StandingsService.calculateStandings(phaseId)
        phaseTeamRepository.save(new PhaseTeam(regularPhase, tnr));
        phaseTeamRepository.save(new PhaseTeam(regularPhase, p1r));

        var matchday = matchdayRepository.save(new Matchday(regularPhase, "Spieltag 1", 1));
        var testTrack = ownTrack(new Track("Tsukuba " + uniqueSuffix, "Japan"));
        var testCar = ownCar(new Car("Mazda " + uniqueSuffix, "RX-Vision GT3"));
        var match = matchRepository.save(new Match(matchday, tnr, p1r));
        var race = new Race();
        race.setMatchday(matchday);
        race.setMatch(match);
        race.setTrack(testTrack);
        race.setCar(testCar);

        var r1 = new RaceResult(race, driver1, 1, 1, false);
        var r2 = new RaceResult(race, driver2, 3, 3, false);
        var r3 = new RaceResult(race, driver3, 2, 2, true);
        var r4 = new RaceResult(race, driver4, 4, 4, false);
        scoringService.calculatePoints(r1, raceScoring);
        scoringService.calculatePoints(r2, raceScoring);
        scoringService.calculatePoints(r3, raceScoring);
        scoringService.calculatePoints(r4, raceScoring);
        race.getResults().add(r1);
        race.getResults().add(r2);
        race.getResults().add(r3);
        race.getResults().add(r4);
        testRace = raceRepository.save(race);

        // Set match scores
        match.setHomeScore(r1.getPointsTotal() + r2.getPointsTotal());
        match.setAwayScore(r3.getPointsTotal() + r4.getPointsTotal());
        matchRepository.save(match);

        // Override output dir for test
        siteGeneratorService.setOutputDir(tempDir.toString());
    }

    private Path seasonDir() {
        return tempDir.resolve("season").resolve(season.getId().toString());
    }

    private String matchdayPage() {
        return "matchday/" + testRace.getMatchday().getId() + ".html";
    }

    /**
     * creates a REGULAR phase + LEAGUE PhaseTeam rows for a production
     * season so that the phase-aware SiteGenerator surface (findRegularPhase) does not throw
     * EntityNotFoundException at runtime. Required for any production-style season created
     * outside the @BeforeEach setUp block. Test seasons (name containing "Test") are filtered
     * before they reach the phase-aware path, so this helper is NOT needed for them.
     */
    private void setupRegularPhase(Season s) {
        // scoring lives on SeasonPhase only — reuse the test-class scoring fields.
        var regular = new SeasonPhase(s, PhaseType.REGULAR, PhaseLayout.LEAGUE, 1);
        regular.setRaceScoring(raceScoring);
        regular.setMatchScoring(matchScoring);
        regular = seasonPhaseRepository.save(regular);
        s.getPhases().add(regular);
        for (var st : s.getSeasonTeams()) {
            phaseTeamRepository.save(new PhaseTeam(regular, st.getTeam()));
        }
    }

    @Test
    void givenActiveSeason_whenGenerate_thenCreatesIndexPage() {
        // when
        var result = siteGeneratorService.generate();

        // then
        assertFalse(result.hasErrors(), "Errors: " + result.getErrors());
        assertTrue(result.getPagesGenerated() > 0);
        assertTrue(Files.exists(tempDir.resolve("index.html")));
    }

    @Test
    void givenActiveSeasonExcludedFromTheSite_whenGenerate_thenNoPageLinksToIt() throws IOException {
        // given
        season.setName("Gen Test Season " + uniqueSuffix);
        assertEquals(1, jdbc.update("update seasons set name = ? where id = ?", season.getName(), season.getId()));
        var slug = season.getId();

        // when
        var result = siteGeneratorService.generate();

        // then
        assertFalse(result.hasErrors(), "Errors: " + result.getErrors());
        assertFalse(Files.exists(tempDir.resolve("season/" + slug)), "the test season gets no pages");
        assertFalse(Files.readString(tempDir.resolve("index.html")).contains("season/" + slug + "/"),
                "the navigation must not point at an ungenerated season");
    }

    @Test
    void givenActiveSeason_whenGenerate_thenCreatesStandingsPage() {
        // when
        siteGeneratorService.generate();

        // then
        assertTrue(Files.exists(seasonDir().resolve("standings.html")), "standings.html should exist");
    }

    @Test
    void givenActiveSeason_whenGenerate_thenCreatesDriverRankingPage() {
        // when
        siteGeneratorService.generate();

        // then
        assertTrue(Files.exists(seasonDir().resolve("driver-ranking.html")), "driver-ranking.html should exist");
    }

    @Test
    void givenMatchdayData_whenGenerate_thenCreatesMatchdayPage() {
        // when
        siteGeneratorService.generate();

        // then
        assertTrue(Files.exists(seasonDir().resolve(matchdayPage())), "matchday page should exist");
    }

    @Test
    void givenTwoTeams_whenGenerate_thenCreatesTeamProfilePages() {
        // when
        siteGeneratorService.generate();

        // then
        var teamDir = seasonDir().resolve("team");
        assertTrue(Files.exists(teamDir), "team directory should exist");
        // Check that at least 2 team profiles were generated
        try (var files = Files.list(teamDir)) {
            assertTrue(files.count() >= 2, "Should have at least 2 team profiles");
        } catch (IOException e) {
            fail("Could not list team directory: " + e.getMessage());
        }
    }

    @Test
    void givenFourDrivers_whenGenerate_thenCreatesDriverProfilePages() {
        // when
        siteGeneratorService.generate();

        // then
        var driverDir = seasonDir().resolve("driver");
        assertTrue(Files.exists(driverDir), "driver directory should exist");
        try (var files = Files.list(driverDir)) {
            assertTrue(files.count() >= 4, "Should have at least 4 driver profiles");
        } catch (IOException e) {
            fail("Could not list driver directory: " + e.getMessage());
        }
    }

    @Test
    void givenActiveSeason_whenGenerate_thenCreatesArchivePage() {
        // when
        siteGeneratorService.generate();

        // then
        assertTrue(Files.exists(tempDir.resolve("archive.html")));
    }

    @Test
    void givenRaceResults_whenGenerate_thenStandingsPageContainsRows() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(seasonDir().resolve("standings.html"));
        var doc = Jsoup.parse(html);

        var rows = doc.select("tbody tr");
        assertFalse(rows.isEmpty(), "Standings table should have rows");
    }

    @Test
    void givenDriversWithPsnIds_whenGenerate_thenDriverRankingContainsDriverPsnIds() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(seasonDir().resolve("driver-ranking.html"));
        var doc = Jsoup.parse(html);

        var tableText = doc.select("table").text();
        assertTrue(tableText.contains("gen_panic_" + uniqueSuffix), "Ranking should contain driver PSN IDs");
    }

    @Test
    void givenGeneratedSite_whenReadIndexPage_thenContainsInternalLinks() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var indexHtml = Files.readString(tempDir.resolve("index.html"));
        var doc = Jsoup.parse(indexHtml);

        var links = doc.select("a[href]");
        assertFalse(links.isEmpty(), "Index page should contain links");
    }

    @Test
    void givenRaceLineupWithSubTeam_whenGenerate_thenDriverAttributedToSubTeam() throws IOException {
        // given — create sub-team and RaceLineup pointing driver1 to sub-team
        var subTeam = new Team("Sub Team " + uniqueSuffix, "GSUB" + uniqueSuffix);
        subTeam.setParentTeam(testRace.getHomeTeam());
        ownTeam(subTeam);
        raceLineupRepository.save(new RaceLineup(testRace, driver1, subTeam));

        // when
        siteGeneratorService.generate();

        // then — matchday page should show sub-team short name for driver1
        var html = Files.readString(seasonDir().resolve(matchdayPage()));
        assertTrue(html.contains("GSUB" + uniqueSuffix),
                "Driver1 should be attributed to sub-team via RaceLineup, not parent team");
    }

    @Test
    void givenByeRaceInSeason_whenGenerate_thenCompletesWithoutNPE() {
        // given — add a bye race on a separate matchday
        // re-fetch the persisted REGULAR phase so the matchday FK resolves.
        var bByeRegular = seasonPhaseRepository.findBySeasonIdAndPhaseType(season.getId(), PhaseType.REGULAR).orElseThrow();
        var byeMatchday = matchdayRepository.save(new Matchday(bByeRegular, "Bye Matchday", 2));
        var homeTeam = teamRepository.findAll().stream()
                .filter(t -> t.getShortName().startsWith("GTNR"))
                .findFirst().orElseThrow();
        var byeMatch = new Match(byeMatchday, homeTeam, null);
        byeMatch.setBye(true);
        matchRepository.save(byeMatch);

        var byeRace = new Race();
        byeRace.setMatchday(byeMatchday);
        byeRace.setMatch(byeMatch);
        raceRepository.save(byeRace);

        // when
        var result = siteGeneratorService.generate();

        // then
        assertFalse(result.hasErrors(), "Bye race should not cause errors: " + result.getErrors());
        assertTrue(result.getPagesGenerated() > 0);
    }

    @Test
    void givenSeason_whenGenerate_thenArchiveContainsTheSeasonById() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(tempDir.resolve("archive.html"));
        var doc = Jsoup.parse(html);
        var seasonId = season.getId();
        var links = doc.select("a[href*='season/" + seasonId + "/standings.html']");
        assertFalse(links.isEmpty(),
                "Archive should link to season/" + seasonId + "/standings.html but found: "
                + doc.select("a[href*='season/']").stream().map(e -> e.attr("href")).toList());
    }


    @Test
    void whenGenerate_thenNavLinksToAlltimePages() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(tempDir.resolve("index.html"));
        var doc = Jsoup.parse(html);
        var standingsLinks = doc.select(".nav-links a[href*='alltime-standings.html']");
        assertFalse(standingsLinks.isEmpty(),
                "Nav should contain link to alltime-standings.html");
        var driverRankingLinks = doc.select(".nav-links a[href*='alltime-driver-ranking.html']");
        assertFalse(driverRankingLinks.isEmpty(),
                "Nav should contain link to alltime-driver-ranking.html");
    }

    @Test
    void givenActiveSeason_whenGenerate_thenRootPagesHaveNoAbsolutePaths() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(tempDir.resolve("index.html"));
        var doc = Jsoup.parse(html);
        var absoluteLinks = doc.select("a[href^='/']");
        assertTrue(absoluteLinks.isEmpty(),
                "Root-level pages should have no absolute /... links but found: "
                + absoluteLinks.stream().map(e -> e.attr("href")).toList());
    }

    @Test
    void givenTeamWithLogo_whenGenerate_thenLogoCopiedAndLinkedRelatively(@TempDir Path uploadBase) throws IOException {
        // given — create a fake logo file in a separate temp uploadDir
        // NOTE: uploadBase must be OUTSIDE tempDir (the output dir) so cleanOutputDirectory
        // does not delete it before generate() copies logos to assets.
        var logoRelPath = "teams/test-uuid/test-logo.png";
        var logoFile = uploadBase.resolve(logoRelPath);
        Files.createDirectories(logoFile.getParent());
        Files.writeString(logoFile, "fake-png-content");

        // Set uploadDir on the service to point to our temp uploads
        siteGeneratorService.setUploadDir(uploadBase.toString());

        // Set logoUrl on first team (matching the /uploads/ prefix convention)
        var teams = teamRepository.findAll();
        var testTeam = teams.stream()
                .filter(t -> t.getShortName().startsWith("GTNR" + uniqueSuffix))
                .findFirst().orElseThrow();
        testTeam.setLogoUrl("/uploads/" + logoRelPath);
        ownTeam(testTeam);

        // when
        siteGeneratorService.generate();

        // then — logo file copied to assets
        var copiedLogo = tempDir.resolve("assets/img/logos/" + logoRelPath);
        assertTrue(Files.exists(copiedLogo),
                "Logo should be copied to assets/img/logos/" + logoRelPath);

        // then — team-profile HTML uses relative path, not /uploads/
        var teamProfileDir = seasonDir().resolve("team");
        var profileHtml = Files.readString(teamProfileDir.resolve(testTeam.getId() + ".html"));
        var profileDoc = Jsoup.parse(profileHtml);
        var logoImgs = profileDoc.select("img.team-logo");
        assertFalse(logoImgs.isEmpty(), "Team profile should have a logo image");
        var imgSrc = logoImgs.first().attr("src");
        assertFalse(imgSrc.startsWith("/uploads/"),
                "Logo src should be a relative static asset path, not /uploads/... but was: " + imgSrc);
        assertTrue(imgSrc.contains("img/logos/"),
                "Logo src should contain img/logos/ path but was: " + imgSrc);
    }


    @Test
    void givenLogoThatNeedsNewPixels_whenGenerate_thenItIsConvertedOnceAndEveryPageNamesTheNewFile(@TempDir Path uploadBase) throws IOException {
        // given
        byte[] photo = TestImages.turned(TestImages.jpeg(64, 48));
        Files.write(Files.createDirectories(uploadBase.resolve("teams/t")).resolve("photo.jpg"), photo);
        siteGeneratorService.setUploadDir(uploadBase.toString());
        var testTeam = teamRepository.findAll().stream()
                .filter(t -> t.getShortName().startsWith("GTNR" + uniqueSuffix)).findFirst().orElseThrow();
        testTeam.setLogoUrl("/uploads/teams/t/photo.jpg");
        ownTeam(testTeam);
        var converter = mock(PngConverter.class);
        byte[] png = TestImages.png(64, 48);
        when(converter.reencode(any(), anyInt(), anyInt())).thenReturn(png);
        Object generator = AopTestUtils.getUltimateTargetObject(siteGeneratorService);
        Object original = ReflectionTestUtils.getField(generator, "pngConverter");
        ReflectionTestUtils.setField(generator, "pngConverter", converter);

        // when
        try {
            siteGeneratorService.generate();
        } finally {
            ReflectionTestUtils.setField(generator, "pngConverter", original);
        }

        // then
        verify(converter, times(1)).reencode(eq(photo), anyInt(), anyInt());
        assertThat(tempDir.resolve("assets/img/logos/teams/t/photo.jpg.png")).hasBinaryContent(png);
        assertThat(tempDir.resolve("assets/img/logos/teams/t/photo.jpg")).doesNotExist();
        int references = 0;
        try (var pages = Files.walk(tempDir)) {
            for (var page : pages.filter(file -> file.toString().endsWith(".html")).toList()) {
                for (var image : Jsoup.parse(Files.readString(page)).select("img[src*=teams/t/photo]")) {
                    references++;
                    assertThat(BaselineHtml.withoutVersion(image.attr("src"))).as(page.toString()).endsWith("img/logos/teams/t/photo.jpg.png");
                }
            }
        }
        assertThat(references).as("season pages, directory and career page").isGreaterThan(2);
    }

    @Test
    void givenSeasonLogo_whenGenerate_thenSeasonProfileDirectoryAndCareerShowItInsteadOfTheTeamLogo(@TempDir Path uploadBase) throws IOException {
        // given
        for (String file : List.of("teams/t/team-logo.png", "season-teams/s/season-logo.png")) {
            Files.createDirectories(uploadBase.resolve(file).getParent());
            Files.writeString(uploadBase.resolve(file), file);
        }
        siteGeneratorService.setUploadDir(uploadBase.toString());
        var testTeam = teamRepository.findAll().stream()
                .filter(t -> t.getShortName().startsWith("GTNR" + uniqueSuffix)).findFirst().orElseThrow();
        testTeam.setLogoUrl("/uploads/teams/t/team-logo.png");
        ownTeam(testTeam);
        var seasonTeam = seasonTeamRepository.findBySeasonIdAndTeamId(season.getId(), testTeam.getId()).orElseThrow();
        seasonTeam.setLogoUrl("/uploads/season-teams/s/season-logo.png");
        seasonTeamRepository.save(seasonTeam);
        // when
        siteGeneratorService.generate();
        // then
        var slug = testTeam.getId();
        var profile = Jsoup.parse(Files.readString(seasonDir().resolve("team").resolve(slug + ".html")));
        assertTrue(BaselineHtml.withoutVersion(profile.select("img.team-logo").attr("src")).endsWith("img/logos/season-teams/s/season-logo.png"),
                "The season profile shows the season logo: " + profile.select("img.team-logo").attr("src"));
        var directory = Jsoup.parse(Files.readString(tempDir.resolve("teams.html")));
        assertTrue(directory.select("img[src*=season-logo.png]").size() == 1, "The teams directory shows the current season logo");
        var career = Jsoup.parse(Files.readString(tempDir.resolve("team").resolve(slug + ".html")));
        assertTrue(BaselineHtml.withoutVersion(career.select("img.team-logo").attr("src")).equals("../assets/img/logos/season-teams/s/season-logo.png"),
                "The career page shows the current logo: " + career.select("img.team-logo").attr("src"));
    }

    @Test
    void givenPeopleOfASeasonTeam_whenGenerate_thenNoPublishedFileNamesThem() throws IOException {
        // given
        var seasonTeam = seasonTeamRepository.findBySeasonId(season.getId()).getFirst();
        var person = new org.ctc.domain.model.SeasonTeamPerson(seasonTeam);
        person.setRole(org.ctc.domain.model.TeamRole.MANAGER);
        person.setName("PrivatePersonOfTheTeam");
        person.setDiscordUserId("323456789012345678");
        seasonTeamPeople.saveAndFlush(person);

        // when
        siteGeneratorService.generate();

        // then
        try (var published = Files.walk(tempDir)) {
            for (var file : published.filter(Files::isRegularFile).toList()) {
                var content = Files.readString(file, java.nio.charset.StandardCharsets.ISO_8859_1);
                assertFalse(content.contains(person.getName()) || content.contains(person.getDiscordUserId()), "No person in " + file);
            }
        }
    }

    @Test
    void givenSeason_whenGenerate_thenHeroContainsCommunityTeamCupTitle() throws IOException {
        // when
        siteGeneratorService.generate();

        // then — Phase 48: hero h1 must contain "COMMUNITY TEAM CUP"
        var html = Files.readString(tempDir.resolve("index.html"));
        var doc = Jsoup.parse(html);
        var heroTitle = doc.selectFirst(".hero h1");
        assertNotNull(heroTitle, "Hero section must have an h1 element");
        assertTrue(heroTitle.text().toUpperCase().contains("COMMUNITY TEAM CUP"),
                "Hero h1 must contain 'COMMUNITY TEAM CUP' but was: " + heroTitle.text());
    }

    @Test
    void givenSeason_whenGenerate_thenArchiveNamesTheSeasonWithItsYear() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(tempDir.resolve("archive.html"));
        var doc = Jsoup.parse(html);
        assertTrue(doc.select(".archive-season h2").eachText().contains(season.title()), "archive card should show " + season.title());
        assertTrue(doc.select("#archiveTable .archive-title").eachText().contains(season.title()),
                "archive table should show " + season.title());
    }

    @Test
    void givenMultipleSeasons_whenGenerate_thenArchiveIsSortedByYearDescending() throws IOException {
        // given — add a season from an earlier year and one from a later year
        // scoring lives on the REGULAR phase, set inside setupRegularPhase.
        var earlier = new Season("Earlier Era " + uniqueSuffix, 2023, 1);
        ownSeason(earlier);
        setupRegularPhase(earlier); // production seasons need a REGULAR phase
        var later = new Season("Future Era " + uniqueSuffix, 2028, 2);
        ownSeason(later);
        setupRegularPhase(later); //
        // when
        siteGeneratorService.generate();

        // then — rows should be ordered 2028, 2026, 2023
        var doc = Jsoup.parse(Files.readString(tempDir.resolve("archive.html")));
        var rows = doc.select("tbody tr");
        assertTrue(rows.size() >= 3, "archive should list at least the three seasons");
        var years = rows.stream()
                .map(r -> Integer.parseInt(r.attr("data-year")))
                .toList();
        assertEquals(years.stream().sorted((a, b) -> Integer.compare(b, a)).toList(), years,
                "archive rows should default to descending year order but were: " + years);
    }

    @Test
    void givenArchive_whenGenerate_thenSeasonHeaderIsSortable() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(tempDir.resolve("archive.html")));
        var sortableHeader = doc.selectFirst("thead th.sortable");
        assertNotNull(sortableHeader,
                "archive should expose a sortable season header to let users toggle sort order");
        assertEquals("desc", sortableHeader.attr("data-sort"),
                "default sort indicator should be descending");
        var rows = doc.select("tbody tr");
        assertFalse(rows.isEmpty(), "archive should have at least one season row");
        for (var row : rows) {
            assertFalse(row.attr("data-year").isBlank(),
                    "every archive row should carry a data-year attribute for client-side sorting");
        }
    }

    @Test
    void givenSeason_whenGenerate_thenTeamProfileHasSeasonMeta() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var teamDir = seasonDir().resolve("team");
        try (var files = Files.list(teamDir)) {
            var firstProfile = files.filter(p -> p.toString().endsWith(".html")).findFirst().orElseThrow();
            var html = Files.readString(firstProfile);
            var doc = Jsoup.parse(html);
            var meta = doc.select(".season-meta");
            assertFalse(meta.isEmpty(), ".season-meta element should exist on team profile page");
            assertTrue(meta.text().contains("2026"), "team profile season-meta should contain year 2026");
        }
    }

    @Test
    void givenSeason_whenGenerate_thenDriverProfileHasSeasonMeta() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var driverDir = seasonDir().resolve("driver");
        try (var files = Files.list(driverDir)) {
            var firstProfile = files.filter(p -> p.toString().endsWith(".html")).findFirst().orElseThrow();
            var html = Files.readString(firstProfile);
            var doc = Jsoup.parse(html);
            var meta = doc.select(".season-meta");
            assertFalse(meta.isEmpty(), ".season-meta element should exist on driver profile page");
            assertTrue(meta.text().contains("2026"), "driver profile season-meta should contain year 2026");
        }
    }

    @Test
    void givenDriverWithAliases_whenGenerate_thenDriverProfileListsAliases() throws IOException {
        // given
        driver1.addAlias("panic_alt_" + uniqueSuffix);
        driver1.addAlias("panic_old_" + uniqueSuffix);
        ownDriver(driver1);

        // when
        siteGeneratorService.generate();

        // then
        var profile = seasonDir().resolve("driver")
                .resolve(driver1.getId() + ".html");
        assertTrue(Files.exists(profile), "driver profile should exist for driver1");
        var html = Files.readString(profile);
        assertTrue(html.contains("panic_alt_" + uniqueSuffix),
                "driver profile should list the first PSN alias");
        assertTrue(html.contains("panic_old_" + uniqueSuffix),
                "driver profile should list the second PSN alias");
        var doc = Jsoup.parse(html);
        var aliasSection = doc.select(".driver-aliases");
        assertFalse(aliasSection.isEmpty(),
                ".driver-aliases element should exist on driver profile page");
    }

    @Test
    void givenDriverWithoutAliases_whenGenerate_thenDriverProfileOmitsAliasSection() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var profile = seasonDir().resolve("driver")
                .resolve(driver1.getId() + ".html");
        var doc = Jsoup.parse(Files.readString(profile));
        assertTrue(doc.select(".driver-aliases").isEmpty(),
                "alias section should not render when driver has no aliases");
    }


    @Test
    void givenSeason_whenGenerate_thenDriverProfileRaceHistoryHeadingContainsSeasonTitle() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var profile = seasonDir().resolve("driver").resolve(driver1.getId() + ".html");
        var doc = Jsoup.parse(Files.readString(profile));
        var heading = doc.select(".section-title").stream()
                .filter(h -> h.text().startsWith("Race History"))
                .findFirst().orElseThrow(() ->
                        new AssertionError("Race History heading not found on driver profile"));
        assertTrue(heading.text().contains(season.title()),
                "Race History heading should contain the season title but was: " + heading.text());
    }

    @Test
    void givenSeason_whenGenerate_thenDriverProfileTeamLineContainsSeasonTitle() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var profile = seasonDir().resolve("driver").resolve(driver1.getId() + ".html");
        var header = Jsoup.parse(Files.readString(profile)).selectFirst(".driver-header");
        assertNotNull(header, ".driver-header should exist");
        assertTrue(header.text().contains(season.title()),
                "driver-header should include the season title but was: " + header.text());
    }

    @Test
    void givenSeason_whenGenerate_thenStandingsHeadingContainsSeasonTitle() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(seasonDir().resolve("standings.html")));
        var heading = doc.selectFirst(".standings-heading");
        assertNotNull(heading, "Standings heading should exist");
        assertTrue(heading.text().contains(season.title()),
                "standings heading should contain the season title but was: " + heading.text());
    }

    @Test
    void givenSeason_whenGenerate_thenDriverRankingHeadingContainsSeasonTitle() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(seasonDir().resolve("driver-ranking.html")));
        var heading = doc.selectFirst(".standings-heading");
        assertNotNull(heading, ".standings-heading should exist on driver-ranking page");
        assertTrue(heading.text().contains(season.title()),
                "driver-ranking heading should contain the season title but was: " + heading.text());
    }

    @Test
    void givenSeason_whenGenerate_thenMatchdaysOverviewHeadingContainsSeasonTitle() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(seasonDir().resolve("matchdays.html")));
        var heading = doc.selectFirst(".standings-heading");
        assertNotNull(heading, ".standings-heading should exist on matchdays page");
        assertTrue(heading.text().contains(season.title()),
                "matchdays heading should contain the season title but was: " + heading.text());
    }

    @Test
    void givenSeason_whenGenerate_thenMatchdayHeadingContainsSeasonTitle() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(seasonDir().resolve(matchdayPage())));
        var heading = doc.selectFirst(".standings-heading");
        assertNotNull(heading, ".standings-heading should exist on matchday page");
        assertTrue(heading.text().contains(season.title()),
                "matchday heading should contain the season title but was: " + heading.text());
    }

    @Test
    void givenSeason_whenGenerate_thenTeamProfileHeaderContainsSeasonTitle() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var teamDir = seasonDir().resolve("team");
        try (var files = Files.list(teamDir)) {
            var firstProfile = files.filter(p -> p.toString().endsWith(".html")).findFirst().orElseThrow();
            var header = Jsoup.parse(Files.readString(firstProfile)).selectFirst(".team-header");
            assertNotNull(header, ".team-header should exist on team profile page");
            assertTrue(header.text().contains(season.title()),
                    "team-header should include the season title but was: " + header.text());
        }
    }


    @Test
    void givenTestSeason_whenGenerate_thenNoSeasonPagesCreated() {
        // given — create a second season whose name contains "Test"
        var testSeason = new Season("Test Throwaway " + uniqueSuffix, 2025, 99);
        ownSeason(testSeason);
        var testSeasonDir = tempDir.resolve("season").resolve(testSeason.getId().toString());

        // when
        siteGeneratorService.generate();

        // then
        assertFalse(Files.exists(testSeasonDir),
                "Test season should not generate any pages");
    }

    @Test
    void givenTestSeason_whenGenerate_thenNotInArchive() throws IOException {
        // given — create a second season whose name contains "Test"
        var testSeason = new Season("Test Throwaway " + uniqueSuffix, 2025, 99);
        ownSeason(testSeason);

        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(tempDir.resolve("archive.html"));
        var doc = Jsoup.parse(html);
        assertFalse(doc.select("tbody tr").stream()
                        .anyMatch(row -> row.text().contains("Test Throwaway")),
                "Test season should not appear in archive");
    }


    @Test
    void givenRaceWithNoTrackOrCar_whenGenerate_thenMatchMetaAbsent() throws IOException {
        // given — remove track and car from the existing race
        testRace.setTrack(null);
        testRace.setCar(null);
        raceRepository.save(testRace);

        // when
        siteGeneratorService.generate();

        // then — check matchday page
        var html = Files.readString(seasonDir().resolve(matchdayPage()));
        var doc = Jsoup.parse(html);
        assertTrue(doc.select(".match-meta").isEmpty(),
                "match-meta should not render when both track and car are null");
    }

    @Test
    void givenRaceWithOnlyTrack_whenGenerate_thenMatchMetaPresent() throws IOException {
        // given — remove car but keep track
        testRace.setCar(null);
        raceRepository.save(testRace);

        // when
        siteGeneratorService.generate();

        // then — match-meta should still render with just the track
        var html = Files.readString(seasonDir().resolve(matchdayPage()));
        var doc = Jsoup.parse(html);
        assertFalse(doc.select(".match-meta").isEmpty(),
                "match-meta should render when track is present (even if car is null)");
    }

    @Test
    void givenSeasonWithNoDates_whenGenerate_thenPeriodCellEmpty() throws IOException {
        // given — setUp() season has null startDate and endDate by default

        // when
        siteGeneratorService.generate();

        // then — archive period cell should be empty (no "null" text, no orphaned separator)
        var html = Files.readString(tempDir.resolve("archive.html"));
        var doc = Jsoup.parse(html);
        var rows = doc.select("tbody tr");
        assertFalse(rows.isEmpty(), "archive should have at least one season row");
        // Find the period cell for our season — check all tds for "null" text
        for (var row : rows) {
            var cells = row.select("td");
            for (var cell : cells) {
                assertFalse(cell.text().contains("null"),
                        "Period cell should not contain 'null' text; found: " + cell.text());
            }
        }
    }


    @Test
    void givenTeamInStandings_whenGenerate_thenTeamNameLinksToTeamProfile() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(seasonDir().resolve("standings.html"));
        var doc = Jsoup.parse(html);
        var teamLinks = doc.select("tbody td a.entity-link[href*='team/']");
        assertFalse(teamLinks.isEmpty(), "Standings should contain team profile links");
        assertTrue(teamLinks.stream().anyMatch(a -> a.attr("href").endsWith(".html")),
                "Team links should end with .html");
    }

    @Test
    void givenDriverInRanking_whenGenerate_thenDriverPsnIdLinksToDriverProfile() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(seasonDir().resolve("driver-ranking.html"));
        var doc = Jsoup.parse(html);
        var driverLinks = doc.select("tbody td a.entity-link[href*='driver/']");
        assertFalse(driverLinks.isEmpty(), "Driver ranking should contain driver profile links");
        assertTrue(driverLinks.stream().anyMatch(a -> a.attr("href").endsWith(".html")),
                "Driver links should end with .html");
    }

    @Test
    void givenRaceResults_whenGenerate_thenMatchdayDriverNamesLinkToDriverProfiles() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(seasonDir().resolve(matchdayPage()));
        var doc = Jsoup.parse(html);
        var driverLinks = doc.select("td a.entity-link[href*='driver/']");
        assertFalse(driverLinks.isEmpty(), "Matchday results should contain driver profile links");
    }

    @Test
    void givenTeamWithDrivers_whenGenerate_thenTeamProfileHasDriversSectionWithLinks() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var teamDir = seasonDir().resolve("team");
        try (var files = Files.list(teamDir)) {
            var firstProfile = files.filter(p -> p.toString().endsWith(".html")).findFirst().orElseThrow();
            var doc = Jsoup.parse(Files.readString(firstProfile));
            var driversHeading = doc.select("h2.section-title:contains(Drivers)");
            assertFalse(driversHeading.isEmpty(), "Team profile should have a 'Drivers' section heading");
            var driverLinks = doc.select("a.entity-link[href*='driver/']");
            assertFalse(driverLinks.isEmpty(), "Team profile should contain driver profile links");
        }
    }

    // Removed: givenActiveSeason_whenGenerate_thenIndexStandingsTeamNamesLinkToTeamProfiles (Phase 48: D-14 — standings table removed from index)
    // Removed: givenActiveSeason_whenGenerate_thenIndexDoesNotRenderMatchResults (Phase 48: D-15 — replaced by whenGenerate_thenIndexHasNoMatchGrid)


    @Test
    void givenSeason_whenGenerate_thenStandingsHasSubnav() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(seasonDir().resolve("standings.html"));
        var doc = Jsoup.parse(html);
        assertFalse(doc.select(".subnav").isEmpty(), "Season pages should have subnav");
        assertFalse(doc.select(".subnav-link").isEmpty(), "Season pages should have subnav links");
        assertEquals(1, doc.select(".subnav-link[href*='standings.html']").size(), "Subnav should contain Standings link");
        assertEquals(1, doc.select(".subnav-link[href*='matchdays.html']").size(), "Subnav should contain Matchdays link");
        assertEquals(1, doc.select(".subnav-link[href*='driver-ranking.html']").size(), "Subnav should contain Driver Ranking link");
    }

    @Test
    void givenSeason_whenGenerate_thenCreatesMatchdayIndexPage() {
        // when
        siteGeneratorService.generate();

        // then
        assertTrue(Files.exists(seasonDir().resolve("matchdays.html")),
                "matchdays.html should exist in season directory");
    }

    @Test
    void givenSeason_whenGenerate_thenSubnavMatchdaysLinkCorrect() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(seasonDir().resolve("standings.html"));
        var doc = Jsoup.parse(html);
        var matchdaysLinks = doc.select(".subnav-link[href*='matchdays.html']");
        assertFalse(matchdaysLinks.isEmpty(),
                "Subnav should contain a link to matchdays.html");
    }


    @Test
    void givenStandingsPage_whenGenerate_thenStandingsNavItemActive() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(seasonDir().resolve("standings.html"));
        var doc = Jsoup.parse(html);
        var activeLinks = doc.select(".subnav-link.active");
        assertEquals(1, activeLinks.size(), "Exactly one subnav item should be active");
        assertEquals("Standings", activeLinks.first().text());
    }


    @Test
    void givenSeason_whenGenerate_thenStandingsHasBreadcrumb() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(seasonDir().resolve("standings.html"));
        var doc = Jsoup.parse(html);
        assertFalse(doc.select(".breadcrumb").isEmpty(), "Season pages should have breadcrumb");
        assertFalse(doc.select(".breadcrumb-current").isEmpty(),
                "Breadcrumb should have a current-page item");
    }

    @Test
    void givenSeason_whenGenerate_thenBreadcrumbCurrentNotLink() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(seasonDir().resolve("standings.html"));
        var doc = Jsoup.parse(html);
        var current = doc.select(".breadcrumb-current");
        assertFalse(current.isEmpty(), "Breadcrumb current item should exist");
        assertTrue(current.select("a").isEmpty(),
                "Breadcrumb current item should NOT be a link");
        assertTrue(current.text().contains("Standings"),
                "Breadcrumb current should say 'Standings'");
    }

    @Test
    void givenArchivePage_whenGenerate_thenNoBreadcrumb() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(tempDir.resolve("archive.html"));
        var doc = Jsoup.parse(html);
        assertTrue(doc.select(".breadcrumb").isEmpty(),
                "Archive page should have no breadcrumb");
    }


    @Test
    void givenLayout_whenGenerate_thenSkipLinkIsFirstBodyChild() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(tempDir.resolve("index.html"));
        var doc = Jsoup.parse(html);
        var firstBodyChild = doc.body().children().first();
        assertNotNull(firstBodyChild, "Body should have children");
        assertEquals("a", firstBodyChild.tagName(), "First body child should be <a> skip-link");
        assertEquals("#main-content", firstBodyChild.attr("href"), "Skip-link should target #main-content");
        assertTrue(firstBodyChild.hasClass("skip-link"), "Skip-link should have class 'skip-link'");
    }


    @Test
    void givenRaceWithResults_whenGenerate_thenMatchdayShowsWinnerHighlight() throws IOException {
        // when
        siteGeneratorService.generate();

        // then — find the matchday HTML file in the season directory
        var seasonDir = seasonDir();
        var matchdayDir = seasonDir.resolve("matchday");
        List<Path> matchdayFiles;
        try (var stream = Files.list(matchdayDir)) {
            matchdayFiles = stream
                    .filter(p -> p.toString().endsWith(".html"))
                    .toList();
        }
        assertFalse(matchdayFiles.isEmpty(), "Should have at least one matchday HTML file");

        var html = Files.readString(matchdayFiles.getFirst());
        var doc = Jsoup.parse(html);
        var winners = doc.select(".match-team-winner");
        assertFalse(winners.isEmpty(), "Matchday should show at least one winner highlight when race has results");
    }


    @Test
    void givenActiveSeason_whenGenerate_thenFooterContainsUsefulLinks() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(tempDir.resolve("index.html"));
        var doc = Jsoup.parse(html);
        var footerLinks = doc.select(".footer .footer-link");
        assertFalse(footerLinks.isEmpty(), "Footer should contain .footer-link elements");
        assertTrue(footerLinks.stream().anyMatch(a -> "#".equals(a.attr("href"))),
                "Footer should have a 'Top' link with href='#'");
        assertTrue(footerLinks.stream().anyMatch(a -> a.attr("href").contains("archive.html")),
                "Footer should have an Archive link");
    }


    @Test
    void givenLayout_whenGenerate_thenFooterContainsYouTubeLink() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(tempDir.resolve("index.html"));
        var doc = Jsoup.parse(html);
        var youtubeLink = doc.selectFirst(".footer .footer-link[href='https://www.youtube.com/@CommunityTeamCup']");
        assertNotNull(youtubeLink, "Footer should contain YouTube link");
        assertEquals("_blank", youtubeLink.attr("target"), "YouTube link must open in new tab");
        assertEquals("noopener", youtubeLink.attr("rel"), "YouTube link must have rel=noopener");
        assertEquals("YouTube", youtubeLink.text(), "YouTube link text must be 'YouTube'");
    }

    @Test
    void givenSeasonPage_whenGenerate_thenFooterContainsYouTubeLink() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(seasonDir().resolve("standings.html"));
        var doc = Jsoup.parse(html);
        var youtubeLink = doc.selectFirst(".footer .footer-link[href='https://www.youtube.com/@CommunityTeamCup']");
        assertNotNull(youtubeLink, "Season subpage footer should contain YouTube link");
        assertEquals("_blank", youtubeLink.attr("target"), "YouTube link must open in new tab");
        assertEquals("noopener", youtubeLink.attr("rel"), "YouTube link must have rel=noopener");
        assertEquals("YouTube", youtubeLink.text(), "YouTube link text must be 'YouTube'");
    }


    @Test
    void givenLayout_whenGenerate_thenNativeMenuHasAccessibleName() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(tempDir.resolve("index.html"));
        var doc = Jsoup.parse(html);
        var summary = doc.selectFirst("details.site-menu > summary");
        assertNotNull(summary, "Native navigation disclosure should exist");
        assertEquals("Main menu", summary.attr("aria-label"));
        assertNotNull(summary.parent().selectFirst(".nav-links a[href]"));
        assertEquals("Home", doc.selectFirst(".nav-links a[aria-current='page']").text());
        assertEquals("-1", doc.selectFirst("#main-content").attr("tabindex"));
        assertNotNull(doc.selectFirst("script[src^='assets/js/navigation.js?v='][defer]"));
        assertTrue(Files.exists(tempDir.resolve("assets/js/navigation.js")));
    }


    // UX-02: Top-nav active state for index and archive pages

    // Removed: givenIndexPage_whenGenerate_thenStandingsTopNavActive (Phase 48: D-19 — currentPage changed to "home", index no longer highlights any nav item)

    @Test
    void givenArchivePage_whenGenerate_thenArchiveTopNavActive() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(tempDir.resolve("archive.html"));
        var doc = Jsoup.parse(html);
        var activeTopNavLinks = doc.select(".nav-links .nav-link-active");
        assertFalse(activeTopNavLinks.isEmpty(),
                "Archive page should have an active top-nav item");
        assertEquals("Archive", activeTopNavLinks.first().text(),
                "Archive page should highlight Archive in top-nav");
    }

    // CONT-05: Playoff subnav link guard

    @Test
    void givenSeasonWithoutPlayoff_whenGenerate_thenSubnavHasNoPlayoffLink() throws IOException {
        // given — default test season has no playoff record

        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(seasonDir().resolve("standings.html"));
        var doc = Jsoup.parse(html);
        var playoffLinks = doc.select(".subnav-link[href*='playoff.html']");
        assertTrue(playoffLinks.isEmpty(),
                "Season without playoff should NOT show Playoff link in subnav");
    }

    @Test
    void givenSeasonWithPlayoff_whenGenerate_thenSubnavHasPlayoffLink() throws IOException {
        // given
        // Playoff is bound to a SeasonPhase. Need a persisted PLAYOFF phase.
        var playoffPhase = new org.ctc.domain.model.SeasonPhase(season,
                org.ctc.domain.model.PhaseType.PLAYOFF,
                org.ctc.domain.model.PhaseLayout.BRACKET, 10);
        playoffPhase.setRaceScoring(raceScoring);
        playoffPhase.setMatchScoring(matchScoring);
        playoffPhase.setFormat(org.ctc.domain.model.SeasonFormat.LEAGUE);
        seasonPhaseRepository.save(playoffPhase);
        var playoff = new Playoff(playoffPhase, "Playoff " + uniqueSuffix);
        playoffRepository.save(playoff);

        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(seasonDir().resolve("standings.html"));
        var doc = Jsoup.parse(html);
        var playoffLinks = doc.select(".subnav-link[href*='playoff.html']");
        assertEquals(1, playoffLinks.size(),
                "Season with playoff should show Playoff link in subnav");
    }

    @Test
    void givenPlayoffAndPlacementBracket_whenGenerate_thenOnePageShowsBothAndNoPlacementTableExists() throws IOException {
        // given
        playoffService.createPlayoff(season.getId(), "Final Four " + uniqueSuffix, 4, org.ctc.domain.model.PlacementMatches.ALL,
                null, null, null, false);
        playoffService.createBracket(season.getId(), new org.ctc.domain.service.PlayoffService.BracketSetup(
                org.ctc.domain.model.PhaseType.PLACEMENT, "Placement Round " + uniqueSuffix, 4, 5,
                org.ctc.domain.model.PlacementMatches.ALL, 1, raceScoring, matchScoring, null, null, null, null, false));

        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(seasonDir().resolve("playoff.html")));
        assertEquals(java.util.List.of("Semifinal", "Final", "3rd Place Match", "Places 5-8", "5th Place Match", "7th Place Match"),
                doc.select(".playoff-round .bracket-round-label").eachText());
        assertEquals(java.util.List.of("Places 3-4", "Places 7-8"), doc.select(".playoff-section-title").eachText());
        var ids = doc.select(".playoff-round").eachAttr("id");
        assertEquals(ids.size(), java.util.Set.copyOf(ids).size(), "round anchors are unique");
        assertFalse(Files.exists(seasonDir().resolve("standings-placement.html")));
        assertFalse(Files.exists(seasonDir().resolve("matchdays-placement.html")));
        var tabs = Jsoup.parse(Files.readString(seasonDir().resolve("matchdays.html"))).select("a[href$=playoff.html]").eachText();
        assertTrue(tabs.contains("Placement Round " + uniqueSuffix), "the placement tab leads to the bracket page: " + tabs);
    }

    @Test
    void givenDecidedFinalWithoutPlacementMatchesAndAPlacementBracket_whenGenerate_thenTheTableStartsWithTheChampion() throws IOException {
        // given
        var home = season.getTeams().get(0);
        var away = season.getTeams().get(1);
        var playoff = playoffService.createPlayoff(season.getId(), "Final " + uniqueSuffix, 2);
        var placement = playoffService.createBracket(season.getId(), new org.ctc.domain.service.PlayoffService.BracketSetup(
                org.ctc.domain.model.PhaseType.PLACEMENT, "Placement " + uniqueSuffix, 2, 3,
                org.ctc.domain.model.PlacementMatches.ALL, 1, raceScoring, matchScoring, null, null, null, null, false));
        for (var bracket : java.util.List.of(playoff, placement)) {
            var matchup = bracket.getRounds().getFirst().getMatchups().getFirst();
            matchup.setTeam1(home);
            matchup.setTeam2(away);
            playoffMatchupRepository.saveAndFlush(matchup);
            playoffService.setWinnerManually(matchup.getId(), home.getId(), "League record");
        }

        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(seasonDir().resolve("playoff.html")));
        assertEquals(java.util.List.of("1", "2", "3", "4"), doc.select(".playoff-places tbody td:first-child").eachText());
    }

    @Test
    void givenPlacementMatchThatWasNotPlayed_whenGenerate_thenBothTeamsShareThePlaceWithoutAScore() throws IOException {
        // given
        var placement = playoffService.createBracket(season.getId(), new org.ctc.domain.service.PlayoffService.BracketSetup(
                org.ctc.domain.model.PhaseType.PLACEMENT, "Placement " + uniqueSuffix, 2, 7,
                org.ctc.domain.model.PlacementMatches.ALL, 1, raceScoring, matchScoring, null, null, null, null, false));
        var matchup = placement.getRounds().getFirst().getMatchups().getFirst();
        matchup.setTeam1(season.getTeams().get(0));
        matchup.setTeam2(season.getTeams().get(1));
        playoffMatchupRepository.saveAndFlush(matchup);
        playoffService.declareNotPlayed(matchup.getId(), null);

        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(seasonDir().resolve("playoff.html")));
        assertEquals(java.util.List.of("7", "7"), doc.select(".playoff-places tbody td:first-child").eachText());
        assertEquals("Not played", doc.select(".matchup-status").text());
        assertEquals(java.util.List.of("-", "-"), doc.select(".bracket-team-score").eachText());
        assertFalse(doc.select(".playoff-bracket").text().contains("w/o"));
    }

    @Test
    void givenThreeTeamsInAPlacementBracketOfFour_whenGenerate_thenTheMatchNobodyReachesIsHiddenAndItsPlaceShown() throws IOException {
        // given
        var placement = playoffService.createBracket(season.getId(), new org.ctc.domain.service.PlayoffService.BracketSetup(
                org.ctc.domain.model.PhaseType.PLACEMENT, "Placement " + uniqueSuffix, 4, 9,
                org.ctc.domain.model.PlacementMatches.ALL, 1, raceScoring, matchScoring, null, null, null, null, false));
        var third = ownTeam(new Team("Test Third " + uniqueSuffix, "T3_" + uniqueSuffix));
        var opening = placement.getRounds().getFirst().getMatchups();
        opening.getFirst().setTeam1(season.getTeams().get(0));
        opening.getLast().setTeam1(season.getTeams().get(1));
        opening.getLast().setTeam2(third);
        playoffMatchupRepository.saveAllAndFlush(opening);
        playoffService.declareBye(opening.getFirst().getId());
        playoffService.setWinnerManually(opening.getLast().getId(), season.getTeams().get(1).getId(), "League record");

        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(seasonDir().resolve("playoff.html")));
        assertEquals(java.util.List.of("Places 9-11", "9th Place Match"), doc.select(".playoff-round .bracket-round-label").eachText());
        assertEquals(java.util.List.of("Places 9-11", "9th Place Match"), doc.select(".playoff-round-nav a").eachText());
        assertTrue(doc.select(".playoff-section-title").isEmpty());
        assertEquals("11 " + third.getShortName(), doc.select(".playoff-places tbody tr").text());
    }

    // CLEAN-01: Stale file removal

    @Test
    void givenStaleFile_whenGenerate_thenStaleFileIsRemoved() throws IOException {
        // given
        var staleFile = tempDir.resolve("stale-page.html");
        Files.writeString(staleFile, "<html>stale</html>");

        // when
        var result = siteGeneratorService.generate();

        // then
        assertFalse(result.hasErrors(), "Errors: " + result.getErrors());
        assertFalse(Files.exists(staleFile), "Stale file should be removed before generation");
    }

    @Test
    void givenStaleNestedDirectory_whenGenerate_thenNestedDirectoryIsRemoved() throws IOException {
        // given
        var staleDir = tempDir.resolve("old-season").resolve("old-subdir");
        Files.createDirectories(staleDir);
        Files.writeString(staleDir.resolve("old-page.html"), "<html>old</html>");

        // when
        siteGeneratorService.generate();

        // then
        assertFalse(Files.exists(staleDir), "Stale nested directory should be removed");
        assertFalse(Files.exists(staleDir.getParent()), "Stale parent directory should be removed");
    }

    // CLEAN-02: Non-existent output directory

    @Test
    void givenNonExistentOutputDir_whenGenerate_thenCreatesAndGeneratesPages() throws IOException {
        // given
        var freshDir = tempDir.resolve("fresh-output");
        siteGeneratorService.setOutputDir(freshDir.toString());

        // when
        var result = siteGeneratorService.generate();

        // then
        assertFalse(result.hasErrors(), "Errors: " + result.getErrors());
        assertTrue(result.getPagesGenerated() > 0);
        assertTrue(Files.exists(freshDir.resolve("index.html")));
    }


    // LINK-07: links.html page exists

    @Test
    void whenGenerate_thenCreatesLinksPage() {
        // when
        var result = siteGeneratorService.generate();

        // then
        assertFalse(result.hasErrors(), "Errors: " + result.getErrors());
        assertTrue(Files.exists(tempDir.resolve("links.html")),
                "links.html should exist in output root");
    }

    // LINK-08, LINK-09: Configured links render as clickable elements

    @Test
    void whenGenerate_thenLinksPageContainsConfiguredLinks() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var linksFile = tempDir.resolve("links.html");
        assertTrue(Files.exists(linksFile), "links.html must exist");
        var doc = Jsoup.parse(Files.readString(linksFile));
        var linkCards = doc.select(".link-card");
        assertEquals(initialState.links().stream().map(LinkState::name).toList(), linkCards.select(".link-card-name").eachText(), "stored names in display order");
        assertEquals(initialState.links().stream().map(LinkState::url).toList(), linkCards.select("a").eachAttr("href"), "stored addresses in display order");
        var firstLink = linkCards.first().selectFirst("a");
        assertNotNull(firstLink, "Link card should contain an <a> element");
        assertEquals("_blank", firstLink.attr("target"), "External link must open in new tab");
        assertEquals("noopener", firstLink.attr("rel"), "External link must have rel=noopener");
        assertNotNull(doc.selectFirst(".brand-stage h1"));
        assertTrue(firstLink.hasClass("link-card-target"));
        assertTrue(firstLink.text().contains("new tab"));
    }

    // LINK-09: Empty state shows message

    @Test
    void givenNoLinksConfigured_whenGenerate_thenLinksPageShowsEmptyState() throws IOException {
        // given
        jdbc.update("delete from community_links");

        // when
        siteGeneratorService.generate();

        // then
        var linksFile = tempDir.resolve("links.html");
        assertTrue(Files.exists(linksFile), "links.html must exist even with no configured links");
        var html = Files.readString(linksFile);
        assertTrue(html.contains("There are no community links yet."), "Empty state message should appear");
        var doc = Jsoup.parse(html);
        assertTrue(doc.select(".link-card").isEmpty(), "No link cards should render when links list is empty");
        assertEquals("Links", doc.select(".nav-links a[aria-current=page]").text(), "the menu entry leads to this page");
    }

    // LINK-10: Shared layout (nav, footer) on links page

    @Test
    void whenGenerate_thenLinksPageHasSharedLayout() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var linksFile = tempDir.resolve("links.html");
        assertTrue(Files.exists(linksFile), "links.html must exist");
        var doc = Jsoup.parse(Files.readString(linksFile));
        assertNotNull(doc.selectFirst("nav.nav"), "Links page must have top navigation");
        assertNotNull(doc.selectFirst("footer.footer"), "Links page must have footer");
        assertNotNull(doc.selectFirst(".breadcrumb"), "Links page must have breadcrumbs");
    }


    @Test
    void whenGenerate_thenDirectoriesHaveLabeledFiltersAndValidProfileLinks() throws IOException {
        siteGeneratorService.generate();

        for (var page : List.of("teams", "drivers")) {
            var doc = Jsoup.parse(Files.readString(tempDir.resolve(page + ".html")));
            assertNotNull(doc.selectFirst(".brand-stage h1"));
            assertNotNull(doc.selectFirst("label[for=search-input]"));
            assertNotNull(doc.selectFirst("label[for=season-filter]"));
            assertEquals("search", doc.selectFirst("#search-input").attr("type"));
            assertNotNull(doc.selectFirst("button#directory-reset[type=button]"));
            assertNotNull(doc.selectFirst("#directory-count[role=status]"));
            assertNotNull(doc.selectFirst("#directory-empty[hidden]"));
            assertNotNull(doc.selectFirst(".directory-tools[hidden]"));
            assertNotNull(doc.selectFirst(".overview-table[aria-label][role=table]"));
            assertTrue(doc.select(".overview-row[role=row]").size() > 0);
            assertTrue(doc.select("thead th[scope=col][role=columnheader]").size() >= 2);
            assertNotNull(doc.selectFirst("script[src*=/js/directory.js?v=]"));
            for (var link : doc.select(".overview-row-name[href]")) {
                assertTrue(Files.exists(tempDir.resolve(link.attr("href"))), link.attr("href"));
            }
        }
    }

    // OVER-01: teams.html exists

    @Test
    void whenGenerate_thenCreatesTeamsOverviewPage() {
        // when
        siteGeneratorService.generate();

        // then
        assertTrue(Files.exists(tempDir.resolve("teams.html")),
                "teams.html must exist in output root");
    }

    // OVER-02: drivers.html exists

    @Test
    void whenGenerate_thenCreatesDriversOverviewPage() {
        // when
        siteGeneratorService.generate();

        // then
        assertTrue(Files.exists(tempDir.resolve("drivers.html")),
                "drivers.html must exist in output root");
    }

    // OVER-03: season filter on teams page

    @Test
    void givenMultipleSeasons_whenGenerate_thenTeamsPageHasSeasonFilter() throws IOException {
        // given — create a second production season with a team
        var season2 = new Season("Second Season " + uniqueSuffix, 2025, 1);
        ownSeason(season2);
        var extraTeam = ownTeam(new Team("Filter Team " + uniqueSuffix, "FLT" + uniqueSuffix));
        season2.addTeam(extraTeam);
        ownSeason(season2);
        setupRegularPhase(season2); // production seasons need a REGULAR phase

        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(tempDir.resolve("teams.html")));
        assertNotNull(doc.selectFirst("select#season-filter"), "Season filter dropdown must exist");
        assertFalse(doc.select("select#season-filter option").isEmpty(), "Filter must have option elements");
        assertFalse(doc.select(".overview-row[data-seasons]").isEmpty(), "Rows must have data-seasons attribute");
    }

    @Test
    void givenTeams_whenGenerate_thenTeamsOverviewShowsNamesWithoutSeasonLinks() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(tempDir.resolve("teams.html")));
        var rows = doc.select(".overview-row");
        assertFalse(rows.isEmpty(), "Teams overview must contain overview rows");
        var html = doc.html();
        assertTrue(html.contains("GTNR" + uniqueSuffix) || html.contains("GP1R" + uniqueSuffix),
                "Teams overview must show team short names");
        assertTrue(doc.select("main a[href$=standings.html]").isEmpty(), "Season links belong to the detail pages");
    }

    // OVER-05: driver PSN IDs and team names

    @Test
    void givenDrivers_whenGenerate_thenDriversOverviewShowsPsnIdAndTeams() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(tempDir.resolve("drivers.html")));
        var rows = doc.select(".overview-row");
        assertFalse(rows.isEmpty(), "Drivers overview must contain overview rows");
        var html = doc.html();
        assertTrue(html.contains("gen_panic_" + uniqueSuffix),
                "Drivers overview must show driver PSN ID");
        assertTrue(html.contains("GTNR" + uniqueSuffix) || html.contains("GP1R" + uniqueSuffix),
                "Drivers overview must show team name(s)");
    }

    @Test
    void givenTeamsAndDrivers_whenGenerate_thenOverviewLinksResolveToCareerOrSeasonProfiles() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var teamsDoc = Jsoup.parse(Files.readString(tempDir.resolve("teams.html")));
        var teamLinks = teamsDoc.select(".overview-row-name[href]");
        assertFalse(teamLinks.isEmpty(), "Team rows must have profile links");
        for (var link : teamLinks) {
            assertTrue(link.attr("href").matches("(season/[^/]+/)?team/[^/]+\\.html"),
                    "Team link must open a career or season profile: " + link.attr("href"));
            assertTrue(Files.exists(tempDir.resolve(link.attr("href"))), "Team link target must exist: " + link.attr("href"));
        }

        var driversDoc = Jsoup.parse(Files.readString(tempDir.resolve("drivers.html")));
        var driverLinks = driversDoc.select(".overview-row-name[href]");
        assertFalse(driverLinks.isEmpty(), "Driver rows must have profile links");
        for (var link : driverLinks) {
            assertTrue(link.attr("href").matches("(season/[^/]+/)?driver/[^/]+\\.html"),
                    "Driver link must open a career or season profile: " + link.attr("href"));
            assertTrue(Files.exists(tempDir.resolve(link.attr("href"))), "Driver link target must exist: " + link.attr("href"));
        }
    }

    // Guard: sub-teams are excluded from the teams overview.

    @Test
    void givenSubTeam_whenGenerate_thenSubTeamExcludedFromTeamsOverview() throws IOException {
        // given — create a sub-team of an existing team and add it to the season
        var parentTeam = teamRepository.findAll().stream()
                .filter(t -> t.getShortName().startsWith("GTNR" + uniqueSuffix))
                .findFirst().orElseThrow();
        var subTeam = ownTeam(new Team("Sub Alpha " + uniqueSuffix, "SUBA" + uniqueSuffix, parentTeam));
        seasonTeamRepository.save(new SeasonTeam(season, subTeam));

        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(tempDir.resolve("teams.html")));
        var html = doc.html();
        assertFalse(html.contains("SUBA" + uniqueSuffix),
                "Sub-team must NOT appear in teams overview");
    }

    // Guard: a season with "Test" in its name does not appear in the overview filter.

    @Test
    void givenTestSeason_whenGenerate_thenTestSeasonNotInOverviewFilter() throws IOException {
        // given — create a season with "Test" in name
        var testSeason = new Season("Test League " + uniqueSuffix, 2024, 1);
        ownSeason(testSeason);
        var extraTeam = ownTeam(new Team("Test Only Team " + uniqueSuffix, "TOT" + uniqueSuffix));
        testSeason.addTeam(extraTeam);
        ownSeason(testSeason);

        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(tempDir.resolve("teams.html")));
        var options = doc.select("select#season-filter option");
        for (var option : options) {
            assertFalse(option.text().contains("Test League"),
                    "Test season must NOT appear in season filter");
        }
    }


    // LAND-01/YT-01: Index page has YouTube iFrame Player API setup
    @Test
    void givenActiveSeason_whenGenerate_thenIndexHasYouTubePlayerApi() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(tempDir.resolve("index.html")));
        var playerDiv = doc.select("#yt-hero-player");
        assertFalse(playerDiv.isEmpty(), "Index page must have yt-hero-player div for iFrame Player API");
        var overlay = doc.select(".hero-video-overlay");
        assertFalse(overlay.isEmpty(), "Index page must have hero-video-overlay div");
        var scripts = doc.select("script");
        var hasApiScript = scripts.stream()
                .anyMatch(s -> s.data().contains("onYouTubeIframeAPIReady"));
        assertTrue(hasApiScript, "Index page must have onYouTubeIframeAPIReady script");
    }

    @Test
    void givenActiveSeason_whenGenerate_thenTilesLeadToEveryArea() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(tempDir.resolve("index.html")));
        assertEquals(java.util.List.of("Current season", "Teams", "Drivers", "Standings", "Driver Ranking", "Statistics", "Seasons", "Links"),
                doc.select(".tile-card .tile-card-label").eachText());
    }

    // LAND-03a: Index page has no standings table
    @Test
    void whenGenerate_thenIndexHasNoStandingsTable() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(tempDir.resolve("index.html")));
        assertTrue(doc.select("table").isEmpty(), "Index page must not contain a standings table");
    }

    @Test
    void whenGenerate_thenLandingIntroducesCupBeforeSeasonNavigation() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(tempDir.resolve("index.html")));
        assertEquals("#about-cup", doc.selectFirst(".hero .landing-primary").attr("href"));
        assertNotNull(doc.selectFirst("#about-cup"));
        assertTrue(doc.selectFirst("#about-cup").text().contains("head-to-head"));
        assertNull(doc.selectFirst("meta[http-equiv=refresh]"));
    }

    @Test
    void givenActiveSeason_whenGenerate_thenSecondHeroActionOpensItsStandings() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var link = Jsoup.parse(Files.readString(tempDir.resolve("index.html"))).selectFirst(".hero .landing-season-link");
        assertEquals("Current season →", link.text());
        assertEquals("./season/" + season.getId() + "/standings.html", link.attr("href"));
        assertTrue(Files.exists(tempDir.resolve(link.attr("href"))), "The current season link must open an existing page");
    }

    @Test
    void givenNoActiveSeason_whenGenerate_thenSecondHeroActionOpensTheArchive() throws IOException {
        // given
        assertEquals(1, jdbc.update("update seasons set active = false where id = ?", season.getId()));

        // when
        siteGeneratorService.generate();

        // then
        var link = Jsoup.parse(Files.readString(tempDir.resolve("index.html"))).selectFirst(".hero .landing-season-link");
        assertEquals("All seasons →", link.text());
        assertEquals("./archive.html", link.attr("href"));
    }

    // LAND-03b: Index page has no match-grid
    @Test
    void whenGenerate_thenIndexHasNoMatchGrid() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(tempDir.resolve("index.html")));
        assertTrue(doc.select(".match-grid").isEmpty(), "Index page must not contain a match grid");
    }

    // LAND-04: Standings tile links to active season standings page
    @Test
    void givenActiveSeason_whenGenerate_thenStandingsTileLinkCorrect() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(tempDir.resolve("index.html")));
        var seasonId = season.getId();
        var link = doc.selectFirst(".tile-card[href*='season/" + seasonId + "/standings.html']");
        assertNotNull(link, "Standings tile must link to active season standings page");
    }

    @Test
    void givenIndexPage_whenGenerate_thenHomeTopNavItemActive() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var doc = Jsoup.parse(Files.readString(tempDir.resolve("index.html")));
        var activeTopNavLinks = doc.select(".nav-links .nav-link-active");
        assertEquals(1, activeTopNavLinks.size());
        assertEquals("Home", activeTopNavLinks.first().text());
        assertEquals("page", activeTopNavLinks.first().attr("aria-current"));
    }


    @Test
    void givenTeamWithZeroGames_whenGenerate_thenTeamsOverviewDoesNotLinkToMissingProfile() throws IOException {
        // given — add a third team with no races/results (0 played games)
        var zeroGameTeam = ownTeam(new Team("Zero Games Team " + uniqueSuffix, "GZGT" + uniqueSuffix));
        // Use repository directly to avoid duplicate SeasonTeam inserts via cascade
        seasonTeamRepository.save(new SeasonTeam(season, zeroGameTeam));

        // when
        siteGeneratorService.generate();

        // then — team should appear in teams.html text but NOT as a clickable profile link
        var doc = Jsoup.parse(Files.readString(tempDir.resolve("teams.html")));
        var html = doc.html();
        assertTrue(html.contains("GZGT" + uniqueSuffix),
                "0-game team should still appear in teams overview");

        // The team profile page should NOT exist (generateTeamProfiles skips 0-played teams)
        var profilePath = seasonDir().resolve("team/" + zeroGameTeam.getId() + ".html");
        assertFalse(Files.exists(profilePath),
                "0-game team should NOT have a generated profile page");

        // The teams.html must NOT contain a link to a non-existent profile for this team
        var brokenLinks = doc.select("a[href*='" + zeroGameTeam.getId() + "']");
        assertTrue(brokenLinks.isEmpty(),
                "teams.html must NOT link to non-existent profile for 0-game team, but found: "
                + brokenLinks.stream().map(e -> e.attr("href")).toList());
    }


    @Test
    void whenGenerate_thenAlltimeStandingsPageExists() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        assertTrue(Files.exists(tempDir.resolve("alltime-standings.html")),
                "alltime-standings.html should exist in output root");
        var html = Files.readString(tempDir.resolve("alltime-standings.html"));
        var doc = Jsoup.parse(html);
        assertFalse(doc.select("thead th").isEmpty(), "Alltime standings page should have table headers");
        assertFalse(doc.select("tbody tr").isEmpty(), "Alltime standings table should have rows");
        assertTrue(doc.select("table").text().contains("GTNR" + uniqueSuffix)
                || doc.select("table").text().contains("GP1R" + uniqueSuffix),
                "Alltime standings should contain team names from test data");
        assertNotNull(doc.selectFirst(".brand-stage h1"));
        assertNotNull(doc.selectFirst("#full-standings > summary"));
        assertNotNull(doc.selectFirst("#full-standings .table-wrap[tabindex=0]"));
        var cards = doc.select(".mobile-standings .standing");
        var rows = doc.select("#full-standings tbody tr");
        assertEquals(rows.size(), cards.size());
        assertFalse(cards.isEmpty());
        for (int index = 0; index < rows.size(); index++) {
            var cells = rows.get(index).select("td");
            var card = cards.get(index);
            assertEquals(cells.get(0).text(), card.selectFirst(".standing-rank").text());
            assertEquals(cells.get(1).selectFirst("a").text(), card.selectFirst(".standing-team-name").text());
            assertEquals(cells.get(8).text(), card.selectFirst(".standing-points > span").text());
            var values = card.select("dl dd");
            assertEquals(6, values.size());
            for (int field = 0; field < values.size(); field++) {
                assertEquals(cells.get(field + 2).text(), values.get(field).text());
            }
            var profile = card.selectFirst(".standing-details a");
            assertEquals(cells.get(1).selectFirst("a").attr("href"), profile.attr("href"));
            assertTrue(Files.exists(tempDir.resolve(profile.attr("href"))));
        }
    }


    @Test
    void whenGenerate_thenAlltimeDriverRankingPageExists() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        assertTrue(Files.exists(tempDir.resolve("alltime-driver-ranking.html")),
                "alltime-driver-ranking.html should exist in output root");
        var html = Files.readString(tempDir.resolve("alltime-driver-ranking.html"));
        var doc = Jsoup.parse(html);
        assertFalse(doc.select("tbody tr").isEmpty(), "Alltime driver ranking table should have rows");
        assertTrue(doc.select("table").text().contains("gen_panic_" + uniqueSuffix),
                "Alltime driver ranking should contain driver PSN IDs from test data");
    }

    @Test
    void givenTestSeason_whenGenerate_thenNotInAlltimePages() throws IOException {
        // given — create a Test season with its own team, drivers, and race results
        var testTeam = ownTeam(new Team("Test Phantom Racing " + uniqueSuffix, "TPHR" + uniqueSuffix));
        var testDriver = ownDriver(new Driver("test_phantom_" + uniqueSuffix, "PhantomRacer"));

        var testSeason = new Season("Test Throwaway Alltime " + uniqueSuffix, 2025, 99);
        testSeason.addTeam(testTeam);
        ownSeason(testSeason);

        seasonDriverRepository.save(new SeasonDriver(testSeason, testDriver, testTeam));

        // persist a REGULAR phase carrying scoring before binding the matchday.
        var testRegularPhase = new SeasonPhase(testSeason, PhaseType.REGULAR, PhaseLayout.LEAGUE, 1);
        testRegularPhase.setRaceScoring(raceScoring);
        testRegularPhase.setMatchScoring(matchScoring);
        testRegularPhase = seasonPhaseRepository.save(testRegularPhase);

        var testMatchday = matchdayRepository.save(new Matchday(testRegularPhase, "Test MD 1", 1));
        var testMatch = matchRepository.save(new Match(testMatchday, testTeam, testTeam));
        var testRaceEntity = new Race();
        testRaceEntity.setMatchday(testMatchday);
        testRaceEntity.setMatch(testMatch);
        var tr1 = new RaceResult(testRaceEntity, testDriver, 1, 1, false);
        // scoring lives on the SeasonPhase; pull from the matchday's phase.
        scoringService.calculatePoints(tr1, testMatchday.getPhase().getRaceScoring());
        testRaceEntity.getResults().add(tr1);
        raceRepository.save(testRaceEntity);
        testMatch.setHomeScore(tr1.getPointsTotal());
        testMatch.setAwayScore(0);
        matchRepository.save(testMatch);

        // when
        siteGeneratorService.generate();

        // then — alltime standings should not contain test team
        var standingsHtml = Files.readString(tempDir.resolve("alltime-standings.html"));
        var standingsDoc = Jsoup.parse(standingsHtml);
        assertFalse(standingsDoc.select("table").text().contains("TPHR" + uniqueSuffix),
                "Alltime standings should not contain Test season team");

        // then — alltime driver ranking should not contain test driver
        var rankingHtml = Files.readString(tempDir.resolve("alltime-driver-ranking.html"));
        var rankingDoc = Jsoup.parse(rankingHtml);
        assertFalse(rankingDoc.select("table").text().contains("test_phantom_" + uniqueSuffix),
                "Alltime driver ranking should not contain Test season driver");
    }


    @Test
    void whenGenerate_thenAlltimeStandingsHasEntityLinks() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(tempDir.resolve("alltime-standings.html"));
        var doc = Jsoup.parse(html);
        var entityLinks = doc.select("a.entity-link");
        assertFalse(entityLinks.isEmpty(),
                "Alltime standings should have entity-link anchors on team names");
        var firstLink = entityLinks.first();
        assertTrue(firstLink.attr("href").matches("team/[^/]+\\.html"),
                "Alltime standings team link should open the team career page: " + firstLink.attr("href"));
        assertTrue(Files.exists(tempDir.resolve(firstLink.attr("href"))), "Career page must exist");
    }

    @Test
    void whenGenerate_thenAlltimeDriverRankingHasEntityLinks() throws IOException {
        // when
        siteGeneratorService.generate();

        // then
        var html = Files.readString(tempDir.resolve("alltime-driver-ranking.html"));
        var doc = Jsoup.parse(html);
        var entityLinks = doc.select("a.entity-link");
        assertFalse(entityLinks.isEmpty(),
                "Alltime driver ranking should have entity-link anchors on driver names");
        var firstLink = entityLinks.first();
        assertTrue(firstLink.attr("href").matches("driver/[^/]+\\.html"),
                "Alltime driver ranking link should open the driver career page: " + firstLink.attr("href"));
        assertTrue(Files.exists(tempDir.resolve(firstLink.attr("href"))), "Career page must exist");
    }

    @Test
    void givenDriverWithTeamChange_whenGenerate_thenAlltimeDriverRankingShowsAllTeams() throws IOException {
        // given — create a second season where driver1 switches from GTNR to GP1R
        var raceScoring2 = ownRaceScoring(
                new RaceScoring("Gen RS2 " + uniqueSuffix, "20,17,14,12,10,8,7,6,5,4,3,2", "3,2,1", 2));
        var matchScoring2 = ownMatchScoring(
                new MatchScoring("Gen MS2 " + uniqueSuffix, 3, 1, 0));

        var season2 = new Season("Gen Season2 " + uniqueSuffix, 2026, 2);
        ownSeason(season2);

        // Reuse existing teams from setUp
        var tnr = teamRepository.findAll().stream()
                .filter(t -> t.getShortName().equals("GTNR" + uniqueSuffix)).findFirst().orElseThrow();
        var p1r = teamRepository.findAll().stream()
                .filter(t -> t.getShortName().equals("GP1R" + uniqueSuffix)).findFirst().orElseThrow();

        season2.addTeam(tnr);
        season2.addTeam(p1r);
        ownSeason(season2);

        // driver1 now drives for P1R in season2 (was GTNR in season1)
        seasonDriverRepository.save(new SeasonDriver(season2, driver1, p1r));

        // persist a REGULAR phase for season2 so the matchday FK resolves.
        var regularPhase2 = new SeasonPhase(season2, PhaseType.REGULAR, PhaseLayout.LEAGUE, 1);
        regularPhase2.setRaceScoring(raceScoring2);
        regularPhase2.setMatchScoring(matchScoring2);
        regularPhase2 = seasonPhaseRepository.save(regularPhase2);
        season2.getPhases().add(regularPhase2);

        var md2 = matchdayRepository.save(new Matchday(regularPhase2, "Spieltag S2", 1));
        var match2 = matchRepository.save(new Match(md2, p1r, tnr));
        var race2 = new Race();
        race2.setMatchday(md2);
        race2.setMatch(match2);
        var rr = new RaceResult(race2, driver1, 1, 1, false);
        scoringService.calculatePoints(rr, raceScoring2);
        race2.getResults().add(rr);
        raceRepository.save(race2);
        match2.setHomeScore(rr.getPointsTotal());
        match2.setAwayScore(0);
        matchRepository.save(match2);

        // when
        siteGeneratorService.generate();

        // then — driver1's row should contain both team short names
        var html = Files.readString(tempDir.resolve("alltime-driver-ranking.html"));
        var doc = Jsoup.parse(html);
        var driverRow = doc.select("tbody tr").stream()
                .filter(row -> row.text().contains("gen_panic_" + uniqueSuffix))
                .findFirst().orElseThrow();
        var teamCell = driverRow.select("td").get(2).text();
        assertTrue(teamCell.contains("GTNR" + uniqueSuffix),
                "Alltime driver ranking should show first team GTNR, but was: " + teamCell);
        assertTrue(teamCell.contains("GP1R" + uniqueSuffix),
                "Alltime driver ranking should show second team GP1R, but was: " + teamCell);
    }
}
