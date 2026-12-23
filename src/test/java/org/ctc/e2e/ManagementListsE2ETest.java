package org.ctc.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@Tag("e2e")
class ManagementListsE2ETest extends PlaywrightConfig {
    @Autowired TestHelper helper;
    @Autowired DriverRepository driverRepository;
    @Autowired SeasonRepository seasonRepository;
    @Autowired org.ctc.domain.repository.RaceRepository races;
    @Autowired TeamRepository teamRepository;

    private final List<Driver> drivers = new ArrayList<>();
    private final List<Team> teams = new ArrayList<>();
    private final List<Season> seasons = new ArrayList<>();
    private Season previousActive;

    @BeforeEach
    void setUp() { setupPage(); }

    @AfterEach
    void tearDown() {
        teardownPage();
        seasons.forEach(helper::deleteSeasonCascade);
        if (previousActive != null) {
            previousActive.setActive(true);
            seasonRepository.saveAndFlush(previousActive);
        }
        driverRepository.deleteAll(drivers);
        for (int index = teams.size() - 1; index >= 0; index--) teamRepository.delete(teams.get(index));
    }

    @Test
    void givenDriversAcrossPages_whenFilterSortAndReset_thenResultsAndKeyboardFocusStayConsistent() {
        var prefix = "Test_Directory_" + UUID.randomUUID().toString().substring(0, 8);
        for (int index = 0; index < 27; index++) {
            var driver = helper.createDriver(prefix + "_" + String.format("%02d", index),
                    "Test Directory " + String.format("%02d", 26 - index));
            driver.setActive(index != 26);
            drivers.add(driverRepository.save(driver));
        }
        page.navigate(url("/admin/drivers"));
        var search = page.locator("[data-list-search]");
        search.fill("  " + prefix.toUpperCase() + "  ");
        assertThat(page.locator(".driver-row:visible")).hasCount(20);
        assertThat(page.locator("[data-list-count]")).hasText("27 drivers. Showing 1 to 20.");

        page.locator("#nextPage").click();
        assertThat(page.locator(".driver-row:visible")).hasCount(7);
        var nicknameSort = page.locator("th[data-col='1'] button");
        nicknameSort.focus();
        page.keyboard().press("Enter");
        assertThat(page.locator("th[data-col='1']")).hasAttribute("aria-sort", "ascending");
        assertThat(page.locator("#pageInfo")).hasText("Page 1 of 2");
        assertThat(page.locator(".driver-row:visible").first()).containsText(prefix + "_26");

        page.locator("[data-list-team]").selectOption("none");
        assertThat(page.locator(".driver-row:visible")).hasCount(20);
        page.locator("[data-list-status]").selectOption("inactive");
        assertThat(page.locator(".driver-row:visible")).hasCount(1);
        search.fill(prefix + "_00");
        assertThat(page.locator("[data-list-empty]")).isVisible();
        assertThat(page.locator(".driver-row:visible")).hasCount(0);
        page.locator("[data-list-reset]").focus();
        page.keyboard().press("Enter");
        assertThat(search).isFocused();
        assertThat(search).hasValue("");
        assertThat(page.locator("[data-list-status]")).hasValue("all");
        assertThat(page.locator("[data-list-team]")).hasValue("all");
        assertThat(page.locator(".driver-row:visible")).hasCount(20);
        assertThat(page.locator("[data-list-empty]")).not().isVisible();
        search.fill(prefix);
        assertThat(page.locator(".driver-row:visible").first()).containsText(prefix + "_26");
        assertThat(page.locator("th[data-col='1']")).hasAttribute("aria-sort", "ascending");
    }

    @Test
    void givenDriversOfASubTeam_whenFilteredByTheParentTeam_thenOnlyTheyAreShown() {
        // given
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        var parent = helper.createTeam("Test Filter Parent " + suffix, "Test_FP_" + suffix);
        teams.add(parent);
        var subTeam = helper.createSubTeam("Test Filter Sub " + suffix, "Test_FS_" + suffix, parent);
        teams.add(subTeam);
        var season = helper.createSeason("Test Filter Season " + suffix);
        seasons.add(season);
        var member = helper.createDriver("Test_Filter_In_" + suffix, "Test Filter In");
        drivers.add(member);
        drivers.add(helper.createDriver("Test_Filter_Out_" + suffix, "Test Filter Out"));
        helper.createSeasonDriver(season, member, subTeam);
        page.navigate(url("/admin/drivers"));

        // when
        page.locator("[data-list-team]").selectOption(parent.getId().toString());

        // then
        assertThat(page.locator(".driver-row:visible")).hasCount(1);
        assertThat(page.locator(".driver-row:visible")).containsText("Test_Filter_In_" + suffix);
        assertThat(page.locator(".driver-row:visible")).containsText("Test_FS_" + suffix);
    }

