package org.ctc.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.AriaRole;
import com.microsoft.playwright.options.FilePayload;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import org.ctc.TestHelper;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.SignupWindow;
import org.ctc.domain.model.TeamRole;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamSignupRepository;
import org.ctc.domain.service.FileStorageService;
import org.ctc.domain.service.ImageContent;
import org.ctc.domain.service.SeasonManagementService;
import org.ctc.sitegen.publication.SitePublicationService;
import org.ctc.testsupport.SignupWebsite;
import org.ctc.testsupport.SitegenTestDir;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.thymeleaf.TemplateEngine;

/** The generated page on an origin of its own against the real requests, as on the published website. */
@Tag("e2e")
@TestPropertySource(properties = "ctc.signup.max-per-hour=200")
class SignupPageE2ETest extends PlaywrightConfig {

    private static final Path SCREENSHOTS = Path.of(".screenshots/signups");
    private static final SignupWebsite WEBSITE = new SignupWebsite();
    private static final Path SNAPSHOTS = SitegenTestDir.create("signup-snapshots");
    private static final String UNAVAILABLE = "Signups are currently unavailable. Please try again later.";
    private static final String BERLIN = "Europe/Berlin";

    @Autowired TemplateEngine templates;
    @Autowired SitePublicationService publication;
    @Autowired SeasonManagementService seasonService;
    @Autowired SeasonRepository seasons;
    @Autowired TeamSignupRepository signups;
    @Autowired FileStorageService files;
    @Autowired TransactionTemplate tx;
    @Autowired TestHelper helper;
    private final String suffix = UUID.randomUUID().toString().substring(0, 5);
    private final List<String> scriptErrors = new ArrayList<>();
    private final List<String> console = new ArrayList<>();
    private Season season;

    @DynamicPropertySource
    static void origin(DynamicPropertyRegistry registry) {
        registry.add("ctc.site.public-base-url", WEBSITE::address);
        registry.add("ctc.site.publication.directory", SNAPSHOTS::toString);
    }

    @BeforeEach
    void setUp() throws IOException {
        WEBSITE.generate(templates, port);
        season = seasonService.save(null, "Test Signup Form " + suffix, 2094, 1, "", false);
        open(true, null);
        Files.createDirectories(SCREENSHOTS);
        browserOf(1440);
    }

    @AfterEach
    void tearDown() {
        teardownPage();
        tx.executeWithoutResult(status -> {
            signups.deleteAll(signups.findBySeasonId(season.getId()));
            signups.flush();
            seasons.findById(season.getId()).ifPresent(helper::deleteSeasonCascade);
        });
        assertThat(scriptErrors).as("script errors").isEmpty();
        assertThat(console).as("names of people in the console").noneMatch(line -> line.contains("Test Person"));
    }

    @AfterAll
    static void stopWebsite() {
        WEBSITE.stop();
    }

    // ---- states

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenOpenSeasonWithAClosingTime_whenOpeningThePage_thenItNamesTheSeasonAndTheTimeOfTheVisitor(int width) {
        // given
        open(true, Instant.parse("2094-01-31T20:00:00Z"));
        browserOf(width);

        // when
        visit();

        // then
        assertThat(page.locator("h1")).hasText("Team signup " + season.title());
        assertThat(page.locator("#signup-closes")).containsText("Open until");
        assertThat(page.locator("#signup-closes time")).hasAttribute("datetime", "2094-01-31T20:00:00Z");
        assertThat(page.locator("#signup-closes")).containsText("21:00");
        assertThat(page.locator("#signup-closes")).containsText(BERLIN);
        assertThat(page.locator("#signup-state")).hasText("Signups are open.");
        assertThat(page.locator("#signup-form")).isVisible();
        assertThat(page.locator("#signup-form")).containsText("Only the league's administration sees the names. They are never published.");
        assertNoSidewaysScrolling();
        screenshot("form-open", width);
    }

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenOpenSeasonWithARulebook_whenOpeningThePage_thenItIsLinkedAboveTheForm(int width) {
        // given
        tx.executeWithoutResult(status -> seasons.findById(season.getId()).orElseThrow().setRulebookUrl("https://docs.example.test/rules"));
        browserOf(width);

        // when
        visit();

        // then
        var link = page.locator("#signup-rulebook a");
        assertThat(link).isVisible();
        assertThat(link).hasAttribute("href", "https://docs.example.test/rules");
        assertThat(link).hasAttribute("target", "_blank");
        assertThat(link).hasAttribute("rel", "noopener noreferrer");
        assertThat(page.locator("#signup-rulebook")).hasText("Read the " + season.title() + " rulebook (opens in a new tab) before you sign up.");
        assertNoSidewaysScrolling();
        screenshot("form-rulebook", width);
    }

    @Test
    void givenOpenSeasonWithoutARulebook_whenOpeningThePage_thenNoneIsMentioned() {
        // when
        visit();

        // then
        assertThat(page.locator("#signup-form")).isVisible();
        assertThat(page.locator("#signup-rulebook")).isHidden();
    }

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenClosedSignups_whenOpeningThePage_thenItSaysSoWithoutAForm(int width) {
        // given
        open(false, null);
        browserOf(width);

        // when
        visit();

        // then
        assertThat(page.locator("#signup-state")).containsText("Signups are closed.");
        assertThat(page.locator("#signup-state")).hasAttribute("role", "status");
        assertThat(page.locator("#signup-form")).isHidden();
        assertThat(page.locator("#signup-reload")).isHidden();
        assertThat(page.locator("h1")).hasText("Team signup");
        assertNoSidewaysScrolling();
        screenshot("form-closed", width);
    }

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenApplicationThatDoesNotAnswer_whenTryingAgainLater_thenTheFormAppears(int width) {
        // given
        browserOf(width);
        page.route("**/signup/state", Route::abort);

        // when
        visit();

        // then
        assertThat(page.locator("#signup-state")).containsText(UNAVAILABLE);
        assertThat(page.locator("#signup-form")).isHidden();
        assertNoSidewaysScrolling();
        screenshot("form-unavailable", width);

        // when
        page.unroute("**/signup/state");
        page.locator("#signup-reload").focus();
        page.keyboard().press("Enter");

        // then
        assertThat(page.locator("#signup-form")).isVisible();
        assertThat(page.locator("#signup-reload")).isHidden();
        assertThat(page.locator("h1")).isFocused();
    }

