package org.ctc.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.RaceScoring;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.repository.RaceScoringRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonPhaseRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@Tag("e2e")
class SeasonConfigurationEditorsE2ETest extends PlaywrightConfig {
    @Autowired TestHelper helper;
    @Autowired SeasonRepository seasons;
    @Autowired RaceScoringRepository scorings;
    @Autowired SeasonPhaseRepository phases;

    @BeforeEach
    void setUp() { setupPage(); }

    @AfterEach
    void tearDown() {
        teardownPage();
        helper.deleteCreated();
    }

    @Test
    void seasonRuleDocumentFieldsRetainErrorsAndSaveWithoutJavascript() throws Exception {
        var fixture = helper.createFullSeasonFixture("Test Document Editor " + UUID.randomUUID().toString().substring(0, 8));
        var evidence = java.nio.file.Path.of("target/failsafe-reports/season-documents");
        java.nio.file.Files.createDirectories(evidence);
        page.navigate(url("/admin/seasons/" + fixture.season().getId() + "/edit"));
        page.locator("form[action='/admin/seasons/save']").evaluate("form => form.noValidate = true");
        page.getByLabel("Rulebook URL", new com.microsoft.playwright.Page.GetByLabelOptions().setExact(true)).fill("http://example.org/unsafe");
        page.getByLabel("Racing Etiquette URL", new com.microsoft.playwright.Page.GetByLabelOptions().setExact(true)).fill("https://example.org/test/etiquette");
        page.locator("form[action='/admin/seasons/save'] .entity-editor-actions button").click();
        assertThat(page.locator("#rulebookUrl-error")).containsText("HTTPS URL");
        assertThat(page.locator("#racingEtiquetteUrl")).hasValue("https://example.org/test/etiquette");
        assertThat(page.locator("#rulebookUrl")).hasAttribute("aria-invalid", "true");
        org.junit.jupiter.api.Assertions.assertNull(seasons.findById(fixture.season().getId()).orElseThrow().getRulebookUrl());
        for (int width : java.util.List.of(1440, 390)) {
            page.setViewportSize(width, 900);
            if (width < 768) page.waitForFunction("document.querySelector('.sidebar').getBoundingClientRect().right <= 0");
            page.locator(".entity-section-nav a[href='#season-documents']").click();
            page.waitForFunction("document.querySelector('#season-documents').getBoundingClientRect().top >= 60 && document.querySelector('#season-documents').getBoundingClientRect().top <= 80");
            page.locator("#racingEtiquetteUrl").click();
            assertThat(page.locator("#racingEtiquetteUrl")).isFocused();
            org.junit.jupiter.api.Assertions.assertFalse((Boolean) page.evaluate("document.documentElement.scrollWidth > innerWidth"));
            page.locator("#season-documents").screenshot(new com.microsoft.playwright.Locator.ScreenshotOptions()
                    .setAnimations(com.microsoft.playwright.options.ScreenshotAnimations.DISABLED)
                    .setPath(evidence.resolve("admin-" + width + ".png")));
        }
        try (var nativeContext = browser.newContext(new com.microsoft.playwright.Browser.NewContextOptions().setJavaScriptEnabled(false))) {
            var nativePage = nativeContext.newPage();
            nativePage.navigate(url("/admin/seasons/" + fixture.season().getId() + "/edit"));
            nativePage.locator("#rulebookUrl").fill("https://example.org/test/rules");
            nativePage.locator("#racingEtiquetteUrl").fill("https://example.org/test/etiquette");
            nativePage.locator("form[action='/admin/seasons/save'] .entity-editor-actions button").click();
            assertThat(nativePage).hasURL(url("/admin/seasons"));
            nativePage.navigate(url("/admin/seasons/" + fixture.season().getId() + "/edit"));
            assertThat(nativePage.locator("#rulebookUrl")).hasValue("https://example.org/test/rules");
            assertThat(nativePage.locator("#racingEtiquetteUrl")).hasValue("https://example.org/test/etiquette");
        }
    }

