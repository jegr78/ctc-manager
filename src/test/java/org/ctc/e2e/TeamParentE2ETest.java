package org.ctc.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;

import com.microsoft.playwright.Browser;
import java.util.UUID;
import java.util.regex.Pattern;
import org.ctc.TestHelper;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.service.SeasonManagementService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@Tag("e2e")
class TeamParentE2ETest extends PlaywrightConfig {

    @Autowired TestHelper helper;
    @Autowired SeasonRepository seasons;
    @Autowired MatchRepository matches;
    @Autowired SeasonManagementService seasonManagement;
    private final String id = UUID.randomUUID().toString().substring(0, 5);
    private Team team;
    private Team community;

    @BeforeEach
    void setUp() {
        team = helper.createTeam("Test Parent Red " + id, "TR" + id);
        community = helper.createTeam("Test Parent Community " + id, "TC" + id);
        setupPage();
    }

    @AfterEach
    void tearDown() {
        teardownPage();
        helper.deleteCreated();
    }

    @Test
    void givenTeamApprovedWithoutAParent_whenChoosingOne_thenItIsASubTeamAndTheCommunityCannotGetAParent() {
        // when
        edit(team);
        page.getByLabel("Parent team", new com.microsoft.playwright.Page.GetByLabelOptions().setExact(true)).selectOption(community.getId().toString());
        save();

        // then
        assertThat(page).hasURL(Pattern.compile("/admin/teams$"));
        page.navigate(url("/admin/teams/" + team.getId()));
        assertThat(page.locator(".entity-facts")).containsText("Test Parent Community " + id);

        // when
        edit(community);

        // then
        assertThat(page.locator("#parentTeamId")).isDisabled();
        assertThat(page.locator("#parentTeamId-hint")).containsText("This team has sub-teams (TR" + id + ")");
        page.locator("#name").fill("Test Parent Renamed " + id);
        save();
        assertThat(page).hasURL(Pattern.compile("/admin/teams$"));

        // when
        edit(team);
        page.locator("#parentTeamId").selectOption("");
        save();

        // then
        edit(team);
        assertThat(page.locator("#parentTeamId")).hasValue("");
        assertThat(page.locator("#team-subteams")).isVisible();
    }

    @Test
    void givenPastResultsOnAPhone_whenSavingWithoutTheTick_thenTheErrorStandsAtTheTickAndNothingOverflows() {
        // given
        var season = helper.createSeason("Test_Parent_" + id);
        var rival = helper.createTeam("Test Parent Rival " + id, "TV" + id);
        season.addTeam(team);
        season.addTeam(rival);
        seasons.save(season);
        var match = helper.createMatch(helper.createMatchday(season, "MD 1", 1), team, rival);
        match.setHomeScore(60);
        match.setAwayScore(40);
        matches.save(match);
        teardownPage();
        setupPage(new Browser.NewContextOptions().setViewportSize(390, 844));

        // when
        edit(team);
        page.locator("#name").fill("Test Typed " + id);
        page.locator("#parentTeamId").selectOption(community.getId().toString());
        save();

        // then
        assertThat(page.locator("#parentChange-error")).hasText("Confirm the effects listed here.");
        assertThat(page.locator("#parentChangeConfirmed")).hasAttribute("aria-invalid", "true");
        assertThat(page.locator("#name")).hasValue("Test Typed " + id);
        assertThat(page.locator("#parentTeamId")).hasValue(community.getId().toString());
        Assertions.assertEquals(390, page.evaluate("document.documentElement.scrollWidth"));

        // when
        page.getByLabel("Change the parent team with these effects").check();
        save();

        // then
        assertThat(page).hasURL(Pattern.compile("/admin/teams$"));
        edit(team);
        assertThat(page.locator("#parentTeamId")).hasValue(community.getId().toString());
    }

    @Test
    void givenCommunityThatTakesPartItself_whenChoosingItAsParent_thenItsSeasonIsNamedBeforeTheChange() {
        // given
        var season = helper.createSeason("Test_Parent_" + id);
        seasonManagement.addTeamToSeason(season.getId(), team.getId());
        seasonManagement.addTeamToSeason(season.getId(), community.getId());

        // when
        edit(team);
        assertThat(page.locator("#parentChangeConfirmed")).hasCount(0);
        page.locator("#parentTeamId").selectOption(community.getId().toString());
        save();

        // then
        assertThat(page.locator("#parentChange-hint")).containsText("TC" + id + " has a place of its own in Test_Parent_" + id);
        assertThat(page.locator("#parentChangeConfirmed")).not().isChecked();

        // when
        page.locator("#parentChangeConfirmed").check();
        save();

        // then
        assertThat(page).hasURL(Pattern.compile("/admin/teams$"));
        edit(team);
        assertThat(page.locator("#parentTeamId")).hasValue(community.getId().toString());
    }

    private void edit(Team edited) {
        page.navigate(url("/admin/teams/" + edited.getId() + "/edit"));
    }

    private void save() {
        page.locator(".entity-editor-form button[type=submit]").click();
    }
}