    @Test
    void givenAnswerThatIsStillMissing_whenOpeningThePage_thenWhatFollowsTheFormWaitsForIt() {
        // given
        var held = new java.util.ArrayList<Route>();
        page.route("**/signup/state", held::add);

        // when
        visit();

        // then
        assertThat(page.locator(".share-bar")).isHidden();
        assertThat(page.locator(".footer")).isHidden();

        // when
        page.waitForCondition(() -> !held.isEmpty());
        held.getFirst().abort();

        // then
        assertThat(page.locator(".signup")).hasClass(Pattern.compile("is-ready"));
        assertThat(page.locator(".share-bar")).isVisible();
        assertThat(page.locator(".footer")).isVisible();
    }

    @Test
    void givenStateThatIsNoneOrTakesTooLong_whenOpeningThePage_thenSignupsAreUnavailable() {
        // given
        page.route("**/signup/state", route -> route.fulfill(new Route.FulfillOptions().setStatus(200).setBody("<html>Wrong server</html>")));

        // when
        visit();

        // then
        assertThat(page.locator("#signup-state")).containsText(UNAVAILABLE);

        // given
        page.unroute("**/signup/state");
        page.route("**/signup/state", route -> { });
        page.clock().install();

        // when
        page.reload();
        assertThat(page.locator("#signup-state")).containsText("Checking");
        page.clock().runFor(20_000);

        // then
        assertThat(page.locator("#signup-state")).containsText(UNAVAILABLE);
    }

