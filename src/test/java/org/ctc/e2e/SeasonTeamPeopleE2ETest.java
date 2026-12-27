package org.ctc.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import com.microsoft.playwright.options.FilePayload;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.assertj.core.groups.Tuple;
import org.ctc.TestHelper;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TeamRole;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.service.PersonInput;
import org.ctc.domain.service.SeasonManagementService;
import org.ctc.domain.service.TeamManagementService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

@Tag("e2e")
class SeasonTeamPeopleE2ETest extends PlaywrightConfig {
    private static final Path SCREENSHOTS = Path.of(".screenshots/signups");
    private static final String USER_ID = "123456789012345678";

    @Autowired TestHelper helper;
    @Autowired SeasonManagementService service;
    @Autowired TeamManagementService teamManagement;
    @Autowired SeasonTeamRepository seasonTeams;
    @Autowired TransactionTemplate tx;
    private TestHelper.SeasonFixture fixture;
    private UUID home;
    private UUID away;

    @BeforeEach
    void setUp() {
        setupPage();
        fixture = helper.createFullSeasonFixture("TPE" + UUID.randomUUID().toString().substring(0, 6));
        home = place(fixture.homeTeam());
        away = place(fixture.awayTeam());
        service.savePeople(home, List.of(person(TeamRole.MANAGER, "Test Manager", USER_ID), person(TeamRole.STEWARD, "Test <b>Steward</b>", null)));
        service.savePeople(away, List.of(person(TeamRole.BROADCASTER, "Test Caster", null)));
    }

    @AfterEach
    void tearDown() {
        teardownPage();
        if (fixture == null) return;
        helper.deleteSeasonCascade(fixture.season());
        for (var team : List.of(fixture.homeTeam(), fixture.awayTeam())) teamManagement.delete(team.getId());
    }

    @Test
    void givenPeopleOfTwoTeams_whenChangingRemovingAndAddingInTheDialog_thenOnlyThatTeamIsSaved() {
        // given
        page.setViewportSize(1440, 1000);
        var rows = openDialog(away);
        assertThat(rows).hasCount(1);
        dialog().getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName("Add person")).click();
        page.keyboard().press("Escape");
        rows = open(home);
        assertThat(rows).hasCount(2);
        assertThat(name(1)).hasValue("Test Manager");
        assertThat(role(1)).hasValue("MANAGER");
        assertThat(userId(1)).hasValue(USER_ID);
        assertThat(name(2)).hasValue("Test <b>Steward</b>");
        capture("people-1440.png");

