package org.ctc.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Mouse;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.AriaRole;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.repository.TeamRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@Tag("e2e")
class PowerRankingsEditorE2ETest extends PlaywrightConfig {
    @Autowired TestHelper helper;
    @Autowired SeasonTeamRepository seasonTeamRepository;
    @Autowired TeamRepository teamRepository;
    private Season season;
    private final List<Team> teams = new ArrayList<>();

    @BeforeEach
    void setUp() {
        setupPage();
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        season = helper.createSeason("Test-Rankings " + suffix, 2088, 91);
        for (int i = 0; i < 3; i++) {
            var team = helper.createTeam("Test Rankings Team " + i + " " + suffix, "T-PR-" + i + "-" + suffix);
            teams.add(team);
            var assignment = new SeasonTeam(season, team);
            assignment.setRating(90 - i * 10);
            seasonTeamRepository.save(assignment);
        }
        helper.createMatchdayInRegularPhase(season, "MD 1", 0);
    }

    @AfterEach
    void tearDown() {
        teardownPage();
        if (season != null) helper.deleteSeasonCascade(season);
        teams.forEach(team -> teamRepository.deleteById(team.getId()));
    }

    @Test
    void givenRatedTeams_whenReorderResetAndSubmitWithEnter_thenFocusRanksAndDownloadOrderStayConsistent() {
        page.navigate(url("/admin/tools/power-rankings"));
        page.locator("#seasonId").selectOption(season.getId().toString());
        page.locator("#seasonForm button[type=submit]").click();
        assertThat(page.locator("#seasonId")).hasValue(season.getId().toString());
        assertThat(page.locator("[data-ranking-stand][aria-current=page]")).hasText("Pre Season");
        var first = page.locator("[data-team-id='" + teams.get(0).getId() + "']");
        var second = page.locator("[data-team-id='" + teams.get(1).getId() + "']");
        assertThat(first.locator("[data-rank-up]")).isDisabled();
        second.locator("[data-rank-up]").focus();
        page.keyboard().press("Enter");
        assertThat(second.locator(".ranking-rank")).hasText("1");
        assertThat(second.locator("[data-rank-down]")).isFocused();
        assertThat(page.locator("#ranking-status")).containsText("position 1 of 3");
        page.locator("[data-reset-ranking]").click();
        assertThat(first.locator(".ranking-rank")).hasText("1");
        assertThat(page.locator("[data-reset-ranking]")).isFocused();
        var last = page.locator("[data-team-id='" + teams.get(2).getId() + "']");
        last.scrollIntoViewIfNeeded();
        var handle = first.locator(".ranking-drag-handle").boundingBox();
        var destination = last.boundingBox();
        page.mouse().move(handle.x + handle.width / 2, handle.y + handle.height / 2);
        page.mouse().down();
        page.mouse().move(destination.x + 10, destination.y + destination.height - 5, new Mouse.MoveOptions().setSteps(10));
        page.mouse().up();
        assertThat(first.locator(".ranking-rank")).hasText("3");
        page.setViewportSize(390, 768);
        assertEquals(false, page.evaluate("() => document.documentElement.scrollWidth > innerWidth"));
        stubRankingDownload(page);
        page.locator("#subtitle").fill("Test ranking & final");
        var request = page.waitForRequest("**/admin/tools/power-rankings/download", () -> page.locator("[data-download-ranking]").click());
        var body = URLDecoder.decode(request.postData(), StandardCharsets.UTF_8);
        var expectedIds = List.of(teams.get(1).getId(), teams.get(2).getId(), teams.get(0).getId());
        assertEquals(expectedIds.stream().map(id -> "teamIds=" + id).toList(),
                List.of(body.split("&")).stream().filter(part -> part.startsWith("teamIds=")).toList());
        assertTrue(body.contains("subtitle=Test ranking & final"));
        assertTrue(body.contains("seasonId=" + season.getId() + "&stand=" + season.getId()));
    }

