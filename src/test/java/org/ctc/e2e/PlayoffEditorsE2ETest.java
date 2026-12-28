package org.ctc.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.time.LocalDate;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PlacementMatches;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.PlayoffRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.PlayoffSeedingService;
import org.ctc.domain.service.PlayoffService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@Tag("e2e")
class PlayoffEditorsE2ETest extends PlaywrightConfig {
    @Autowired TestHelper helper;
    @Autowired PlayoffRepository playoffs;
    @Autowired PlayoffService playoffService;
    @Autowired PlayoffSeedingService seeding;
    @Autowired MatchRepository matches;
    @Autowired PhaseTeamRepository phaseTeams;
    @Autowired TeamRepository teams;

    @BeforeEach
    void setUp() { setupPage(); }

    private final java.util.List<TestHelper.SeasonFixture> owned = new java.util.ArrayList<>();

    private TestHelper.SeasonFixture own(TestHelper.SeasonFixture fixture) {
        owned.add(fixture);
        return fixture;
    }

    @AfterEach
    void tearDown() {
        teardownPage();
        for (var fixture : owned) {
            phaseTeams.deleteAll(phaseTeams.findByPhaseId(fixture.matchday().getPhase().getId()));
            helper.deleteSeasonCascade(fixture.season());
            teams.deleteAll(java.util.List.of(fixture.homeTeam(), fixture.awayTeam()));
        }
    }

    @Test
    void givenNewPlayoff_whenBlankNameIsCorrected_thenScheduleRemainsAndBracketIsCreated() {
        // given
        var fixture = helper.createFullSeasonFixture("Test Playoff Editor " + UUID.randomUUID().toString().substring(0, 8));
        var seasonId = fixture.season().getId();
        page.navigate(url("/admin/playoffs/new?seasonId=" + seasonId));
        page.locator("#numberOfTeams").selectOption("4");
        page.locator("#startDate").fill("2028-01-01");
        page.locator("#endDate").fill("2028-06-30");
        page.locator("#eventDurationMinutes").fill("90");

        // when
        page.locator(".entity-editor-form").evaluate("form => form.noValidate = true");
        page.locator(".entity-editor-actions button").click();

        // then
        assertThat(page.locator("#name-error")).isVisible();
        assertThat(page.locator("#name")).hasAttribute("aria-invalid", "true");
        assertThat(page.locator("#seasonId")).hasValue(seasonId.toString());
        assertThat(page.locator("#startDate")).hasValue("2028-01-01");
        assertThat(page.locator("#endDate")).hasValue("2028-06-30");
        assertThat(page.locator("#numberOfTeams")).hasValue("4");
        assertThat(page.locator(".entity-editor-actions a")).hasAttribute("href", "/admin/playoffs?seasonId=" + seasonId);

        // when
        page.locator("#name").fill("Test Editor Playoffs");
        page.locator(".entity-editor-actions button").click();

        // then
        assertThat(page).hasURL(url("/admin/playoffs?seasonId=" + seasonId));
        var saved = playoffs.findBySeasonId(seasonId).orElseThrow();
        assertEquals(LocalDate.of(2028, 1, 1), saved.getStartDate());
        assertEquals(LocalDate.of(2028, 6, 30), saved.getEndDate());
        assertEquals(90, saved.getEventDurationMinutes());
    }

    @Test
    void givenMobileSeeding_whenTeamIsSavedThenMatchupIsDecided_thenAssignmentsPersistAndOnlyNumbersCanChange() {
        // given
        var fixture = own(helper.createFullSeasonFixture("Test Seeding Editor " + UUID.randomUUID().toString().substring(0, 8)));
        var playoff = helper.createPlayoffInPhase(fixture.season(), "Test Editor Seeding", 4);
        var path = "/admin/playoffs/" + playoff.getId() + "/seed";
        page.setViewportSize(390, 768);
        page.navigate(url(path));

        // then
        assertFalse((Boolean) page.evaluate("document.documentElement.scrollWidth > innerWidth"));
        assertThat(page.getByLabel("Matchup 1 · Team 1", new com.microsoft.playwright.Page.GetByLabelOptions().setExact(true))).isVisible();
        assertThat(page.locator("#automatic-seeding")).containsText("Save edited seed numbers above");

        // when
        page.locator("#seed-team-0").selectOption(fixture.homeTeam().getId().toString());
        page.locator("#seed-number-0").fill("1");
        page.locator(".entity-editor-actions button").click();
        page.navigate(url(path));

        // then
        assertThat(page.locator("#seed-team-0")).hasValue(fixture.homeTeam().getId().toString());
        assertThat(page.locator("#seed-number-0")).hasValue("1");
        assertThat(page.locator("#seed-team-1")).hasValue("");

        // when
        var matchupId = seeding.getSeedingData(playoff.getId()).firstRound().getMatchups().getFirst().getId();
        playoffService.declareBye(matchupId);
        page.reload();

        // then
        assertThat(page.locator("[data-testid='seeding-frozen']")).isVisible();
        assertThat(page.locator("#seed-team-0")).hasCount(0);
        assertThat(page.locator(".seed-team-name").first()).containsText(fixture.homeTeam().getName());
        assertThat(page.locator(".seed-input")).hasCount(1);
        assertThat(page.locator("#automatic-seeding")).hasCount(0);
        assertFalse((Boolean) page.evaluate("document.documentElement.scrollWidth > innerWidth"));

        // when
        page.locator("#seed-number-0").fill("12");
        page.locator(".entity-editor-actions button").click();
        page.navigate(url(path));

        // then
        assertThat(page.locator("#seed-number-0")).hasValue("12");
        assertThat(page.locator(".seed-team-name").first()).containsText(fixture.homeTeam().getName());
    }

