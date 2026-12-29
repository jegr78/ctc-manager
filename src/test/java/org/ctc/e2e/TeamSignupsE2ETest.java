package org.ctc.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.Dialog;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import com.microsoft.playwright.options.FilePayload;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.admin.dto.SignupReviewForm;
import org.ctc.discord.service.DiscordGlobalConfigService;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TeamRole;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.repository.TeamSignupRepository;
import org.ctc.domain.service.FileStorageService;
import org.ctc.domain.service.SeasonManagementService;
import org.ctc.domain.service.TeamSignupDecisionService;
import org.ctc.testsupport.LocalWireMock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

@Tag("e2e")
class TeamSignupsE2ETest extends PlaywrightConfig {
    private static final Path SCREENSHOTS = Path.of(".screenshots/signups");
    private static final Path LOGO = Path.of("src/main/resources/static/admin/img/ctc-logo-white.png");
    private static final String USER_ID = "123456789012345678";
    private static final String GUILD = "223456789012345678";

    @RegisterExtension
    static WireMockExtension wm = LocalWireMock.server();

    @DynamicPropertySource
    static void discord(DynamicPropertyRegistry registry) {
        registry.add("app.discord.base-url", () -> wm.baseUrl() + "/api/v10");
        registry.add("app.discord.bot-token", () -> "test-bot-token");
        registry.add("app.discord.allowed-hosts", () -> "discord.com,localhost,127.0.0.1");
    }

    @Autowired TestHelper helper;
    @Autowired SeasonManagementService seasonService;
    @Autowired TeamSignupDecisionService decisions;
    @Autowired TeamSignupRepository signups;
    @Autowired SeasonRepository seasons;
    @Autowired SeasonTeamRepository seasonTeams;
    @Autowired TeamRepository teams;
    @Autowired DiscordGlobalConfigService discordConfigs;
    @Autowired FileStorageService files;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;
    private final String suffix = UUID.randomUUID().toString().substring(0, 5);
    private Season season;

    @BeforeEach
    void setUp() {
        setupPage();
        season = seasonService.save(null, "Test Signups " + suffix, 2091, 1, "", false);
        guild(GUILD);
    }

    @AfterEach
    void tearDown() {
        teardownPage();
        guild("");
        tx.executeWithoutResult(status -> {
            jdbc.update("delete from phase_teams where phase_id in (select id from season_phases where season_id = ?)", season.getId());
            signups.deleteAll(signups.findBySeasonId(season.getId()));
            signups.flush();
            seasons.findById(season.getId()).ifPresent(helper::deleteSeasonCascade);
            seasons.flush();
            var own = teams.findAll().stream().filter(team -> team.getName().contains(suffix)).toList();
            own.forEach(team -> files.deleteFolderAfterCommit("teams/" + team.getId()));
            teams.deleteAll(own.stream().filter(Team::isSubTeam).toList());
            teams.flush();
            teams.deleteAll(own.stream().filter(team -> !team.isSubTeam()).toList());
        });
    }

    @Test
    void givenKnownTeamAndItsSubTeam_whenApprovingAsTheSubTeam_thenTheOwnerChoosesLinksAndSeesTheDecision() {
        // given
        page.setViewportSize(1440, 1000);
        var parent = helper.createTeam("Test Racing " + suffix, "R" + suffix);
        var sub = helper.createSubTeam("Test Racing One " + suffix, "R" + suffix, parent);
        var id = signup("Test Racing " + suffix, "R" + suffix, 1);

        // when
        page.navigate(url("/admin/teams"));
        assertThat(page.getByTestId("open-signups")).hasText(decisions.openCount() + " open");
        page.locator("#sidebar a[href='/admin/signups']").click();
        page.getByLabel("Season", new Page.GetByLabelOptions().setExact(true)).selectOption(season.getId().toString());
        button("Show").click();
        page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("Test Racing " + suffix)).click();