    @Test
    void givenClosingTimeInTheRepeatedHour_whenSavingTheLoadedSeasonUnchanged_thenItStays() {
        // given
        var closesAt = java.time.Instant.parse("2026-10-25T01:30:00Z");
        var season = helper.createFullSeasonFixture("Test Signup Hour " + UUID.randomUUID().toString().substring(0, 8)).season();
        season.setSignupClosesAt(closesAt);
        seasons.save(season);
        try (var berlin = browser.newContext(new com.microsoft.playwright.Browser.NewContextOptions().setTimezoneId("Europe/Berlin"))) {
            var editor = berlin.newPage();
            editor.navigate(url("/admin/seasons/" + season.getId() + "/edit"));
            assertThat(editor.getByLabel("Closes at")).hasValue("2026-10-25T02:30");

            // when
            editor.locator("form[action='/admin/seasons/save'] .entity-editor-actions button").click();

            // then
            assertThat(editor).hasURL(url("/admin/seasons"));
            assertEquals(closesAt, seasons.findById(season.getId()).orElseThrow().getSignupClosesAt());
        } finally {
            helper.deleteSeasonCascade(season);
        }
    }

    @Test
    void givenClosingTimeInLondon_whenSavingOpenSignups_thenStoreUtcAndShowTheLocalTimeAgain() throws Exception {
        // given
        var season = helper.createFullSeasonFixture("Test Signup Editor " + UUID.randomUUID().toString().substring(0, 8)).season();
        java.nio.file.Files.createDirectories(java.nio.file.Path.of(".screenshots"));
        try (var london = browser.newContext(new com.microsoft.playwright.Browser.NewContextOptions().setTimezoneId("Europe/London"))) {
            var editor = london.newPage();
            editor.navigate(url("/admin/seasons/" + season.getId() + "/edit"));
            assertThat(editor.getByLabel("Open for team signups")).not().isChecked();

            // when
            editor.getByLabel("Open for team signups").check();
            editor.getByLabel("Closes at").fill("2035-07-01T20:00");
            for (int width : java.util.List.of(1440, 390)) {
                editor.setViewportSize(width, 900);
                if (width < 768) editor.waitForFunction("document.querySelector('.sidebar').getBoundingClientRect().right <= 0");
                org.junit.jupiter.api.Assertions.assertFalse((Boolean) editor.evaluate("document.documentElement.scrollWidth > innerWidth"));
                editor.locator("form[action='/admin/seasons/save']").screenshot(new com.microsoft.playwright.Locator.ScreenshotOptions()
                        .setPath(java.nio.file.Path.of(".screenshots/season-signups-" + width + ".png")));
            }
            editor.locator("form[action='/admin/seasons/save'] .entity-editor-actions button").click();

            // then
            assertThat(editor).hasURL(url("/admin/seasons"));
            var saved = seasons.findById(season.getId()).orElseThrow();
            org.junit.jupiter.api.Assertions.assertTrue(saved.isSignupOpen());
            assertEquals(java.time.Instant.parse("2035-07-01T19:00:00Z"), saved.getSignupClosesAt());
            editor.navigate(url("/admin/seasons/" + season.getId() + "/edit"));
            assertThat(editor.getByLabel("Open for team signups")).isChecked();
            assertThat(editor.getByLabel("Closes at")).hasValue("2035-07-01T20:00");

            // when
            editor.setViewportSize(1440, 900);
            editor.navigate(url("/admin/seasons/new"));
            editor.getByLabel("Name", new com.microsoft.playwright.Page.GetByLabelOptions().setExact(true)).fill("Test Signup Rejected");
            editor.getByLabel("Year").fill("2035");
            editor.getByLabel("Number").fill("1");
            editor.getByLabel("Open for team signups").check();
            editor.getByLabel("Closes at").fill("2035-08-01T20:00");
            editor.locator("form[action='/admin/seasons/save'] .entity-editor-actions button").click();

            // then
            assertThat(editor.locator("#signupOpen-error")).containsText(season.getName());
            assertThat(editor.getByLabel("Open for team signups")).isChecked();
            assertThat(editor.getByLabel("Closes at")).hasValue("2035-08-01T20:00");
            assertThat(editor.locator("#name")).hasValue("Test Signup Rejected");
            editor.locator("#season-signups").screenshot(new com.microsoft.playwright.Locator.ScreenshotOptions()
                    .setPath(java.nio.file.Path.of(".screenshots/season-signups-rejected.png")));
        } finally {
            var opened = seasons.findById(season.getId()).orElseThrow();
            opened.setSignupOpen(false);
            seasons.save(opened);
        }
    }