    @Test
    void givenNoStoredNumbers_whenTeamsAreChosen_thenTheNumbersFollowTheRegularSeasonTable() {
        // given
        var fixture = own(helper.createFullSeasonFixture("Test Seed Suggestion " + UUID.randomUUID().toString().substring(0, 8)));
        for (var team : java.util.List.of(fixture.homeTeam(), fixture.awayTeam())) phaseTeams.save(new PhaseTeam(fixture.matchday().getPhase(), team));
        fixture.match().setHomeScore(10);
        fixture.match().setAwayScore(20);
        matches.save(fixture.match());
        var bracket = playoffService.createBracket(fixture.season().getId(), new PlayoffService.BracketSetup(PhaseType.PLACEMENT, "Test Suggestion", 4, 9,
                PlacementMatches.ALL, 1, null, null, null, null, null, null, false));
        var places = seeding.getSeedingData(bracket.getId()).regularPlaces();
        assertEquals(java.util.Map.of(fixture.awayTeam().getId(), 1, fixture.homeTeam().getId(), 2), places);
        page.navigate(url("/admin/playoffs/" + bracket.getId() + "/seed"));

        // when
        page.locator("#seed-team-2").selectOption(fixture.awayTeam().getId().toString());

        // then
        assertThat(page.locator("#seed-number-2")).hasValue("9");

        // when
        page.locator("#seed-team-0").selectOption(fixture.homeTeam().getId().toString());

        // then
        assertThat(page.locator("#seed-number-0")).hasValue("10");
        assertThat(page.locator("#seed-number-2")).hasValue("9");

        // when
        page.locator("#seed-number-0").fill("14");
        page.locator("#seed-team-2").selectOption("");

        // then
        assertThat(page.locator("#seed-number-0")).hasValue("14");
        assertThat(page.locator("#seed-number-2")).hasValue("");

        // when
        page.locator("#seed-number-2").evaluate("input => input.removeAttribute('max')");
        page.locator("#seed-number-2").fill("200");
        page.locator("#seed-team-2").selectOption(fixture.awayTeam().getId().toString());
        page.locator(".entity-editor-actions button").click();
        assertThat(page.locator(".alert-error")).containsText("Seed number 200 is not between 1 and 199");
        page.locator("#seed-team-3").selectOption(fixture.homeTeam().getId().toString());
        page.locator("#seed-team-0").selectOption("");

        // then
        assertThat(page.locator("#seed-number-0")).hasValue("14");
        assertThat(page.locator("#seed-number-2")).hasValue("200");
        assertThat(page.locator("#seed-number-3")).hasValue("10");

        // when
        page.locator("#suggest-seeds").click();

        // then
        assertThat(page.locator("#seed-number-0")).hasValue("");
        assertThat(page.locator("#seed-number-2")).hasValue("9");
        assertThat(page.locator("#suggest-seeds-status")).containsText("Save to store them");
        assertEquals(java.util.Map.of(), seeding.getSeedingData(bracket.getId()).seedNumbers());

        // when
        page.locator("#seed-number-2").fill("30");
        page.locator(".entity-editor-actions button").click();
        page.navigate(url("/admin/playoffs/" + bracket.getId() + "/seed"));
        page.locator("#seed-team-3").selectOption("");

        // then
        assertThat(page.locator("#seed-number-2")).hasValue("30");
        page.locator("#suggest-seeds").click();
        assertThat(page.locator("#seed-number-2")).hasValue("9");
    }