        // then
        var choice = page.locator("#teamChoice");
        assertThat(choice).hasValue("");
        assertThat(page.locator("#parentTeamId")).isHidden();
        assertThat(page.locator("#useLogo")).isHidden();

        // when
        choice.selectOption("new");
        assertThat(page.locator("#parentTeamId")).isVisible();
        choice.selectOption(sub.getId().toString());
        assertThat(page.locator("#parentTeamId")).isHidden();
        page.getByLabel("Known team: use this logo for this season").check();
        button("Approve").click();

        // then
        assertThat(page.locator("#people-error")).hasText("Enter the Discord user ID of at least one person, or clear the Discord names.");
        assertThat(choice).hasValue(sub.getId().toString());
        assertThat(page.locator("#useLogo")).isChecked();

        // when
        page.getByLabel("Discord user ID of person 1", new Page.GetByLabelOptions().setExact(true)).fill(USER_ID);
        button("Approve").click();

        // then
        assertThat(page.getByText("Approved: R" + suffix)).isVisible();
        assertThat(page.locator(".signup-facts")).containsText("Test Racing One " + suffix);
        assertThat(signups.findById(id).orElseThrow().getStatus()).isEqualTo(SignupStatus.APPROVED);
        assertThat(seasonTeams.findBySeasonIdAndTeamId(season.getId(), sub.getId()).map(SeasonTeam::getLogoUrl)).isPresent();
        page.screenshot(shot("approved-1440.png"));
    }

    @Test
    void givenOpenSignup_whenRejectingReopeningAndDeleting_thenOnlyAConfirmedDeletionRemovesIt() {
        // given
        page.setViewportSize(1440, 1000);
        var id = signup("Test Late " + suffix, "L" + suffix, 1);
        page.navigate(url("/admin/signups/" + id));

        // when
        assertThat(button("Reject")).hasAccessibleDescription("Reject saves only the reason, not your corrections above.");
        page.getByLabel("Internal reason for a rejection").fill("Too late");
        button("Reject").click();

        // then
        assertThat(page.getByText("Signup rejected")).isVisible();
        assertThat(page.locator(".signup-reason")).hasText("Too late");

        // when
        button("Reopen").click();

        // then
        assertThat(page.getByText("Signup reopened")).isVisible();
        button("Reject").click();

        // when
        page.onceDialog(Dialog::dismiss);
        button("Delete").click();

        // then
        assertThat(signups.existsById(id)).isTrue();

        // when
        page.onceDialog(Dialog::accept);
        button("Delete").click();

        // then
        assertThat(page.getByText("Signup deleted")).isVisible();
        assertThat(signups.existsById(id)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenSeveralOpenSignups_whenRejectingAllAfterAConfirmation_thenOnlyTheOneThatCameLaterStaysOpen(int width) {
        // given
        page.setViewportSize(width, 900);
        signup("Test Flood A " + suffix, "A" + suffix, 1);
        signup("Test Flood B " + suffix, "B" + suffix, 1);
        page.navigate(url("/admin/signups?seasonId=" + season.getId()));
        page.screenshot(new Page.ScreenshotOptions().setPath(SCREENSHOTS.resolve("reject-open-" + width + ".png")).setFullPage(true));
        assertThat(page.evaluate("document.documentElement.scrollWidth <= innerWidth")).as("no horizontal scrolling").isEqualTo(true);
        var late = signup("Test Late " + suffix, "L" + suffix, 1);

        // when
        page.onceDialog(Dialog::dismiss);
        button("Reject all open (2)").click();

        // then
        assertThat(signups.countByStatus(SignupStatus.OPEN)).isEqualTo(3);

        // when
        page.getByLabel("Internal reason").fill("Flood");
        page.onceDialog(Dialog::accept);
        button("Reject all open (2)").click();

        // then
        assertThat(page.getByText("Rejected 2 signups")).isVisible();
        assertThat(signups.findBySeasonIdAndStatus(season.getId(), SignupStatus.OPEN)).extracting(TeamSignup::getId).containsExactly(late);
    }

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenSeveralRejectedSignups_whenDeletingAllAfterAConfirmation_thenOnlyTheOneRejectedLaterStays(int width) {
        // given
        page.setViewportSize(width, 900);
        decisions.reject(signup("Test Flood A " + suffix, "A" + suffix, 1), null);
        decisions.reject(signup("Test Flood B " + suffix, "B" + suffix, 1), null);
        page.navigate(url("/admin/signups?seasonId=" + season.getId()));
        page.screenshot(new Page.ScreenshotOptions().setPath(SCREENSHOTS.resolve("delete-rejected-" + width + ".png")).setFullPage(true));
        assertThat(page.evaluate("document.documentElement.scrollWidth <= innerWidth")).as("no horizontal scrolling").isEqualTo(true);
        var late = signup("Test Late " + suffix, "L" + suffix, 1);
        decisions.reject(late, null);
        var questions = new ArrayList<String>();

        // when
        page.onceDialog(dialog -> {
            questions.add(dialog.message());
            dialog.dismiss();
        });
        button("Delete all rejected (2)").click();

        // then
        assertThat(questions).containsExactly("Delete 2 rejected signups with their people and logos? This cannot be undone.");
        assertThat(signups.countBySeasonIdAndStatus(season.getId(), SignupStatus.REJECTED)).isEqualTo(3);

        // when
        page.onceDialog(Dialog::accept);
        button("Delete all rejected (2)").click();

        // then
        assertThat(page.getByText("Deleted 2 signups")).isVisible();
        assertThat(signups.findBySeasonId(season.getId())).extracting(TeamSignup::getId).containsExactly(late);
    }

    @Test
    void givenTeamDialogOpenedBeforeAnApproval_whenSavingAColor_thenThePeopleOfTheSignupStay() {
        // given
        page.setViewportSize(1440, 1000);
        var known = helper.createTeam("Test Stale " + suffix, "S" + suffix);
        seasonService.addTeamToSeason(season.getId(), known.getId());
        var placeId = seasonTeams.findBySeasonIdAndTeamId(season.getId(), known.getId()).orElseThrow().getId();
        openTeamDialog(placeId);
        approve(signup("Test Stale " + suffix, "S" + suffix, 1), known.getId());

        // when
        page.locator("#modalPrimary").fill("#123456");
        saveTeamDialog();

        // then
        assertThat(page.getByText("Updated: S" + suffix)).isVisible();
        assertThat(seasonTeams.findById(placeId).orElseThrow().getPrimaryColor()).isEqualTo("#123456");
        assertThat(peopleCount(placeId)).isEqualTo(2);

        // when
        openTeamDialog(placeId);
        var second = signup("Test Stale " + suffix, "S" + suffix, 1);
        tx.executeWithoutResult(status -> signups.findById(second).orElseThrow().getPeople().getLast().setName("Test Late Steward"));
        approve(second, known.getId());
        page.getByLabel("Name of person 1", new Page.GetByLabelOptions().setExact(true)).fill("Test Typed");
        saveTeamDialog();

        // then
        assertThat(page.getByText("Team not updated. The people of this team changed after the page was opened.")).isVisible();
        page.screenshot(new Page.ScreenshotOptions().setPath(SCREENSHOTS.resolve("people-stale-1440.png")));
        assertThat(peopleCount(placeId)).isEqualTo(3);
    }

    private void openTeamDialog(UUID placeId) {
        page.navigate(url("/admin/seasons/" + season.getId()));
        page.locator("#season-setup > summary").click();
        page.locator(".season-team-edit[data-id='" + placeId + "']").click();
        assertThat(page.locator("#seasonTeamModal")).isVisible();
    }

    private void saveTeamDialog() {
        page.locator("#seasonTeamModal").getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName("Save")).click();
    }

    private void approve(UUID id, UUID teamId) {
        var form = tx.execute(status -> SignupReviewForm.of(signups.findById(id).orElseThrow(), List.of()));
        form.setTeamChoice(teamId.toString());
        form.getPeople().getFirst().setDiscordUserId(USER_ID);
        decisions.approve(id, form);
    }

    private int peopleCount(UUID placeId) {
        return tx.execute(status -> seasonTeams.findById(placeId).orElseThrow().getPeople().size());
    }

    @Test
    void givenLinkedSignup_whenPressingEnterInATextField_thenNothingIsDecided() {
        // given
        page.setViewportSize(1440, 1000);
        var id = signup("Test Enter " + suffix, "E" + suffix, 1);
        page.navigate(url("/admin/signups/" + id));
        var userId = page.getByLabel("Discord user ID of person 1", new Page.GetByLabelOptions().setExact(true));
        userId.fill(USER_ID);

        // when
        userId.press("Enter");
        page.locator("#name").press("Enter");
        page.reload();

        // then
        assertThat(page.locator("#teamChoice")).isVisible();
        assertThat(signups.findById(id).orElseThrow().getStatus()).isEqualTo(SignupStatus.OPEN);
    }

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenViewport_whenMovingThroughTheForm_thenTheDecisionNeverCoversTheFocusedField(int width) {
        // given
        page.setViewportSize(width, 844);
        var id = signup("Test Focus " + suffix, "F" + suffix, 4);
        page.navigate(url("/admin/signups/" + id));
        fits();
        page.locator("#teamChoice").focus();

        // when / then
        int fields = 0;
        while (!(Boolean) page.evaluate("() => document.querySelector('.entity-editor-actions').contains(document.activeElement)")) {
            assertThat((Boolean) page.evaluate("() => { const a = document.activeElement.getBoundingClientRect(),"
                    + "b = document.querySelector('.entity-editor-actions').getBoundingClientRect(); return a.bottom <= b.top || a.top >= b.bottom; }"))
                    .as("field %s is not covered", fields).isTrue();
            assertThat(page.locator(":focus")).isInViewport();
            if (++fields == 12) page.screenshot(new Page.ScreenshotOptions().setPath(SCREENSHOTS.resolve("focus-" + width + ".png")));
            page.keyboard().press("Tab");
        }
        assertThat(fields).as("fields before the decision").isGreaterThan(25);
        assertThat(button("Approve")).isInViewport();
        page.screenshot(new Page.ScreenshotOptions().setPath(SCREENSHOTS.resolve("decision-" + width + ".png")));
    }

    @Test
    void givenTwoHundredPeople_whenApproving_thenAllOfThemArrive() {
        // given
        page.setViewportSize(1440, 1000);
        var id = signup("Test Crowd " + suffix, "C" + suffix, 199);
        page.navigate(url("/admin/signups/" + id));

        // then
        assertThat(page.getByLabel("Find person 200 on Discord")).isVisible();
        assertThat((Integer) page.evaluate("() => [...new FormData(document.querySelector('.signup-review form'))].length"))
                .as("Tomcat takes at most 1000 parameters").isLessThan(900);
        assertThat(wm.getAllServeEvents()).as("nothing is searched by itself").isEmpty();

        // when
        page.getByLabel("Discord user ID of person 200", new Page.GetByLabelOptions().setExact(true)).fill(USER_ID);
        button("Approve").click();

        // then
        assertThat(page.getByText("Approved: C" + suffix)).isVisible();
        assertThat(jdbc.queryForObject("select count(*) from season_team_people p join season_teams t on p.season_team_id = t.id where t.season_id = ?",
                Integer.class, season.getId())).isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenMembersOnDiscord_whenSearchingAndChoosingOne_thenTheUserIdIsFilledIn(int width) {
        // given
        page.setViewportSize(width, 1000);
        var id = signup("Test Search " + suffix, "S" + suffix, 1);
        members("test.manager", okJson("""
                [{"nick":"Test Manager","user":{"id":"%s","username":"test.manager","global_name":"Test Global"}},
                 {"nick":null,"user":{"id":"300000000000000002","username":"test.manager.with.a.long.name32","global_name":"<b>Test Manager With 32 Characters</b>"}}]
                """.formatted(USER_ID)));
        members("test+other", okJson("[]"));
        members("test.broken", aResponse().withStatus(500));
        page.navigate(url("/admin/signups/" + id));
        var first = page.locator(".signup-person").first();
        var search = first.getByLabel("Find person 1 on Discord");
        var hits = first.locator("[data-member-hits] button");
        var status = first.getByRole(AriaRole.STATUS);

        // then
        assertThat(search).hasValue("test.manager");
        assertThat(page.locator("[data-member-search] [name]")).hasCount(0);

        // when
        search.press("Enter");

        // then
        assertThat(hits).hasText(new String[] {"Test Manager (test.manager)", "<b>Test Manager With 32 Characters</b> (test.manager.with.a.long.name32)"});
        assertThat(status).hasText("2 members found. Choose one.");
        assertThat((Boolean) page.evaluate("() => { const [first, second] = [...document.querySelectorAll('.signup-search > button')].map(b => b.offsetWidth); return first === second; }"))
                .as("long names do not stretch the search button").isTrue();
        fits();
        page.screenshot(shot("search-hits-" + width + ".png"));

        // when
        hits.first().click();

        // then
        var userId = page.getByLabel("Discord user ID of person 1", new Page.GetByLabelOptions().setExact(true));
        assertThat(userId).hasValue(USER_ID);
        assertThat(userId).isFocused();
        assertThat(hits).hasCount(0);
        assertThat(status).hasText("Linked with Test Manager (test.manager).");

        // when
        search.fill("test+other");
        first.getByRole(AriaRole.BUTTON).click();

        // then
        assertThat(status).hasText("No member's username or nickname starts with this text.");
        assertThat(userId).hasValue(USER_ID);

        // when
        search.fill("test.broken");
        first.getByRole(AriaRole.BUTTON).click();

        // then
        assertThat(status).hasText("Discord connection problem — retry. You can enter the user ID instead.");
        fits();
        page.screenshot(shot("search-failed-" + width + ".png"));
        page.route("**/admin/signups/members*", route -> route.abort());
        first.getByRole(AriaRole.BUTTON).click();
        assertThat(status).hasText("The search failed. You can enter the user ID instead.");
        button("Approve").click();
        assertThat(page.getByText("Approved: S" + suffix)).isVisible();
    }

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenSignupFromElsewhere_whenEnteringIt_thenARefusalKeepsEverythingAndItReachesItsReview(int width) {
        // given
        teardownPage();
        setupPage(new Browser.NewContextOptions().setTimezoneId("Europe/Berlin").setViewportSize(width, 1000));
        signup("Test Known " + suffix, "K" + suffix, 1);
        members("test", okJson("[{\"nick\":\"Test Nick\",\"user\":{\"id\":\"" + USER_ID + "\",\"username\":\"test.user\"}}]"));
        page.navigate(url("/admin/signups?seasonId=" + season.getId()));
        page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("Add signup")).click();
        fits();
        page.screenshot(entryShot("empty-" + width + ".png"));

        // when
        field("Name").fill("Test Entered " + suffix);
        field("Short name").fill("K" + suffix);
        field("Signed up on").fill("2026-11-03T18:45");
        page.locator("#primaryColor").fill("#1144aa");
        field("Logo").setInputFiles(new FilePayload("empty.png", "image/png", new byte[0]));
        assertThat(page.locator("#logo-error")).hasText("The logo file is empty.");
        field("Logo").setInputFiles(new FilePayload("large.png", "image/png", new byte[2 * 1024 * 1024 + 1]));
        assertThat(page.locator("#logo-error")).hasText("The logo is larger than 2 MB.");
        assertThat(page.locator("#logo")).hasValue("");
        field("Logo").setInputFiles(LOGO);
        assertThat(page.locator("#logo-error")).isEmpty();
        field("Name of person 1").fill("Test Manager");
        button("Remove person 2").click();
        assertThat(page.locator(".signup-person")).hasCount(2);
        field("Name of person 2").fill("Test Caster");
        button("Add person").click();
        assertThat(field("Role of person 3")).isFocused();
        field("Role of person 3").selectOption("MANAGER");
        field("Name of person 3").fill("Test Second");
        field("Find person 3 on Discord").fill("test");
        button("Search person 3").click();
        button("Test Nick (test.user)").click();
        assertThat(field("Discord user ID of person 3")).hasValue(USER_ID);
        assertThat(field("Discord user ID of person 2")).hasValue("");
        button("Add signup").click();

        // then
        assertThat(page.locator("#shortName-error")).hasText("A team with this short name has already signed up.");
        assertThat(field("Signed up on")).hasValue("2026-11-03T18:45");
        assertThat(field("Name of person 3")).hasValue("Test Second");
        assertThat(field("Role of person 2")).hasValue("BROADCASTER");
        assertThat(page.getByAltText("Chosen logo")).isVisible();
        fits();
        page.screenshot(entryShot("refused-" + width + ".png"));

        // when
        field("Short name").fill("E" + suffix);
        assertThat((Boolean) button("Add signup").evaluate("button => { button.click(); return button.disabled; }"))
                .as("a second click sends nothing while the first request runs").isTrue();

        // then
        assertThat(page.getByText("Signup added: E" + suffix)).isVisible();
        assertThat(page.locator(".logo-preview")).isVisible();
        assertThat(field("Name of person 3")).hasValue("Test Second");
        assertThat(page.locator(".toolbar [data-utc-time]")).hasText("03.11.2026 18:45");
        assertThat(field("Discord user ID of person 3")).hasValue(USER_ID);
        page.screenshot(entryShot("review-" + width + ".png"));
        assertThat(signups.findBySeasonId(season.getId())).hasSize(2).filteredOn(signup -> signup.getShortName().equals("E" + suffix))
                .extracting(TeamSignup::getSubmittedAt).as("18:45 in Berlin").containsExactly(Instant.parse("2026-11-03T17:45:00Z"));
    }

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenRefusedLogo_whenSaving_thenNothingIsStoredUntilTheFileIsRemoved(int width) {
        // given
        page.setViewportSize(width, 1000);
        page.navigate(url("/admin/signups/new?seasonId=" + season.getId()));
        field("Name").fill("Test Entered " + suffix);
        field("Short name").fill("E" + suffix);
        field("Logo").setInputFiles(new FilePayload("large.png", "image/png", new byte[2 * 1024 * 1024 + 1]));
        fits();

        // when
        button("Add signup").click();

        // then
        assertThat(field("Logo")).isFocused();
        assertThat(button("Add signup")).isEnabled();
        assertThat(page.getByAltText("Chosen logo")).isHidden();
        page.screenshot(entryShot("logo-refused-" + width + ".png"));
        assertThat(signups.findBySeasonId(season.getId())).isEmpty();

        // when
        button("Remove logo").click();
        assertThat(page.locator("#logo-error")).isEmpty();
        assertThat((String) button("Add signup").evaluate("button => { button.click(); return button.disabled ? document.getElementById('entry-status')?.textContent : 'not locked'; }"))
                .as("the reason for the locked button").isEqualTo("Saving…");

        // then
        assertThat(page.getByText("Signup added: E" + suffix)).isVisible();
        assertThat(signups.findBySeasonId(season.getId())).hasSize(1);
    }

    private Locator field(String label) {
        return page.getByLabel(label, new Page.GetByLabelOptions().setExact(true));
    }

    private static Page.ScreenshotOptions entryShot(String file) {
        return new Page.ScreenshotOptions().setPath(Path.of(".screenshots/add-signup").resolve(file)).setFullPage(true);
    }

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenViewport_whenOpeningBothPages_thenNothingIsCutOff(int width) {
        // given
        page.setViewportSize(width, 1000);
        helper.createTeam("Test Known " + suffix, "W" + suffix);
        var id = signup("Test Community League Racing Team Number One " + suffix, "W" + suffix, 2);
        decisions.reject(signup("Test Rejected " + suffix, "J" + suffix, 1), "Too late");

        // when / then
        page.navigate(url("/admin/signups?seasonId=" + season.getId()));
        fits();
        page.screenshot(shot("signups-" + width + ".png"));
        page.navigate(url("/admin/signups/" + id));
        page.locator("#teamChoice").selectOption("new");
        fits();
        assertThat((Boolean) page.locator(".logo-preview").evaluate("image => image.decode().then(() => image.naturalWidth > 0)")).as("the logo is shown").isTrue();
        page.screenshot(shot("review-" + width + ".png"));
        page.getByLabel("Name of person 1", new Page.GetByLabelOptions().setExact(true)).fill("---");
        page.locator("#name").evaluate("field => field.form.noValidate = true");
        button("Approve").click();
        assertThat(page.getByText("Name of person 1 must contain a letter or a digit.")).isVisible();
        fits();
        page.screenshot(shot("refused-" + width + ".png"));
    }

    private void fits() {
        page.waitForFunction("innerWidth >= 768 || document.querySelector('.sidebar').getBoundingClientRect().right <= 0");
        assertThat((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= document.documentElement.clientWidth")).as("no sideways scrolling").isTrue();
        assertThat((Boolean) page.evaluate("() => [...document.querySelectorAll('.main-content :is(input:not([type=hidden]), select, textarea, button)')].filter(control => control.offsetParent)"
                + ".every(control => { const box = control.getBoundingClientRect(); return box.width > 0 && box.left >= 0 && box.right <= document.documentElement.clientWidth; })"))
                .as("controls inside the page").isTrue();
    }

    private static void members(String query, com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder answer) {
        wm.stubFor(get(urlPathEqualTo("/api/v10/guilds/" + GUILD + "/members/search"))
                .withQueryParam("query", equalTo(query)).withQueryParam("limit", equalTo("20")).willReturn(answer));
    }

    private void guild(String id) {
        tx.executeWithoutResult(status -> discordConfigs.getOrInitialize().setGuildId(id));
    }

    private Locator button(String name) { return page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName(name).setExact(true)); }

    private static Page.ScreenshotOptions shot(String file) {
        return new Page.ScreenshotOptions().setPath(SCREENSHOTS.resolve(file)).setFullPage(true);
    }

    private static byte[] logo() throws IOException {
        try (var image = TeamSignupsE2ETest.class.getResourceAsStream("/static/admin/img/ctc-logo-white.png")) {
            return Objects.requireNonNull(image).readAllBytes();
        }
    }

    private UUID signup(String name, String shortName, int stewards) {
        return tx.execute(status -> {
            var signup = new TeamSignup();
            signup.setSeason(seasons.findById(season.getId()).orElseThrow());
            signup.setName(name);
            signup.setShortName(shortName);
            signup.setPrimaryColor("#1144aa");
            signup.setSubmittedAt(Instant.now());
            signup.addPerson(TeamRole.MANAGER, "Test Manager", "test.manager");
            for (int i = 0; i < stewards; i++) signup.addPerson(TeamRole.STEWARD, "Test Steward", null);
            var saved = signups.saveAndFlush(signup);
            try {
                saved.setLogoUrl(files.storeBytes("signups", saved.getId(), "logo.png", logo()));
            } catch (IOException failure) {
                throw new IllegalStateException(failure);
            }
            return saved.getId();
        });
    }
}