        // when
        remove(1).click();
        assertThat(rows).hasCount(1);
        assertThat(role(1)).isFocused();
        name(1).fill("Test Changed");
        userId(1).fill("223456789012345678");
        dialog().getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName("Add person")).click();
        assertThat(role(2)).isFocused();
        role(2).selectOption("BROADCASTER");
        name(2).fill("Test Added");
        save();

        // then
        assertThat(page.getByText("Updated: " + fixture.homeTeam().getShortName())).isVisible();
        assertThat(stored(home)).containsExactly(tuple(TeamRole.STEWARD, "Test Changed", "223456789012345678"),
                tuple(TeamRole.BROADCASTER, "Test Added", null));
        assertThat(stored(away)).containsExactly(tuple(TeamRole.BROADCASTER, "Test Caster", null));

        // when
        openDialog(home);
        remove(2).click();
        remove(1).click();
        assertThat(dialog().getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName("Add person"))).isFocused();
        save();

        // then
        assertThat(page.getByText("Updated: " + fixture.homeTeam().getShortName())).isVisible();
        assertThat(stored(home)).isEmpty();
    }

    @Test
    void givenIncompletePerson_whenSaving_thenTheDialogStaysOpenAtTheField() {
        // given
        page.setViewportSize(1440, 1000);
        openDialog(away);

        // when
        userId(1).fill("private.name");
        save();

        // then
        assertThat(userId(1)).isFocused();
        assertThat(dialog()).isVisible();

        // when
        userId(1).fill("");
        name(1).fill("---");
        save();

        // then
        assertThat(name(1)).isFocused();
        assertThat(dialog()).isVisible();
        assertThat(stored(away)).containsExactly(tuple(TeamRole.BROADCASTER, "Test Caster", null));
    }

    @Test
    void givenOversizedLogoOrInvisibleCharacter_whenSaving_thenTheTypedRowsStayUntilTheyAreCorrected() {
        // given
        page.setViewportSize(1440, 1000);
        var rows = openDialog(away);
        dialog().getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName("Add person")).click();
        role(2).selectOption("STEWARD");
        name(2).fill("Test\u200BTyped");
        var logo = page.locator("#season-logo-override");

        // when
        save();

        // then
        assertThat(name(2)).isFocused();
        assertThat(rows).hasCount(2);

        // when
        name(2).fill("Test Typed");
        logo.setInputFiles(new FilePayload("logo.png", "image/png", new byte[10 * 1024 * 1024 + 1]));
        save();

        // then
        assertThat(logo).isFocused();
        assertThat(name(2)).hasValue("Test Typed");
        assertThat(stored(away)).containsExactly(tuple(TeamRole.BROADCASTER, "Test Caster", null));

        // when
        logo.setInputFiles(new Path[0]);
        save();

        // then
        assertThat(page.getByText("Updated: " + fixture.awayTeam().getShortName())).isVisible();
        assertThat(stored(away)).containsExactly(tuple(TeamRole.BROADCASTER, "Test Caster", null), tuple(TeamRole.STEWARD, "Test Typed", null));
    }

    @Test
    void givenPhone_whenEditingPeople_thenEveryControlFitsTheDialog() {
        // given
        page.setViewportSize(390, 844);

        // when
        openDialog(home);
        dialog().getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName("Add person")).click();

        role(3).selectOption("BROADCASTER");

        // then
        capture("people-390.png");
        assertThat((Boolean) dialog().evaluate("dialog => dialog.scrollWidth <= dialog.clientWidth")).as("no sideways scrolling").isTrue();
        assertThat((Boolean) dialog().evaluate("dialog => { const box = dialog.getBoundingClientRect(); return [...dialog.querySelectorAll('.season-person :is(input, select, button)')]"
                + ".every(control => { const own = control.getBoundingClientRect(); return own.width > 0 && own.left >= box.left && own.right <= box.right; }); }"))
                .as("controls inside the dialog").isTrue();
    }

    @Test
    void givenAlmostFullList_whenAddingTheLastPerson_thenAllTwoHundredArriveAndNoMoreCanBeAdded() {
        // given
        service.savePeople(home, Collections.nCopies(199, person(TeamRole.BROADCASTER, "Test Caster", USER_ID)));
        page.setViewportSize(1440, 1000);
        var rows = openDialog(home);

        // when
        dialog().getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName("Add person")).click();
        role(200).selectOption("MANAGER");
        name(200).fill("Test Last");

        // then
        assertThat(rows).hasCount(200);
        assertThat(dialog().getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName("Add person"))).isDisabled();

        // when
        save();

        // then
        assertThat(page.getByText("Updated: " + fixture.homeTeam().getShortName())).isVisible();
        assertThat(stored(home)).hasSize(200).last().isEqualTo(tuple(TeamRole.MANAGER, "Test Last", null));
    }

    private Locator openDialog(UUID seasonTeamId) {
        page.navigate(url("/admin/seasons/" + fixture.season().getId()));
        page.locator("#season-setup > summary").click();
        return open(seasonTeamId);
    }

    private Locator open(UUID seasonTeamId) {
        page.locator(".season-team-edit[data-id='" + seasonTeamId + "']").click();
        assertThat(dialog()).isVisible();
        return dialog().locator(".season-person");
    }

    private Locator dialog() { return page.locator("#seasonTeamModal"); }

    private Locator role(int number) { return labeled("Role of person " + number); }

    private Locator name(int number) { return labeled("Name of person " + number); }

    private Locator userId(int number) { return labeled("Discord user ID of person " + number); }

    private Locator remove(int number) { return labeled("Remove person " + number); }

    private Locator labeled(String label) { return dialog().getByLabel(label, new Locator.GetByLabelOptions().setExact(true)); }

    private void save() { dialog().getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName("Save")).click(); }

    private void capture(String file) {
        dialog().locator("#season-people").scrollIntoViewIfNeeded();
        page.screenshot(new Page.ScreenshotOptions().setPath(SCREENSHOTS.resolve(file)));
    }

    private List<Tuple> stored(UUID seasonTeamId) {
        return tx.execute(status -> seasonTeams.findById(seasonTeamId).orElseThrow().getPeople().stream()
                .map(person -> tuple(person.getRole(), person.getName(), person.getDiscordUserId())).toList());
    }

    private UUID place(Team team) {
        return seasonTeams.findBySeasonIdAndTeamId(fixture.season().getId(), team.getId()).orElseThrow().getId();
    }

    private static PersonInput person(TeamRole role, String name, String discordUserId) {
        return new PersonInput(null, role, name, discordUserId);
    }
}