    @Test
    void givenBracket_whenUsedWithoutAMouse_thenMatchupsAreLinksAndLegsAreSavedExplicitly() {
        // given
        var fixture = helper.createFullSeasonFixture("Test Bracket Access " + UUID.randomUUID().toString().substring(0, 8));
        var playoff = helper.createPlayoffInPhase(fixture.season(), "Test Bracket Access", 4);
        var round = playoff.getRounds().getFirst();
        var path = "/admin/playoffs?seasonId=" + fixture.season().getId();
        page.navigate(url(path));

        // then
        var bracket = page.getByRole(com.microsoft.playwright.options.AriaRole.REGION,
                new com.microsoft.playwright.Page.GetByRoleOptions().setName("Playoff bracket"));
        assertThat(bracket.getByRole(com.microsoft.playwright.options.AriaRole.LINK)).hasCount(3);

        // when
        var legs = page.getByLabel("Races in " + round.getLabel(), new com.microsoft.playwright.Page.GetByLabelOptions().setExact(true));
        legs.selectOption("2");
        page.navigate(url(path));

        // then
        assertThat(legs).hasValue("1");

        // when
        legs.selectOption("2");
        page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
                new com.microsoft.playwright.Page.GetByRoleOptions().setName("Save races in " + round.getLabel()).setExact(true)).click();
        page.navigate(url(path));

        // then
        assertThat(legs).hasValue("2");
        helper.deleteSeasonCascade(fixture.season());
    }

    @Test
    void givenReadyMatchup_whenAddingLegWithoutJavaScript_thenRaceIsCreatedAndLinkedForConfiguration() {
        var fixture = helper.createFullSeasonFixture("Test Leg Editor " + UUID.randomUUID().toString().substring(0, 8));
        var playoff = helper.createPlayoffInPhase(fixture.season(), "Test Leg Preparation", 4);
        var matchupId = playoff.getRounds().getFirst().getMatchups().getFirst().getId();
        seeding.seedTeam(matchupId, fixture.homeTeam().getId(), 1);
        seeding.seedTeam(matchupId, fixture.awayTeam().getId(), 2);
        try (var context = browser.newContext(new com.microsoft.playwright.Browser.NewContextOptions()
                .setJavaScriptEnabled(false).setViewportSize(390, 768))) {
            var nativePage = context.newPage();
            nativePage.navigate(url("/admin/playoffs/matchup/" + matchupId));
            assertThat(nativePage.locator("input[name='track'], input[name='car'], input[name='dateTime']")).hasCount(0);
            nativePage.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
                    new com.microsoft.playwright.Page.GetByRoleOptions().setName("Add Race").setExact(true)).click();
            assertThat(nativePage.locator(".alert-success")).containsText("Race added");
            assertThat(nativePage.locator("tbody tr")).hasCount(1);
            var legs = playoffService.getMatchupDetail(matchupId).legs();
            assertEquals(1, legs.size());
            assertThat(nativePage.getByRole(com.microsoft.playwright.options.AriaRole.LINK,
                    new com.microsoft.playwright.Page.GetByRoleOptions().setName("View Race").setExact(true)))
                    .hasAttribute("href", "/admin/races/" + legs.getFirst().getId());
            assertFalse((Boolean) nativePage.evaluate("document.documentElement.scrollWidth > innerWidth"));
        }
    }


    @Test
    void givenPhaseForm_whenPlacementBracketIsCreated_thenOnlyEffectiveFieldsShowAndTheBracketOpens() {
        // given
        var fixture = helper.createFullSeasonFixture("Test Placement Form " + UUID.randomUUID().toString().substring(0, 8));
        page.navigate(url("/admin/seasons/" + fixture.season().getId() + "/phases/new"));

        // when / then
        page.locator("#phaseType").selectOption("REGULAR");
        assertThat(page.locator("#format")).isVisible();
        assertThat(page.locator("#numberOfTeams")).isHidden();
        page.locator("#phaseType").selectOption("PLAYOFF");
        assertThat(page.locator("#layout")).isHidden();
        assertThat(page.locator("#format")).isHidden();
        assertThat(page.locator("#totalRounds")).isHidden();
        assertThat(page.locator("#numberOfTeams")).isVisible();
        assertThat(page.locator("#bestPlace")).isHidden();
        page.locator("#phaseType").selectOption("PLACEMENT");
        page.locator("#layout").selectOption("LEAGUE");
        assertThat(page.locator("#format")).isVisible();
        assertThat(page.locator("#numberOfTeams")).isHidden();
        page.locator("#layout").selectOption("BRACKET");
        assertThat(page.locator("#bestPlace")).hasValue("5");

        // when
        page.locator("#label").fill("Test Placement Round");
        page.locator(".entity-editor-actions button").click();
        page.locator("#bracket a").click();

        // then
        assertThat(page.locator(".bracket-round-label")).hasText(new String[] {"Places 5-8", "5th Place Match", "7th Place Match"});
    }
}