    @Test
    void givenExistingSeason_whenInvalidNameIsCorrected_thenCatalogsAndSubmittedDetailsRemainAndSaveSucceeds() {
        // given
        var fixture = helper.createFullSeasonFixture("Test Season Editor " + UUID.randomUUID().toString().substring(0, 8));
        page.navigate(url("/admin/seasons/" + fixture.season().getId() + "/edit"));

        // when
        page.locator("form[action='/admin/seasons/save']").evaluate("form => form.noValidate = true");
        page.locator("#name").fill("");
        page.locator("#description").fill("Updated season details");
        page.locator("form[action='/admin/seasons/save'] .entity-editor-actions button").click();

        // then
        assertThat(page.locator("#name-error")).isVisible();
        assertThat(page.locator("#name")).hasAttribute("aria-invalid", "true");
        assertThat(page.locator("#description")).hasValue("Updated season details");
        assertThat(page.locator("#season-teams")).containsText(fixture.homeTeam().getShortName());
        assertThat(page.locator("label[for='availableCarsFilter']")).hasText("Search available cars");
        assertThat(page.locator("#carPool")).isVisible();
        assertThat(page.locator("#trackPool")).isVisible();

        // when
        page.locator("#name").fill(fixture.season().getName());
        page.locator("form[action='/admin/seasons/save'] .entity-editor-actions button").click();

        // then
        assertThat(page).hasURL(url("/admin/seasons"));
        assertEquals("Updated season details", seasons.findById(fixture.season().getId()).orElseThrow().getDescription());
    }

    @Test
    void givenExistingPhase_whenInvalidRaceCountIsCorrected_thenPhaseTypeScoringAndDatesRemainAndSaveSucceeds() {
        // given
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        var fixture = helper.createFullSeasonFixture("Test Phase Editor " + suffix);
        var phaseId = fixture.matchday().getPhase().getId();
        var scoring = helper.created(scorings.save(new RaceScoring("Test Phase Editor Points " + suffix, "20,17,14", null, 0)));
        var phaseUrl = "/admin/seasons/" + fixture.season().getId() + "/phases/" + phaseId;
        page.navigate(url(phaseUrl + "/edit"));
        page.locator("#raceScoringId").selectOption(scoring.getId().toString());
        page.locator("#startDate").fill("2028-01-01");
        page.locator("#endDate").fill("2028-06-30");

        // when
        page.locator(".entity-editor-form").evaluate("form => form.noValidate = true");
        page.locator("#legs").evaluate("el => el.type = 'text'");
        page.locator("#legs").fill("invalid");
        page.locator(".entity-editor-actions button").click();

        // then
        assertThat(page.locator("#legs-error")).isVisible();
        assertThat(page.locator("#phaseType")).isDisabled();
        assertThat(page.locator("input[name='phaseType']")).hasValue("REGULAR");
        assertThat(page.locator("#raceScoringId")).hasValue(scoring.getId().toString());
        assertThat(page.locator("#startDate")).hasValue("2028-01-01");
        assertThat(page.locator("#endDate")).hasValue("2028-06-30");

        // when
        page.locator("#legs").fill("2");
        page.locator(".entity-editor-actions button").click();

        // then
        assertThat(page).hasURL(url(phaseUrl));
        page.navigate(url(phaseUrl + "/edit"));
        assertThat(page.locator("#legs")).hasValue("2");
        assertThat(page.locator("#raceScoringId")).hasValue(scoring.getId().toString());
        assertThat(page.locator("#startDate")).hasValue("2028-01-01");
        assertThat(page.locator("#endDate")).hasValue("2028-06-30");
    }

    @Test
    void givenGroupForm_whenBlankNameIsCorrected_thenSortOrderRemainsAndGroupIsCreated() {
        // given
        var fixture = helper.createFullSeasonFixture("Test Group Editor " + UUID.randomUUID().toString().substring(0, 8));
        var phase = phases.findById(fixture.matchday().getPhase().getId()).orElseThrow();
        phase.setLayout(PhaseLayout.GROUPS);
        phases.save(phase);
        var phaseUrl = "/admin/seasons/" + fixture.season().getId() + "/phases/" + phase.getId();
        page.navigate(url(phaseUrl + "/groups/new"));

        // when
        page.locator(".entity-editor-form").evaluate("form => form.noValidate = true");
        page.locator("#sortIndex").fill("7");
        page.locator(".entity-editor-actions button").click();

        // then
        assertThat(page.locator("#name-error")).isVisible();
        assertThat(page.locator("#sortIndex")).hasValue("7");
        assertThat(page.locator(".back-link")).hasAttribute("href", phaseUrl);

        // when
        page.locator("#name").fill("Test Editor Group");
        page.locator(".entity-editor-actions button").click();

        // then
        assertThat(page).hasURL(url(phaseUrl));
        assertThat(page.locator(".season-overview")).containsText("Test Editor Group");
    }
}
