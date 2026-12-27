package org.ctc.sitegen;

import org.ctc.sitegen.util.BaselineHtml;
import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.sql.DataSource;
import org.ctc.TestHelper;
import org.ctc.admin.TestDataService;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.SeasonPhaseService;
import org.ctc.domain.service.StandingsService;
import org.ctc.sitegen.model.GenerationContext;
import org.flywaydb.core.Flyway;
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
class TeamProfilePageGeneratorTest {

    static final Path tempDir = SitegenTestDir.create("team-profile");

    @DynamicPropertySource
    static void siteOutputDir(DynamicPropertyRegistry registry) {
        registry.add("ctc.site.output-dir", () -> tempDir.toString());
    }

    @Autowired private SiteGeneratorService siteGeneratorService;
    @Autowired private SeasonRepository seasonRepository;
    @Autowired private SeasonPhaseService seasonPhaseService;
    @Autowired private StandingsService standingsService;
    @Autowired private TestDataService testDataService;
    @Autowired private DataSource dataSource;
    @Autowired private TeamProfilePageGenerator teamProfilePageGenerator;
    @Autowired private SiteSlugger siteSlugger;
    @Autowired private SiteSlugService siteSlugService;
    @Autowired private TeamRepository teamRepository;
    @Autowired private RaceLineupRepository raceLineupRepository;
    @Autowired private RaceResultRepository raceResultRepository;
    @Autowired private EntityManager entityManager;
    @Autowired private DriverRepository driverRepository;
    @Autowired private TestHelper testHelper;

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
        try {
            siteGeneratorService.generate();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void givenLeagueOnlySeasonTeam_whenGenerate_thenNoPhaseBreakdownSection() throws IOException {
        Path teamProfile = tempDir.resolve("season").resolve("2026-4-regular-season")
                .resolve("team").resolve("adr.html");
        assertThat(teamProfile).exists();
        String html = Files.readString(teamProfile);
        assertThat(html).doesNotContain("Phase Breakdown");
    }

    @Test
    void givenLeagueOnlySeasonTeam_whenGenerate_thenLegacyByteIdentical() throws IOException {
        Path baseline = Path.of("src/test/resources/sitegen/baseline/single-league-team-profile.html");
        Path generated = tempDir.resolve("season").resolve("2026-4-regular-season")
                .resolve("team").resolve("adr.html");
        assertThat(generated).exists();
        assertThat(canonicalize(BaselineHtml.unversioned(generated)))
                .isEqualTo(canonicalize(Files.readString(baseline)));
    }

    private static String canonicalize(String html) {
        return collapseWhitespace(normalizeOptionalLogo(normalizeUuids(html)));
    }

    private static String normalizeUuids(String html) {
        return html.replaceAll(
                "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}",
                "00000000-0000-0000-0000-000000000000");
    }

    private static String normalizeOptionalLogo(String html) {
        return html.replaceAll(
                "<img src=\"[^\"]*\\.png\" class=\"team-logo[^\"]*\"[^>]*>",
                "");
    }

    private static String collapseWhitespace(String html) {
        return html.replaceAll("\\s+", " ").trim();
    }

    @Test
    void givenMultiPhaseSeasonTeam_whenGenerate_thenPhaseBreakdownSectionVisible() throws IOException {
        Path teamProfile = tempDir.resolve("season").resolve("2023-1-season-2023")
                .resolve("team").resolve("adr.html");
        assertThat(teamProfile).exists();
        Document doc = Jsoup.parse(Files.readString(teamProfile));
        var heading = doc.select("h2.section-title").stream()
                .filter(h -> "Phase Breakdown".equals(h.text()))
                .findFirst()
                .orElse(null);
        assertNotNull(heading,
                "Multi-phase team-profile.html must contain a 'Phase Breakdown' section heading");

        var breakdownSection = heading.parent();
        assertNotNull(breakdownSection, "Phase Breakdown heading must have a parent section");
        var rows = breakdownSection.select("table tbody tr");
        assertThat(rows.size()).as("Phase Breakdown table must list at least 2 phases").isGreaterThanOrEqualTo(2);
    }

    @Test
    void givenMultiPhaseSeasonTeam_whenGenerate_thenStandingsPanelUsesCombinedView() throws IOException {
        Path teamProfile = tempDir.resolve("season").resolve("2023-1-season-2023")
                .resolve("team").resolve("adr.html");
        Document doc = Jsoup.parse(Files.readString(teamProfile));



        var firstSectionTitle = doc.selectFirst("h2.section-title");
        assertNotNull(firstSectionTitle, "team-profile.html must still contain its main standings panel");
        assertThat(firstSectionTitle.text()).isEqualTo("Record");
        var recordSection = firstSectionTitle.parent();
        assertNotNull(recordSection);
        var season = seasonRepository.findByYearAndNumber(2023, 1).getFirst();
        var phase = seasonPhaseService.findRegularPhase(season.getId());
        var standing = standingsService.calculateStandings(phase.getId(), null).stream()
                .filter(s -> s.getTeam().getShortName().equals("ADR")).findFirst().orElseThrow();
        assertThat(recordSection.select(".profile-metrics dd").eachText()).containsExactly(
                String.valueOf(standing.getPoints()), String.valueOf(standing.getPlayed()),
                String.valueOf(standing.getWins()), String.valueOf(standing.getDraws()),
                String.valueOf(standing.getLosses()), standing.getPointsRatio(), standing.getPointDifferenceLabel());
    }

    @Test
    void givenMultiPhaseSeasonTeam_whenGenerate_thenSingleProfileUrl() {
        Path teamDir = tempDir.resolve("season").resolve("2023-1-season-2023").resolve("team");
        assertThat(teamDir.resolve("adr-regular.html")).doesNotExist();
        assertThat(teamDir.resolve("adr-playoff.html")).doesNotExist();
        assertThat(teamDir.resolve("adr-placement.html")).doesNotExist();

        assertThat(teamDir.resolve("adr.html")).exists();
    }

    @Test
    @Transactional
    void givenGuestStart_whenGenerate_thenEachTeamCountsOnlyItsOwnPoints() throws IOException {
        // given
        var season = seasonRepository.findByYearAndNumber(2026, 4).getFirst();
        var lineups = raceLineupRepository.findByRaceMatchdaySeasonId(season.getId());
        var regular = lineups.stream().filter(row -> "ADR".equals(row.getTeam().getShortName())).findFirst().orElseThrow();
        var driver = regular.getDriver();
        int ownPoints = raceResultRepository.findByRaceMatchdaySeasonId(season.getId()).stream()
                .filter(row -> row.getDriver().getId().equals(driver.getId())).mapToInt(RaceResult::getPointsTotal).sum();
        var foreign = raceResultRepository.findByRaceMatchdaySeasonId(season.getId()).stream().map(RaceResult::getRace)
                .filter(race -> lineups.stream().filter(row -> row.getRace().getId().equals(race.getId()))
                        .noneMatch(row -> row.getDriver().getId().equals(driver.getId()))).findFirst().orElseThrow();
        var host = lineups.stream().filter(row -> row.getRace().getId().equals(foreign.getId())).findFirst().orElseThrow().getTeam();
        raceLineupRepository.saveAndFlush(new RaceLineup(foreign, driver, host, true));
        var start = new RaceResult(foreign, driver, 12, 12, false);
        start.setPointsTotal(10);
        raceResultRepository.saveAndFlush(start);

        // when
        var profiles = generate(season, "guest-points");

        // then
        assertThat(ownPoints).isPositive();
        assertThat(points(profiles, host, driver.getPsnId())).as("the guest team counts the guest start").isEqualTo("10");
        assertThat(points(profiles, regular.getTeam(), driver.getPsnId())).as("the home team counts only its own races")
                .isEqualTo(String.valueOf(ownPoints));
    }

    @Test
    @Transactional
    void givenGroupWithoutResultInPlayedPhase_whenGenerate_thenItsTeamsStillGetProfiles() throws IOException {
        // given
        var season = seasonRepository.findByYearAndNumber(2023, 1).getFirst();
        var phase = seasonPhaseService.findRegularPhase(season.getId());
        var group = new SeasonPhaseGroup(phase, "Test Group Unplayed", 9);
        entityManager.persist(group);
        var team = teamRepository.findAll().stream().filter(row -> "T-ALF".equals(row.getShortName())).findFirst().orElseThrow();
        var place = new PhaseTeam(phase, team);
        place.setGroup(group);
        entityManager.persist(place);
        entityManager.flush();

        // when
        var profiles = generate(season, "unplayed-group");

        // then
        assertThat(profiles.resolve(siteSlugService.allocate().team(team.getId()) + ".html"))
                .as("the group's standings page links this profile").exists();
    }

    private Path generate(Season season, String folder) throws IOException {
        var output = SitegenTestDir.create(folder);
        var slug = siteSlugger.slugify(season.getDisplayLabel());
        teamProfilePageGenerator.generate(new GenerationContext(output, season, slug, season.getName(), false, null,
                siteSlugService.allocate()), new SiteGeneratorService.GenerationResult());
        return output.resolve("season").resolve(slug).resolve("team");
    }

    private String points(Path profiles, Team team, String psnId) throws IOException {
        var page = Jsoup.parse(Files.readString(profiles.resolve(siteSlugService.allocate().team(team.getId()) + ".html")));
        return page.select(".profile-roster tbody tr").stream()
                .filter(row -> row.child(0).text().equals(psnId)).findFirst().orElseThrow().child(1).text();
    }

    @Test
    @Transactional
    void givenUnplayedSeasonWithSavedLineup_whenGenerate_thenProfileListsTheRegisteredRoster() throws IOException {
        // given
        var season = seasonRepository.findByYearAndNumber(2024, 3).getFirst();
        var team = adr();
        var chosen = driverRepository.findByPsnId("ADR_Driver01").orElseThrow();
        var other = driverRepository.findByPsnId("ADR_Driver02").orElseThrow();
        testHelper.createSeasonDriver(season, chosen, team);
        testHelper.createSeasonDriver(season, other, team);
        fieldForUpcomingRace(season, chosen, team);

        // when
        var profiles = generate(season, "unplayed-lineup");

        // then
        assertThat(rosterOf(profiles, team)).as("the saved lineup stays private")
                .containsExactlyInAnyOrder(chosen.getPsnId(), other.getPsnId());
    }

    @Test
    @Transactional
    void givenPlayedSeasonWithLineupForTheNextRace_whenGenerate_thenNewDriverStaysPrivate() throws IOException {
        // given
        var season = seasonRepository.findByYearAndNumber(2026, 4).getFirst();
        var team = adr();
        var before = rosterOf(generate(season, "before-lineup"), team);
        var newDriver = driverRepository.findByPsnId("Test_Guest_1").orElseThrow();
        fieldForUpcomingRace(season, newDriver, team);

        // when
        var profiles = generate(season, "upcoming-lineup");

        // then
        assertThat(rosterOf(profiles, team)).as("the lineup of the next race stays private")
                .containsExactlyElementsOf(before).doesNotContain(newDriver.getPsnId());
    }

    @Test
    @Transactional
    void givenOneRaceWithoutLineupRow_whenGenerate_thenProfileTotalEqualsTheStandings() throws IOException {
        // given
        var season = seasonRepository.findByYearAndNumber(2026, 4).getFirst();
        var team = adr();
        var row = raceLineupRepository.findByRaceMatchdaySeasonId(season.getId()).stream()
                .filter(lineup -> lineup.getTeam().getId().equals(team.getId())).findFirst().orElseThrow();
        raceLineupRepository.delete(row);
        raceLineupRepository.flush();

        // when
        var profiles = generate(season, "missing-row");

        // then
        var page = Jsoup.parse(Files.readString(profiles.resolve(siteSlugService.allocate().team(team.getId()) + ".html")));
        int total = page.select(".profile-roster tbody tr").stream().mapToInt(line -> Integer.parseInt(line.child(1).text())).sum();
        var standing = standingsService.calculateStandings(seasonPhaseService.findRegularPhase(season.getId()).getId(), null)
                .stream().filter(entry -> entry.getTeam().getId().equals(team.getId())).findFirst().orElseThrow();
        assertThat(total).as("a result without a lineup row counts by registration").isEqualTo(standing.getPointsFor());
    }

    private Team adr() {
        return teamRepository.findAll().stream().filter(row -> "ADR".equals(row.getShortName())).findFirst().orElseThrow();
    }

    private void fieldForUpcomingRace(Season season, Driver driver, Team team) {
        var matchday = testHelper.createMatchdayInRegularPhase(season, "Test Upcoming", 90);
        var opponent = teamRepository.findAll().stream().filter(row -> "ICL".equals(row.getShortName())).findFirst().orElseThrow();
        var race = testHelper.createRace(matchday, testHelper.createMatch(matchday, team, opponent));
        raceLineupRepository.saveAndFlush(new RaceLineup(race, driver, team));
    }

    private List<String> rosterOf(Path profiles, Team team) throws IOException {
        var page = Jsoup.parse(Files.readString(profiles.resolve(siteSlugService.allocate().team(team.getId()) + ".html")));
        return page.select(".profile-roster tbody td:first-child").eachText();
    }
}