    @Test
    void givenRacesInTwoMonths_whenSortedByDateWithTheKeyboard_thenTheyRunChronologically() {
        // given
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        var season = helper.createSeason("Test-Directory Races " + suffix);
        seasons.add(season);
        var matchday = helper.createMatchdayInRegularPhase(season, "Test-Directory Matchday", 1);
        var early = race(matchday, "T-DIR-E-" + suffix, "2026-11-20T20:00:00Z");
        var late = race(matchday, "T-DIR-L-" + suffix, "2026-12-05T20:00:00Z");
        page.navigate(url("/admin/races?seasonId=" + season.getId()));

        // when
        page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
                new com.microsoft.playwright.Page.GetByRoleOptions().setName("Sort by Date")).focus();
        page.keyboard().press("Enter");

        // then
        var rows = page.locator("#racesTable tbody tr");
        assertThat(page.locator("#racesTable th[aria-sort='ascending']")).hasText("Date");
        assertThat(rows.nth(0)).containsText(early);
        assertThat(rows.nth(1)).containsText(late);

        // when
        page.keyboard().press("Enter");

        // then
        assertThat(rows.nth(0)).containsText(late);

        // when
        page.locator("#raceFilter").fill(early.toLowerCase());

        // then
        assertThat(page.locator("#racesTable tbody tr:visible")).hasCount(1);
        assertThat(page.locator("[data-list-count]")).hasText("1 race");
    }

    private String race(org.ctc.domain.model.Matchday matchday, String homeShort, String start) {
        var home = helper.createTeam("Test Directory " + homeShort, homeShort);
        var away = helper.createTeam("Test Directory Away " + homeShort, homeShort + "-A");
        teams.add(home);
        teams.add(away);
        var race = helper.createRace(matchday, helper.createMatch(matchday, home, away));
        race.setDateTime(java.time.Instant.parse(start));
        races.save(race);
        return homeShort;
    }

    @Test
    void givenSubTeam_whenSearch_thenItsParentGroupAndActionsRemainVisible() {
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        var parent = helper.createTeam("Test Directory Parent " + suffix, "T-DIR-P-" + suffix);
        teams.add(parent);
        teams.add(helper.createSubTeam("Test Directory Sub " + suffix, "T-DIR-S-" + suffix, parent));
        page.navigate(url("/admin/teams"));
        page.locator("[data-list-search]").fill("t-dir-s-" + suffix);
        var group = page.locator("tbody[data-list-entry]:visible");
        assertThat(group).hasCount(1);
        assertThat(group).containsText(parent.getShortName());
        assertThat(group.locator(".sub-team-row")).hasCount(1);
        assertThat(group.locator("a[href='/admin/teams/" + parent.getId() + "/edit']")).isVisible();
        assertThat(page.locator("[data-list-count]")).hasText("1 team group");
        page.locator("[data-list-search]").fill("no-match-" + suffix);
        assertThat(page.locator("[data-list-empty]")).isVisible();
        page.locator("[data-list-reset]").click();
        assertThat(page.locator("[data-list-search]")).isFocused();
        assertThat(page.locator("a[href='/admin/teams/" + parent.getId() + "']")).isVisible();
    }

    @Test
    void givenActiveAndInactiveSeasons_whenCombineFilters_thenOnlyMatchingSeasonIsShown() {
        var prefix = "Test-Directory " + UUID.randomUUID().toString().substring(0, 8);
        var active = helper.createSeason(prefix + " Active");
        previousActive = seasonRepository.findByActiveTrue().orElse(null);
        if (previousActive != null) {
            previousActive.setActive(false);
            seasonRepository.saveAndFlush(previousActive);
        }
        active.setActive(true);
        seasons.add(seasonRepository.save(active));
        var inactive = helper.createSeason(prefix + " Inactive");
        inactive.setActive(false);
        seasons.add(seasonRepository.save(inactive));
        page.navigate(url("/admin/seasons"));
        page.locator("[data-list-search]").fill(prefix);
        page.locator("[data-list-status]").selectOption("inactive");
        var row = page.locator("[data-list-entry]:visible");
        assertThat(row).hasCount(1);
        assertThat(row).containsText(inactive.getName());
        assertThat(page.locator("[data-list-count]")).hasText("1 season");
        page.locator("[data-list-status]").selectOption("active");
        assertThat(row).containsText(active.getName());
        page.locator("[data-list-reset]").click();
        assertThat(page.locator("[data-list-search]")).hasValue("");
        assertThat(page.locator("[data-list-status]")).hasValue("all");
    }
}