    @Test
    void givenSavedPreSeason_whenMovingToTheMatchdayAndBack_thenEveryStandKeepsItsOrder() {
        // given
        page.navigate(url("/admin/tools/power-rankings?seasonId=" + season.getId()));
        page.locator("[data-team-id='" + teams.get(1).getId() + "'] [data-rank-up]").click();
        page.locator("#subtitle").press("Enter");
        assertThat(page.locator("#ranking-save-state")).hasText("This stand is saved.");

        // when
        page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("MD 1 →")).click();
        assertThat(page.locator("#ranking-save-state")).containsText("Starts with the order and ratings of Pre Season.");
        assertThat(page.locator("#subtitle")).hasValue("MD 1");
        page.locator("[data-reset-ranking]").click();
        page.getByLabel("Rating of " + teams.get(2).getShortName()).fill("99");
        page.locator("[data-reset-ranking]").click();
        assertThat(page.locator(".ranking-item").first()).hasAttribute("data-team-id", teams.get(2).getId().toString());
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Save Rankings")).click();
        assertThat(page.locator("#ranking-save-state")).hasText("This stand is saved.");

        // then
        assertThat(page.locator(".ranking-item").first()).hasAttribute("data-team-id", teams.get(2).getId().toString());
        assertThat(page.getByLabel("Rating of " + teams.get(2).getShortName())).hasValue("99");
        page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("← Pre Season")).click();
        assertThat(page.getByLabel("Rating of " + teams.get(2).getShortName())).hasValue("70");
        assertThat(page.locator(".ranking-item").first()).hasAttribute("data-team-id", teams.get(1).getId().toString());
    }

    @Test
    void givenUnsavedOrder_whenLeavingTheStand_thenTheBrowserAsksFirst() {
        // given
        page.navigate(url("/admin/tools/power-rankings?seasonId=" + season.getId()));
        page.locator("[data-team-id='" + teams.get(1).getId() + "'] [data-rank-up]").click();
        var asked = new ArrayList<String>();
        page.onDialog(dialog -> { asked.add(dialog.type()); dialog.accept(); });

        // when
        page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("MD 1 →")).click();
        assertThat(page.locator("#subtitle")).hasValue("MD 1");

        // then
        assertEquals(List.of("beforeunload"), asked);
    }

    @Test
    void givenJavaScriptDisabled_whenChooseSeasonAndDownload_thenNativeFormKeepsAllTeamsInRatingOrder() {
        try (var nativeContext = browser.newContext(new Browser.NewContextOptions().setJavaScriptEnabled(false))) {
            var nativePage = nativeContext.newPage();
            nativePage.navigate(url("/admin/tools/power-rankings"));
            nativePage.locator("#seasonId").selectOption(season.getId().toString());
            nativePage.locator("#seasonForm button[type=submit]").click();
            assertThat(nativePage.locator(".ranking-item")).hasCount(3);
            assertThat(nativePage.locator("[data-rank-up]").first()).not().isVisible();
            stubRankingDownload(nativePage);
            var request = nativePage.waitForRequest("**/admin/tools/power-rankings/download", () -> nativePage.locator("#rankingForm").getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName("Download PNG")).click());
            var body = URLDecoder.decode(request.postData(), StandardCharsets.UTF_8);
            assertEquals(teams.stream().map(team -> "teamIds=" + team.getId()).toList(),
                    List.of(body.split("&")).stream().filter(part -> part.startsWith("teamIds=")).toList());
        }
    }

    private static void stubRankingDownload(Page targetPage) {
        targetPage.route("**/admin/tools/power-rankings/download", route -> route.fulfill(new Route.FulfillOptions()
                .setStatus(200)
                .setContentType("image/png")
                .setHeaders(Map.of("Content-Disposition", "attachment; filename=power-rankings.png"))
                .setBody("ranking download fixture")));
    }
}