    @Test
    void givenPageOnAForeignOrigin_whenItAsksTheApplication_thenItGetsNoAnswerItCanRead() {
        // when
        page.navigate(WEBSITE.origin("127.0.0.1") + "/ctc/signup.html");

        // then
        assertThat(page.locator("#signup-state")).containsText(UNAVAILABLE);
        assertThat(console).as("the browser asked and was not allowed to read").anyMatch(line -> line.contains("/signup/state") && line.contains("blocked by CORS policy"));
        assertThat(page.request().get(url("/signup/state")).status()).as("the application answers").isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenOpenSeason_whenPreviewingTheWebsiteInTheAdmin_thenTheFormShowsAndCannotBeSent(int width) throws IOException {
        // given
        open(true, Instant.parse("2094-01-31T20:00:00Z"));
        tx.executeWithoutResult(status -> seasons.findById(season.getId()).orElseThrow().setRulebookUrl("https://docs.example.test/rules"));
        browserOf(width);

        // when
        preview();

        // then
        assertThat(page.locator("h1")).hasText("Team signup " + season.title());
        assertThat(page.locator("#signup-closes time")).hasAttribute("datetime", "2094-01-31T20:00:00Z");
        assertThat(page.locator("#signup-rulebook a")).hasAttribute("href", "https://docs.example.test/rules");
        assertThat(page.locator("#signup-form")).isVisible();
        assertThat(page.locator("#signup-progress")).hasText("This is a preview. Signups can only be sent on the published website.");
        assertThat(button("Sign up")).isDisabled();
        assertThat(page.evaluate("document.fonts.ready.then(fonts => [...fonts].map(font => font.status).join())")).as("fonts the preview embeds").isEqualTo("loaded");
        assertNoSidewaysScrolling();
        screenshot("form-preview", width);

        // when
        fill("Test Preview " + suffix, "P" + suffix);
        page.locator("#team-name").press("Enter");

        // then
        assertThat(page.locator("#signup-done")).isHidden();
        assertThat(console).as("no request leaves the preview").noneMatch(line -> line.contains("/signup"));
        assertThat(signups.findBySeasonId(season.getId())).isEmpty();
    }

    @Test
    void givenClosedSignups_whenPreviewingTheWebsiteInTheAdmin_thenItSaysSo() throws IOException {
        // given
        open(false, null);

        // when
        preview();

        // then
        assertThat(page.locator("#signup-state")).containsText("Signups are closed.");
        assertThat(page.locator("#signup-form")).isHidden();
    }

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenNoJavaScript_whenOpeningThePage_thenItSaysThatTheFormNeedsIt(int width) {
        try (var plain = browser.newContext(new Browser.NewContextOptions().setJavaScriptEnabled(false).setViewportSize(width, 900))) {
            // when
            var plainPage = plain.newPage();
            plainPage.navigate(WEBSITE.page());

            // then
            assertThat(plainPage.locator("noscript p")).isVisible();
            assertThat(plainPage.locator("noscript p")).hasText("This form needs JavaScript.");
            assertThat(plainPage.locator("#signup-form")).isHidden();
            plainPage.screenshot(new Page.ScreenshotOptions().setPath(SCREENSHOTS.resolve("form-no-javascript-" + width + ".png")).setFullPage(true));
        }
    }

    // ---- a complete signup

    @Test
    void givenNoDiscordNames_whenSigningUp_thenTheTeamIsAccepted() {
        // given
        visit();
        fill("Test Quiet " + suffix, "Q" + suffix);
        person("MANAGER", 0, "Test Person One", "");
        person("STEWARD", 0, "Test Person Two", "");
        assertThat(page.locator("#signup-discord-hint")).containsText("The Discord name is optional.");

        // when
        button("Sign up").click();

        // then
        assertThat(page.locator("#signup-done")).containsText("Test Quiet " + suffix);
    }

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenCompleteForm_whenSigningUp_thenExactlyTheEnteredValuesAreStoredAndConfirmed(int width) throws Exception {
        // given
        browserOf(width);
        visit();
        fill("Test Form Racing " + suffix, "F" + suffix);
        page.locator("#primary-color-picker").fill("#1144aa");
        page.locator("#accent-color").fill("FFDD00");
        page.locator("#team-logo").setInputFiles(new FilePayload("Test Person logo.avif", "image/avif", TestImages.fixture("avif/libaom-10bit-422.avif")));
        button("Add team manager").click();
        assertThat(people("MANAGER").nth(1).getByLabel("Name", exactly())).isFocused();
        person("MANAGER", 1, "Test Person Three", "");
        button("Add broadcaster").click();
        person("BROADCASTER", 1, "Test Person Four", "test.four");

        // then
        assertThat(page.locator("#signup-preview img")).isVisible();
        assertThat(page.locator("#signup-preview")).containsText("Test Form Racing " + suffix);
        assertThat(page.locator("#signup-preview li")).hasText(new String[]{"Primary #1144aa", "Accent #ffdd00"});
        assertNoSidewaysScrolling();
        screenshot("form-filled", width);

        // when
        button("Sign up").click();

        // then
        var done = page.locator("#signup-done");
        assertThat(done).containsText("Test Form Racing " + suffix);
        assertThat(done).containsText(season.title());
        assertThat(done.locator("h2")).isFocused();
        assertThat(page.locator("#signup-form")).isHidden();
        assertNoSidewaysScrolling();
        screenshot("form-success", width);
        var stored = stored();
        assertThat(stored.getName()).isEqualTo("Test Form Racing " + suffix);
        assertThat(stored.getShortName()).isEqualTo("F" + suffix);
        assertThat(stored.getPrimaryColor()).isEqualTo("#1144aa");
        assertThat(stored.getSecondaryColor()).as("a color nobody chose").isNull();
        assertThat(stored.getAccentColor()).isEqualToIgnoringCase("#ffdd00");
        assertThat(ImageContent.detect(Files.readAllBytes(files.resolve(stored.getLogoUrl())))).isEqualTo(ImageContent.Format.PNG);
        assertThat(stored.getPeople()).extracting(person -> person.getRole() + "/" + person.getName() + "/" + person.getDiscordName()).containsExactly(
                "MANAGER/Test Person One/test.one", "MANAGER/Test Person Three/null", "STEWARD/Test Person Two/null", "BROADCASTER/Test Person Four/test.four");
        assertNothingIsKept();

        // when
        button("Sign up another team").click();

        // then
        assertThat(page.locator("#team-name")).isFocused();
        assertThat(page.locator("#team-name")).hasValue("");
        assertThat(page.locator("#primary-color")).hasValue("");
        assertThat(page.locator("#signup-preview")).isHidden();
        assertThat(people("MANAGER")).hasCount(1);
        assertThat(people("MANAGER").getByLabel("Name", exactly())).hasValue("");
        assertThat(page.locator("#team-logo")).hasValue("");
    }

    @Test
    void givenKeyboardOnly_whenFillingTheForm_thenEveryControlIsReachableButTheHiddenOneAndEnterSends() {
        // given
        visit();
        assertThat(page.locator("#signup-form")).isVisible();
        page.locator("#team-name").focus();
        page.keyboard().type("Test Keys " + suffix);
        page.keyboard().press("Tab");
        page.keyboard().type("K" + suffix);
        page.evaluate("""
                window.controls = [...document.querySelectorAll('#signup-form :is(input, button, a[href])')]
                    .filter(control => control.checkVisibility() && !control.closest('[aria-hidden]'))""");
        var visited = new ArrayList<Integer>();
        visited.add(1);

        // when
        while (visited.getLast() >= 0 && visited.size() < 60) {
            page.keyboard().press("Tab");
            visited.add((Integer) page.evaluate("window.controls.indexOf(document.activeElement)"));
            String label = (String) page.evaluate("(document.activeElement.closest('[data-role]') || {dataset: {}}).dataset.role + ' ' + document.activeElement.dataset.part");
            if (label.equals("MANAGER name")) page.keyboard().type("Test Person One");
            if (label.equals("MANAGER discordName")) page.keyboard().type("test.one");
            if (label.equals("STEWARD name")) page.keyboard().type("Test Person Two");
        }

        // then
        int controls = (Integer) page.evaluate("window.controls.length");
        assertThat(controls).as("names, colors, logo, invitation, people, add buttons and Sign up").isEqualTo(2 + 6 + 1 + 1 + 6 + 3 + 1);
        assertThat(visited.subList(0, visited.size() - 1)).as("every control in the order of the page, then the rest of the page")
                .isEqualTo(IntStream.range(1, controls).boxed().toList());
        assertThat(page.getByRole(AriaRole.TEXTBOX, new Page.GetByRoleOptions().setName("Leave this field empty"))).hasCount(0);

        // when
        page.locator("#team-name").focus();
        page.keyboard().press("Enter");

        // then
        assertThat(page.locator("#signup-errors")).hasText("");
        assertThat(page.locator("#signup-done")).containsText("Test Keys " + suffix);
        assertThat(stored().getPeople()).hasSize(2);
    }

    @Test
    void givenFilledHiddenField_whenSending_thenNothingIsStored() {
        // given
        visit();
        fill("Test Bot " + suffix, "B" + suffix);
        page.evaluate("document.getElementById('ctcNote').value = 'spam'");

        // when
        button("Sign up").click();

        // then
        assertThat(page.locator("#signup-done")).isVisible();
        assertThat(signups.findBySeasonId(season.getId())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenSlowAnswer_whenClickingTwice_thenTheSignupIsSentOnceAndTheFormWaits(int width) {
        // given
        browserOf(width);
        var held = new ArrayList<Route>();
        page.route("**/signup", held::add);
        visit();
        fill("Test Twice " + suffix, "T" + suffix);

        // when
        button("Sign up").dblclick();
        page.keyboard().press("Enter");

        // then
        assertThat(page.locator("#signup-progress")).hasText("Sending your signup…");
        assertThat(page.locator("#signup-progress")).hasAttribute("role", "status");
        assertThat(page.locator("#signup-submit")).hasAttribute("aria-disabled", "true");
        assertThat(page.locator("#signup-submit")).isFocused();
        assertThat(page.locator("#signup-fields")).hasJSProperty("inert", true);
        screenshot("form-sending", width);
        assertThat(held).hasSize(1);

        // when
        held.getFirst().resume();

        // then
        assertThat(page.locator("#signup-done")).isVisible();
        assertThat(held).hasSize(1);
        assertThat(signups.findBySeasonId(season.getId())).hasSize(1);
    }

    // ---- mistakes

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenEmptyForm_whenSending_thenEveryMistakeIsNamedAndTheFirstFieldHasTheFocus(int width) {
        // given
        browserOf(width);
        var sent = countPosts();
        visit();
        page.locator("#secondary-color").fill("blue");

        // when
        button("Sign up").click();

        // then
        assertThat(page.locator("#team-name")).isFocused();
        var summary = page.locator("#signup-errors");
        assertThat(summary).hasAttribute("role", "alert");
        assertThat(summary.locator("li")).hasText(new String[]{"Team name is required.", "Short name is required.",
                "Enter the color as a hex value such as #ffdd00.", "Enter at least one team manager.", "Enter at least one team steward."});
        assertThat(page.locator("#team-name")).hasAttribute("aria-invalid", "true");
        assertThat(page.locator("#team-name")).hasAccessibleDescription("Team name is required.");
        assertNoSidewaysScrolling();
        screenshot("form-mistakes", width);

        // when
        summary.getByText("Enter at least one team steward.").click();

        // then
        assertThat(people("STEWARD").getByLabel("Name", exactly())).isFocused();
        assertThat(page).hasURL(WEBSITE.page());

        // when
        page.locator("#team-name").fill("Test");

        // then
        assertThat(page.locator("#team-name")).not().hasAttribute("aria-invalid", "true");
        assertThat(summary.locator("li")).hasCount(4);
        assertThat(sent.get()).as("requests").isZero();
    }

    @Test
    void givenPeopleAddedAndRemoved_whenTheServerRefusesOneOfThem_thenTheMessageIsAtThisPerson() {
        // given
        visit();
        fill("Test People " + suffix, "P" + suffix);
        button("Add team manager").click();
        button("Add team manager").click();
        button("Add team manager").click();
        person("MANAGER", 1, "Test Person Gone", "gone");
        person("MANAGER", 3, "???", "");

        // when
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Remove team manager 2")).click();

        // then
        assertThat(people("MANAGER")).hasCount(3);
        assertThat(people("MANAGER").nth(1).getByLabel("Name", exactly())).isFocused();
        assertThat(people("MANAGER").nth(2)).hasAttribute("aria-label", "Team manager 3");

        // when
        button("Sign up").click();

        // then
        var refused = people("MANAGER").nth(2).getByLabel("Name", exactly());
        assertThat(refused).isFocused();
        assertThat(refused).hasAccessibleDescription("Name must contain a letter or a digit.");
        assertThat(refused).hasValue("???");

        // when
        refused.fill("Test Person Three");
        button("Sign up").click();

        // then
        assertThat(page.locator("#signup-done")).isVisible();
        assertThat(stored().getPeople()).extracting(person -> person.getRole() + "/" + person.getName())
                .containsExactly("MANAGER/Test Person One", "MANAGER/Test Person Three", "STEWARD/Test Person Two");
    }

    @Test
    void givenOnlyRowOfARole_whenLookingForItsButtons_thenItCannotBeRemovedAndADiscordNameNeedsAName() {
        // given
        visit();
        assertThat(page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Remove team"))).hasCount(0);
        fill("Test Row " + suffix, "R" + suffix);

        // when
        person("BROADCASTER", 0, "", "test.only");
        button("Sign up").click();

        // then
        assertThat(people("BROADCASTER").getByLabel("Name", exactly())).isFocused();
        assertThat(people("BROADCASTER").getByLabel("Name", exactly())).hasAccessibleDescription("Name is required.");
    }

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenShortNameThatIsTaken_whenSending_thenTheFieldSaysSoAndNothingEnteredIsLost(int width) {
        // given
        browserOf(width);
        visit();
        fill("Test First " + suffix, "D" + suffix);
        button("Sign up").click();
        button("Sign up another team").click();
        fill("Test Second " + suffix, "d" + suffix);
        page.locator("#secondary-color-picker").fill("#224466");
        page.locator("#team-logo").setInputFiles(logo("logo.webp", "image/webp", TestImages.fixture("alpha.webp")));

        // when
        button("Sign up").click();

        // then
        assertThat(page.locator("#team-short-name")).isFocused();
        assertThat(page.locator("#team-short-name")).hasAccessibleDescription(startingWith("A team with this short name has already signed up."));
        assertThat(page.locator("#signup-errors")).not().containsText("earlier attempt");
        assertThat(page.locator("#team-name")).hasValue("Test Second " + suffix);
        assertThat(page.locator("#secondary-color")).hasValue("#224466");
        assertThat(page.locator("#signup-preview img")).isVisible();
        assertThat(people("MANAGER").getByLabel("Discord name")).hasValue("test.one");
        screenshot("form-duplicate", width);
        assertNothingIsKept();

        // when
        page.locator("#team-short-name").fill("E" + suffix);
        button("Sign up").click();

        // then
        assertThat(page.locator("#signup-done")).isVisible();
        assertThat(signups.findBySeasonId(season.getId())).filteredOn(signup -> signup.getLogoUrl() != null).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenSignupsThatCloseWhileThePageIsOpen_whenSending_thenThePageSaysClosedAndKeepsTheInput(int width) {
        // given
        browserOf(width);
        visit();
        fill("Test Late " + suffix, "L" + suffix);
        open(false, null);

        // when
        button("Sign up").click();

        // then
        assertThat(page.locator("#signup-errors")).isFocused();
        assertThat(page.locator("#signup-errors")).containsText("Signups are closed.");
        assertThat(page.locator("#signup-closes")).hasText("Signups are closed.");
        assertThat(page.locator("#signup-state")).hasText("Signups are closed.");
        assertThat(page.locator("#team-name")).hasValue("Test Late " + suffix);
        screenshot("form-closed-meanwhile", width);
    }

    // ---- no answer

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenConnectionThatBreaks_whenSending_thenSignupsAreUnavailableAndTheInputStays(int width) {
        // given
        browserOf(width);
        page.route("**/signup", Route::abort);
        visit();
        fill("Test Broken " + suffix, "X" + suffix);

        // when
        button("Sign up").click();

        // then
        assertThat(page.locator("#signup-errors")).containsText(UNAVAILABLE);
        assertThat(page.locator("#signup-errors")).isFocused();
        assertThat(page.locator("#signup-progress")).hasText("");
        assertInputStays("Test Broken " + suffix);
        screenshot("form-no-answer", width);

        // when
        page.unroute("**/signup");
        button("Sign up").click();

        // then
        assertThat(page.locator("#signup-done")).isVisible();
    }

    @Test
    void givenRefusalWithoutPermissionToReadIt_whenSending_thenSignupsAreUnavailable() {
        // given
        page.route("**/signup/state", route -> route.fulfill(new Route.FulfillOptions().setContentType("application/json")
                .setBody("{\"open\":true,\"season\":\"Test\"}")));
        page.navigate(WEBSITE.origin("127.0.0.1") + "/ctc/signup.html");
        fill("Test Foreign " + suffix, "O" + suffix);

        // when
        button("Sign up").click();

        // then
        assertThat(page.locator("#signup-errors")).containsText(UNAVAILABLE);
        assertInputStays("Test Foreign " + suffix);
        assertThat(signups.findBySeasonId(season.getId())).isEmpty();
    }

    @Test
    void givenAnswerThatNeverComes_whenTheTimeIsUp_thenSignupsAreUnavailable() {
        // given
        page.clock().install();
        page.route("**/signup", route -> { });
        visit();
        fill("Test Silent " + suffix, "N" + suffix);
        button("Sign up").click();
        assertThat(page.locator("#signup-progress")).hasText("Sending your signup…");

        // when
        page.clock().runFor(125_000);

        // then
        assertThat(page.locator("#signup-errors")).containsText(UNAVAILABLE);
        assertInputStays("Test Silent " + suffix);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "429 | {\"message\":\"Too many signups were sent from your connection. Please try again in 12 minutes.\"} | Please try again in 12 minutes.",
            "503 | {\"message\":\"No more signups can be taken at the moment. Please try again later.\"} | No more signups can be taken at the moment.",
            "503 | Service Unavailable | Signups are currently unavailable. Please try again later.",
            "502 | <html>Bad gateway</html> | Signups are currently unavailable. Please try again later.",
            "411 | {\"message\":\"The length of the signup is missing.\"} | The length of the signup is missing.",
            "413 | {\"message\":\"The signup is larger than 3 MB.\"} | The signup is larger than 3 MB.",
            "413 | Content Too Large | Signups are currently unavailable. Please try again later.",
            "403 | {\"message\":\"Forbidden\"} | Forbidden",
            "200 | '' | Signups are currently unavailable. Please try again later.",
            "200 | <html>Test</html> | Signups are currently unavailable. Please try again later.",
            "202 | {\"team\":\"Test\"} | Signups are currently unavailable. Please try again later.",
            "400 | {\"field\":\"people\",\"message\":\"A signup can name at most 200 people.\"} | A signup can name at most 200 people.",
            "400 | {\"field\":\"unknown\",\"message\":\"<b>Test</b>\"} | <b>Test</b>"})
    void givenRefusalOfTheWholeSignup_whenSending_thenTheSummaryShowsTheMessageOfTheServer(int status, String body, String message) {
        // given
        page.route("**/signup", route -> route.fulfill(new Route.FulfillOptions().setStatus(status).setBody(body)));
        visit();
        fill("Test Refused " + suffix, "Y" + suffix);

        // when
        button("Sign up").click();

        // then
        assertThat(page.locator("#signup-errors")).containsText(message);
        assertThat(page.locator("#signup-errors")).isFocused();
        assertThat(page.locator("#signup-done")).isHidden();
        assertInputStays("Test Refused " + suffix);
    }

    @Test
    void givenSignupThatArrivedWithoutAnAnswer_whenSendingAgain_thenThePageSaysThatTheFirstOneMayHaveArrived() {
        // given
        page.route("**/signup", route -> {
            route.fetch();
            route.abort();
        });
        visit();
        fill("Test Lost " + suffix, "Z" + suffix);
        button("Sign up").click();
        assertThat(page.locator("#signup-errors")).containsText(UNAVAILABLE);
        page.unroute("**/signup");

        // when
        button("Sign up").click();

        // then
        assertThat(page.locator("#team-name")).isFocused();
        assertThat(page.locator("#signup-errors")).containsText("A team with this name has already signed up.");
        assertThat(page.locator("#signup-errors")).containsText("Your earlier attempt may have arrived");
        assertThat(signups.findBySeasonId(season.getId())).hasSize(1);
    }

    // ---- colors and logo

    @Test
    void givenPickerAndHexField_whenOneChanges_thenTheOtherFollowsAndAColorCanBeTakenBack() {
        // given
        visit();
        var picker = page.locator("#primary-color-picker");
        var hex = page.locator("#primary-color");
        assertThat(hex).hasValue("");
        assertThat(button("Clear primary color")).hasCount(0);

        // when / then
        picker.fill("#aa0011");
        assertThat(hex).hasValue("#aa0011");
        hex.fill("#00BB22");
        assertThat(picker).hasValue("#00bb22");
        hex.fill("00cc33");
        hex.blur();
        assertThat(hex).hasValue("#00cc33");
        assertThat(picker).hasValue("#00cc33");
        hex.fill("#00c");
        assertThat(picker).hasValue("#00cc33");
        assertThat(page.locator("#signup-preview")).isHidden();

        // when
        button("Clear primary color").click();

        // then
        assertThat(hex).hasValue("");
        assertThat(hex).isFocused();
        assertThat(button("Clear primary color")).hasCount(0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"opaque.webp", "alpha.avif", "avif/libaom-12bit-444.avif", "avif/apple-alpha.avif"})
    void givenLogo_whenChoosingIt_thenItIsShownAndCanBeRemoved(String fixture) {
        // given
        visit();

        // when
        page.locator("#team-logo").setInputFiles(logo("logo" + fixture.substring(fixture.lastIndexOf('.')), "", TestImages.fixture(fixture)));

        // then
        assertThat(page.locator("#signup-preview img")).isVisible();
        assertThat((Integer) page.locator("#signup-preview img").evaluate("image => image.naturalWidth")).isPositive();

        // when
        button("Remove logo").click();

        // then
        assertThat(page.locator("#signup-preview")).isHidden();
        assertThat(page.locator("#team-logo")).hasValue("");
        assertThat(page.locator("#team-logo")).isFocused();
        assertThat(button("Remove logo")).hasCount(0);
    }

    @Test
    void givenLogoThatCannotBeSent_whenChoosingIt_thenTheFieldSaysSoAtOnceAndNothingIsSent() throws IOException {
        // given
        var sent = countPosts();
        visit();
        fill("Test Logo " + suffix, "G" + suffix);
        var field = page.locator("#team-logo");

        // when / then
        field.setInputFiles(logo("large.png", "image/png", new byte[2 * 1024 * 1024 + 1]));
        assertThat(field).hasAccessibleDescription(startingWith("The logo is larger than 2 MB."));
        assertThat(page.locator("#team-logo-error")).hasAttribute("role", "alert");
        field.setInputFiles(logo("logo.svg", "image/svg+xml", "<svg xmlns='http://www.w3.org/2000/svg'/>".getBytes()));
        assertThat(field).hasAccessibleDescription(startingWith("Choose a PNG, JPEG, WebP or AVIF image."));
        field.setInputFiles(logo("empty.png", "image/png", new byte[0]));
        assertThat(field).hasAccessibleDescription(startingWith("The logo file is empty."));
        field.setInputFiles(logo("wide.png", "image/png", wideImage()));
        assertThat(field).hasAccessibleDescription(startingWith("The image is too large; the limit is 4096 pixels per side."));

        // when
        button("Sign up").click();

        // then
        assertThat(field).isFocused();
        assertThat(page.locator("#signup-errors li")).hasCount(1);
        assertThat(sent.get()).as("requests").isZero();
    }

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenLogoTheServerRefuses_whenSending_thenItsHintIsAtTheLogo(int width) {
        // given
        browserOf(width);
        visit();
        fill("Test Mini " + suffix, "M" + suffix);
        page.locator("#team-logo").setInputFiles(logo("mini.avif", "image/avif", TestImages.fixture("avif/unsupported-mini.avif")));

        // when
        button("Sign up").click();

        // then
        assertThat(page.locator("#team-logo")).isFocused();
        assertThat(page.locator("#signup-errors li")).containsText("Save it");
        assertThat(page.locator("#team-logo-status")).hasText("");
        assertThat(page.locator("#team-logo")).hasAccessibleDescription(Pattern.compile("plain AVIF"));
        assertNoSidewaysScrolling();
        screenshot("form-logo-refused", width);

        // when
        page.locator("#team-logo").setInputFiles(logo("damaged.webp", "image/webp", Arrays.copyOf(TestImages.fixture("opaque.webp"), 40)));

        // then
        assertThat(page.locator("#signup-errors")).isHidden();
        assertThat(page.locator("#team-logo-status")).hasText("This browser cannot show the image. You can still send it.");
    }

    @Test
    void givenVeryLongNames_whenFillingTheFormOnAPhone_thenNothingScrollsSideways() {
        // given
        browserOf(390);
        visit();

        // when
        fill("W".repeat(100), "W".repeat(10));
        person("MANAGER", 0, "W".repeat(64), "w".repeat(64));
        page.locator("#primary-color-picker").fill("#1144aa");
        button("Add team steward").click();

        // then
        assertNoSidewaysScrolling();
        screenshot("form-long", 390);
    }

    @Test
    void givenAcceptedSignupWithAnUnreadableAnswer_whenSending_thenTheEnteredNameIsConfirmed() {
        // given
        page.route("**/signup", route -> route.fulfill(new Route.FulfillOptions().setStatus(201).setBody("")));
        visit();
        fill("Test Local " + suffix, "Q" + suffix);

        // when
        button("Sign up").click();

        // then
        assertThat(page.locator("#signup-done")).containsText("Test Local " + suffix + " has signed up");
    }

    @Test
    void givenLogoThatIsStillBeingRead_whenSending_thenTheFormWaitsForItAndSendsIt() {
        // given
        holdFileReading();
        visit();
        fill("Test Slow Logo " + suffix, "U" + suffix);
        page.locator("#team-logo").setInputFiles(logo("logo.webp", "image/webp", TestImages.fixture("opaque.webp")));

        // when
        button("Sign up").click();

        // then
        assertThat(page.locator("#signup-progress")).hasText("Sending your signup…");
        assertThat(page.locator("#signup-fields")).hasJSProperty("inert", true);

        // when
        page.evaluate("window.releaseNextFile()");

        // then
        assertThat(page.locator("#signup-done")).isVisible();
        assertThat(stored().getLogoUrl()).isNotNull();
    }

    @Test
    void givenAnotherLogoChosenWhileTheFirstIsBeingRead_whenSending_thenTheFormWaitsForTheSecond() {
        // given
        holdFileReading();
        visit();
        fill("Test Two Logos " + suffix, "J" + suffix);
        page.locator("#team-logo").setInputFiles(logo("first.webp", "image/webp", TestImages.fixture("opaque.webp")));
        button("Sign up").click();
        page.locator("#team-logo").setInputFiles(logo("second.webp", "image/webp", TestImages.fixture("alpha.webp")));

        // when
        page.evaluate("async () => { window.releaseNextFile(); await new Promise(resolve => setTimeout(resolve, 300)); }");

        // then
        assertThat(page.locator("#signup-progress")).hasText("Sending your signup…");
        assertThat(signups.findBySeasonId(season.getId())).as("sent without the second logo").isEmpty();

        // when
        page.evaluate("window.releaseNextFile()");

        // then
        assertThat(page.locator("#signup-done")).isVisible();
        assertThat(stored().getLogoUrl()).isNotNull();
    }

    @Test
    void givenMistakesWhileTheLogoIsStillBeingRead_whenSending_thenTheFormCanBeCorrectedAgain() {
        // given
        holdFileReading();
        visit();
        page.locator("#team-logo").setInputFiles(logo("logo.webp", "image/webp", TestImages.fixture("opaque.webp")));
        button("Sign up").click();

        // when
        page.evaluate("window.releaseNextFile()");

        // then
        assertThat(page.locator("#team-name")).isFocused();
        assertThat(page.locator("#signup-fields")).hasJSProperty("inert", false);
        assertThat(page.locator("#signup-submit")).hasAttribute("aria-disabled", "false");
        assertThat(page.locator("#signup-progress")).hasText("");
    }

    @Test
    void givenSlowState_whenTryingAgainTwice_thenItIsAskedOnce() {
        // given
        page.route("**/signup/state", Route::abort);
        visit();
        assertThat(page.locator("#signup-reload")).isVisible();
        page.unroute("**/signup/state");
        var held = new ArrayList<Route>();
        page.route("**/signup/state", held::add);

        // when
        page.locator("#signup-reload").click();
        page.locator("#signup-reload").click();
        assertThat(page.locator("#signup-state")).containsText("Checking");
        held.getFirst().resume();

        // then
        assertThat(page.locator("#signup-form")).isVisible();
        assertThat(held).hasSize(1);
    }

    @Test
    void givenTextsThatAreTooLong_whenPastingThem_thenNothingIsCutAndTheLimitIsNamed() {
        // given
        visit();
        fill("  " + "T".repeat(101), "ABCDEFGHIJKLMNO");
        person("MANAGER", 0, "P".repeat(65), "d".repeat(65));
        page.locator("#primary-color").fill("  #ffdd00  ");

        // when
        button("Sign up").click();

        // then
        assertThat(page.locator("#signup-errors li")).hasText(new String[]{"Team name can have at most 100 characters.", "Short name can have at most 10 characters.",
                "Name can have at most 64 characters.", "Discord name can have at most 64 characters."});
        assertThat(page.locator("#team-short-name")).hasValue("ABCDEFGHIJKLMNO");
        assertThat(page.locator("#primary-color")).hasValue("#ffdd00");

        // when
        fill("  " + "T".repeat(95) + "   " + suffix.substring(1) + " ", " B" + suffix + "    ");
        button("Sign up").click();

        // then
        assertThat(page.locator("#signup-done")).isVisible();
        assertThat(stored().getName()).as("blanks do not count twice").hasSize(100);
    }

    @Test
    void givenSignupThatGotNoAnswer_whenLaterAttemptsAreRefused_thenOnlyThoseItCanConcernNameIt() {
        // given
        visit();
        fill("Test Other " + suffix, "V" + suffix);
        button("Sign up").click();
        button("Sign up another team").click();
        page.route("**/signup", Route::abort);
        fill("Test Gone " + suffix, "W" + suffix);
        button("Sign up").click();
        assertThat(page.locator("#signup-errors")).containsText(UNAVAILABLE);
        page.unroute("**/signup");

        // when
        page.locator("#team-short-name").fill("V" + suffix);
        button("Sign up").click();

        // then
        assertThat(page.locator("#signup-errors")).containsText("A team with this short name has already signed up.");
        assertThat(page.locator("#signup-errors")).not().containsText("earlier attempt");

        // when
        open(false, null);
        page.locator("#team-short-name").fill("W" + suffix);
        button("Sign up").click();

        // then
        assertThat(page.locator("#signup-errors li")).hasText(new Pattern[]{Pattern.compile("Signups are closed"), Pattern.compile("Your earlier attempt may have arrived")});
    }

    @Test
    void givenMistakesThatAnotherRowCorrects_whenFillingIt_thenTheyDisappearButOthersStay() {
        // given
        visit();
        button("Sign up").click();
        button("Add team manager").click();
        var summary = page.locator("#signup-errors");

        // when / then
        person("MANAGER", 1, "Test Person One", "");
        assertThat(summary).not().containsText("Enter at least one team manager.");
        assertThat(summary).containsText("Enter at least one team steward.");
        person("STEWARD", 0, "", "test.two");
        assertThat(summary).containsText("Enter at least one team steward.");

        // given
        fill("Test Rows " + suffix, "I" + suffix);
        page.locator("#signup-form").getByLabel("Discord name").first().fill("test\u200bone");
        button("Sign up").click();
        assertThat(summary).containsText("invisible character");

        // when
        person("STEWARD", 0, "Test Person Two", "test.two");

        // then
        assertThat(summary).containsText("invisible character");
    }

    @Test
    void givenBrowserWithoutATimeZoneName_whenOpeningThePage_thenTheTimeStandsAlone() {
        // given
        open(true, Instant.parse("2094-01-31T20:00:00Z"));
        page.addInitScript("""
                const options = Intl.DateTimeFormat.prototype.resolvedOptions;
                Intl.DateTimeFormat.prototype.resolvedOptions = function () { return Object.assign(options.call(this), {timeZone: undefined}); };""");

        // when
        visit();

        // then
        assertThat(page.locator("#signup-closes")).hasText(Pattern.compile("21:00$"));
    }

    @Test
    void givenPhone_whenARoleHasOnePerson_thenNoLineFollowsAndTheNameIsMarkedAsRequired() {
        // given
        browserOf(390);
        visit();

        // when
        button("Add team manager").click();

        // then
        assertThat(people("STEWARD")).hasCSS("border-bottom-width", "0px");
        assertThat(people("MANAGER").first()).hasCSS("border-bottom-width", "1px");
        assertThat(people("MANAGER").last()).hasCSS("border-bottom-width", "0px");
        assertThat(people("MANAGER").first().getByLabel("Name", exactly())).hasAttribute("aria-required", "true");
        assertThat(people("MANAGER").last().getByLabel("Name", exactly())).not().hasAttribute("aria-required", "true");
        assertThat(people("BROADCASTER").getByLabel("Name", exactly())).not().hasAttribute("aria-required", "true");
    }

    // ---- helpers

    private void holdFileReading() {
        page.addInitScript("""
                const read = Blob.prototype.arrayBuffer;
                const waiting = [];
                window.releaseNextFile = () => waiting.shift()();
                Blob.prototype.arrayBuffer = async function () { await new Promise(resolve => waiting.push(resolve)); return read.call(this); };""");
    }

    private void open(boolean open, Instant closesAt) {
        seasonService.save(season.getId(), season.getName(), 2094, 1, "", false, null, null, null, null, null, new SignupWindow(open, closesAt));
    }

    private void browserOf(int width) {
        teardownPage();
        context = browser.newContext(new Browser.NewContextOptions().setViewportSize(width, 900).setTimezoneId(BERLIN).setLocale("en-GB"));
        page = context.newPage();
        page.onPageError(scriptErrors::add);
        page.onConsoleMessage(message -> console.add(message.text()));
    }

    private void visit() {
        page.navigate(WEBSITE.page());
    }

    private void fill(String name, String shortName) {
        page.locator("#team-name").fill(name);
        page.locator("#team-short-name").fill(shortName);
        person("MANAGER", 0, "Test Person One", "test.one");
        person("STEWARD", 0, "Test Person Two", "");
    }

    private Locator people(String role) {
        return page.locator("[data-role=" + role + "] .signup-person");
    }

    private void person(String role, int index, String name, String discordName) {
        people(role).nth(index).getByLabel("Name", exactly()).fill(name);
        people(role).nth(index).getByLabel("Discord name").fill(discordName);
    }

    private static Locator.GetByLabelOptions exactly() {
        return new Locator.GetByLabelOptions().setExact(true);
    }

    private static Pattern startingWith(String text) {
        return Pattern.compile("^" + text.replace(".", "\\."));
    }

    private Locator button(String name) {
        return page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName(name).setExact(true));
    }

    private static FilePayload logo(String name, String type, byte[] content) {
        return new FilePayload(name, type, content);
    }

    private static byte[] wideImage() throws IOException {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(4097, 1, BufferedImage.TYPE_INT_RGB), "png", out);
        return out.toByteArray();
    }

    private AtomicInteger countPosts() {
        var posts = new AtomicInteger();
        page.onRequest(request -> {
            if (request.method().equals("POST")) posts.incrementAndGet();
        });
        return posts;
    }

    private TeamSignup stored() {
        return tx.execute(status -> {
            var stored = signups.findBySeasonIdAndStatus(season.getId(), SignupStatus.OPEN);
            assertThat(stored).hasSize(1);
            assertThat(stored.getFirst().getPeople()).extracting(person -> person.getRole()).contains(TeamRole.MANAGER);
            return stored.getFirst();
        });
    }

    private void assertInputStays(String name) {
        assertThat(page.locator("#team-name")).hasValue(name);
        assertThat(people("MANAGER").getByLabel("Name", exactly())).hasValue("Test Person One");
        assertThat(people("MANAGER").getByLabel("Discord name")).hasValue("test.one");
        assertThat(page.locator("#signup-submit")).not().hasAttribute("aria-disabled", "true");
        assertThat(page.locator("#signup-fields")).hasJSProperty("inert", false);
    }

    private void assertNothingIsKept() {
        assertThat(page).hasURL(WEBSITE.page());
        assertThat(page.evaluate("localStorage.length + sessionStorage.length + document.cookie.length")).as("storage").isEqualTo(0);
    }

    private void assertNoSidewaysScrolling() {
        assertThat(page.evaluate("document.documentElement.scrollWidth <= innerWidth")).as("no horizontal scrolling").isEqualTo(true);
    }

    private void preview() throws IOException {
        page.navigate(url("/admin/site-preview/" + publication.capture(WEBSITE.directory()).id() + "/signup.html"));
    }

    private void screenshot(String state, int width) {
        page.evaluate("document.fonts.ready.then(() => true)");
        page.screenshot(new Page.ScreenshotOptions().setPath(SCREENSHOTS.resolve(state + "-" + width + ".png")).setFullPage(true));
    }
}
