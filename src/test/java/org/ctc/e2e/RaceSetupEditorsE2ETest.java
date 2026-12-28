package org.ctc.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.microsoft.playwright.Browser;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Car;
import org.ctc.domain.model.Track;
import org.ctc.domain.repository.CarRepository;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TrackRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

@Tag("e2e")
class RaceSetupEditorsE2ETest extends PlaywrightConfig {
    @Autowired TestHelper helper;
    @Autowired SeasonRepository seasons;
    @Autowired CarRepository cars;
    @Autowired TrackRepository tracks;
    @Autowired MatchdayRepository matchdays;
    @Autowired RaceRepository races;
    @Autowired TransactionTemplate transaction;

    @BeforeEach
    void setUp() { setupPage(); }

    @AfterEach
    void tearDown() {
        teardownPage();
        helper.deleteCreated();
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"1440,1000,desktop", "390,844,mobile"})
    void given2027SeasonWithoutJavaScript_whenChoosingStartAndSlipstream_thenSaveAndReloadExactOptions(int width, int height, String viewport) throws Exception {
        // given
        var fixture = helper.createFullSeasonFixture("Test Lobby Native " + UUID.randomUUID().toString().substring(0, 8));
        try (var nativeContext = browser.newContext(new Browser.NewContextOptions().setJavaScriptEnabled(false))) {
            var nativePage = nativeContext.newPage();
            nativePage.setViewportSize(width, height);
            nativePage.navigate(url("/admin/seasons/" + fixture.season().getId() + "/edit"));
            nativePage.getByLabel("Rules profile").selectOption("CTC_2027");
            nativePage.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
                    new com.microsoft.playwright.Page.GetByRoleOptions().setName("Save lobby rules")).click();
            assertThat(nativePage.getByLabel("Rules profile")).hasValue("CTC_2027");
            java.nio.file.Files.createDirectories(java.nio.file.Path.of(".screenshots"));
            nativePage.screenshot(new com.microsoft.playwright.Page.ScreenshotOptions()
                    .setPath(java.nio.file.Path.of(".screenshots/lobby-season-" + viewport + ".png")).setFullPage(true));
            nativePage.navigate(url("/admin/races/" + fixture.race().getId() + "/edit"));
            // when
            nativePage.getByLabel("Start Type", new com.microsoft.playwright.Page.GetByLabelOptions().setExact(true)).selectOption("ROLLING");
            nativePage.getByLabel("Race Slipstream", new com.microsoft.playwright.Page.GetByLabelOptions().setExact(true)).selectOption("WEAK");
            nativePage.locator("#timeProgressionMultiplier").fill("0");
            nativePage.locator(".entity-editor-actions button").click();
            // then
            assertThat(nativePage).hasURL(url("/admin/races?matchdayId=" + fixture.matchday().getId()));
            nativePage.navigate(url("/admin/races/" + fixture.race().getId() + "/edit"));
            assertThat(nativePage.locator("#startType")).hasValue("ROLLING");
            assertThat(nativePage.locator("#slipstream")).hasValue("WEAK");
            assertThat(nativePage.locator("input[name=lobbyRulesProfile]")).hasValue("CTC_2027");
            org.assertj.core.api.Assertions.assertThat(nativePage.evaluate("document.documentElement.scrollWidth <= innerWidth")).isEqualTo(true);
            nativePage.screenshot(new com.microsoft.playwright.Page.ScreenshotOptions()
                    .setPath(java.nio.file.Path.of(".screenshots/lobby-race-" + viewport + ".png")).setFullPage(true));
            transaction.executeWithoutResult(status -> {
                var saved = races.findById(fixture.race().getId()).orElseThrow();
                assertEquals(org.ctc.domain.model.RaceStartType.ROLLING, saved.getSettings().getStartType());
                assertEquals(org.ctc.domain.model.RaceSlipstream.WEAK, saved.getSettings().getSlipstream());
            });
        } finally {
            transaction.executeWithoutResult(status -> helper.deleteSeasonCascade(seasons.findById(fixture.season().getId()).orElseThrow()));
        }
    }

    @Test
    void givenSeasonMatchday_whenInvalidLabelIsCorrected_thenOrderAndSeasonRemainAndSaveSucceeds() {
        // given
        var fixture = helper.createFullSeasonFixture("Test Setup " + UUID.randomUUID().toString().substring(0, 8));
        page.navigate(url("/admin/matchdays/" + fixture.matchday().getId() + "/edit"));

        // when
        page.locator(".entity-editor-form").evaluate("form => form.noValidate = true");
        page.locator("#label").fill("");
        page.locator("#sortIndex").fill("7");
        page.locator(".entity-editor-actions button").click();

        // then
        assertThat(page.locator("#label-error")).isVisible();
        assertThat(page.locator("#label")).hasAttribute("aria-invalid", "true");
        assertThat(page.locator("#sortIndex")).hasValue("7");
        assertThat(page.locator(".back-link")).hasAttribute("href", "/admin/matchdays?seasonId=" + fixture.season().getId());

        // when
        page.locator("#label").fill(fixture.matchday().getLabel());
        page.locator(".entity-editor-actions button").click();

        // then
        assertThat(page).hasURL(url("/admin/matchdays?seasonId=" + fixture.season().getId()));
        assertEquals(7, matchdays.findById(fixture.matchday().getId()).orElseThrow().getSortIndex());
    }

    @Test
    void givenJavaScriptDisabled_whenChooseCarTrackAndSaveSettings_thenNativeSelectionsAreRetained() {
        // given
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        var fixture = helper.createFullSeasonFixture("Test Native Setup " + suffix);
        var car = helper.created(cars.save(new Car("Test Setup", "Car " + suffix)));
        var track = helper.created(tracks.save(new Track("Test Setup Track " + suffix)));
        transaction.executeWithoutResult(tx -> {
            var season = seasons.findById(fixture.season().getId()).orElseThrow();
            season.getCars().add(car);
            season.getTracks().add(track);
        });
        try (var nativeContext = browser.newContext(new Browser.NewContextOptions().setJavaScriptEnabled(false))) {
            var nativePage = nativeContext.newPage();
            nativePage.navigate(url("/admin/races/" + fixture.race().getId() + "/edit"));

            // when
            nativePage.locator("#carId").selectOption(car.getId().toString());
            nativePage.locator("#trackId").selectOption(track.getId().toString());
            nativePage.locator("#numberOfLaps").fill("12");
            nativePage.locator("#weather").fill("Clear");
            nativePage.locator(".entity-editor-actions button").click();

            // then
            assertThat(nativePage).hasURL(url("/admin/races?matchdayId=" + fixture.matchday().getId()));
            nativePage.navigate(url("/admin/races/" + fixture.race().getId() + "/edit"));
            assertThat(nativePage.locator("#carId")).hasValue(car.getId().toString());
            assertThat(nativePage.locator("#trackId")).hasValue(track.getId().toString());
            assertThat(nativePage.locator("#numberOfLaps")).hasValue("12");
            assertThat(nativePage.locator("#weather")).hasValue("Clear");
        }
    }
    @Test
    void givenPreviouslyUsedCatalogEntries_whenHomeTeamChanges_thenUnavailableSelectionsClearAndBecomeAvailableForAnotherTeam() {
        // given
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        var fixture = helper.createFullSeasonFixture("Test Used Setup " + suffix);
        var car = helper.created(cars.save(new Car("Test Used Setup", "Car " + suffix)));
        var track = helper.created(tracks.save(new Track("Test Used Setup Track " + suffix)));
        transaction.executeWithoutResult(tx -> {
            var season = seasons.findById(fixture.season().getId()).orElseThrow();
            season.getCars().add(car);
            season.getTracks().add(track);
            var race = races.findById(fixture.race().getId()).orElseThrow();
            race.setCar(car);
            race.setTrack(track);
        });
        page.navigate(url("/admin/races/new?matchdayId=" + fixture.matchday().getId()));
        page.locator("#carId").selectOption(car.getId().toString());
        page.locator("#trackId").selectOption(track.getId().toString());

        // when
        page.locator("#homeTeamId").selectOption(fixture.homeTeam().getId().toString());

        // then
        assertThat(page.locator("#carId option[value='" + car.getId() + "']")).isDisabled();
        assertThat(page.locator("#trackId option[value='" + track.getId() + "']")).isDisabled();
        assertThat(page.locator("#carId")).hasValue("");
        assertThat(page.locator("#trackId")).hasValue("");
        assertThat(page.locator("[data-used-selection-status]")).hasText("Availability updated for the home team.");

        // when
        page.locator("#homeTeamId").selectOption(fixture.awayTeam().getId().toString());

        // then
        assertThat(page.locator("#carId option[value='" + car.getId() + "']")).isEnabled();
        assertThat(page.locator("#trackId option[value='" + track.getId() + "']")).isEnabled();
        page.locator("#carId").selectOption(car.getId().toString());
        assertThat(page.locator("#carId")).hasValue(car.getId().toString());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void givenSavedCarAndTrackRemovedFromPool_whenEditingSettings_thenSelectionsRemainUntilExplicitlyReplaced(boolean javaScriptEnabled) {
        // given
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        var fixture = helper.createFullSeasonFixture("Test Removed Pool " + suffix);
        var savedCar = helper.created(cars.save(new Car("Test Saved", "Car " + suffix)));
        var savedTrack = helper.created(tracks.save(new Track("Test Saved Track " + suffix)));
        var replacementCar = helper.created(cars.save(new Car("Test Replacement", "Car " + suffix)));
        var replacementTrack = helper.created(tracks.save(new Track("Test Replacement Track " + suffix)));
        transaction.executeWithoutResult(tx -> {
            var season = seasons.findById(fixture.season().getId()).orElseThrow();
            season.getCars().add(replacementCar);
            season.getTracks().add(replacementTrack);
            var race = races.findById(fixture.race().getId()).orElseThrow();
            race.setCar(savedCar);
            race.setTrack(savedTrack);
        });
        try (var context = browser.newContext(new Browser.NewContextOptions().setJavaScriptEnabled(javaScriptEnabled))) {
            var editor = context.newPage();
            var editUrl = url("/admin/races/" + fixture.race().getId() + "/edit");

            // when
            editor.navigate(editUrl);
            editor.locator("#numberOfLaps").fill("12");

            // then
            assertThat(editor.locator("#carId")).hasValue(savedCar.getId().toString());
            assertThat(editor.locator("#trackId")).hasValue(savedTrack.getId().toString());
            assertThat(editor.locator("#car-pool-hint")).containsText("no longer in this season's pool");
            assertThat(editor.locator("#track-pool-hint")).containsText("no longer in this season's pool");

            // when
            editor.locator(".entity-editor-actions button").click();

            // then
            assertThat(editor).hasURL(editUrl);
            assertThat(editor.locator(".alert-error")).containsText("Car is not in this season's pool");
            transaction.executeWithoutResult(tx -> {
                var race = races.findById(fixture.race().getId()).orElseThrow();
                assertEquals(savedCar.getId(), race.getCar().getId());
                assertEquals(savedTrack.getId(), race.getTrack().getId());
            });

            // when
            editor.locator("#carId").selectOption(replacementCar.getId().toString());
            editor.locator(".entity-editor-actions button").click();

            // then
            assertThat(editor).hasURL(editUrl);
            assertThat(editor.locator(".alert-error")).containsText("Track is not in this season's pool");
            transaction.executeWithoutResult(tx -> {
                var race = races.findById(fixture.race().getId()).orElseThrow();
                assertEquals(savedCar.getId(), race.getCar().getId());
                assertEquals(savedTrack.getId(), race.getTrack().getId());
            });

            // when
            editor.locator("#carId").selectOption(replacementCar.getId().toString());
            editor.locator("#trackId").selectOption(replacementTrack.getId().toString());
            editor.locator("#numberOfLaps").fill("12");
            editor.locator(".entity-editor-actions button").click();

            // then
            assertThat(editor).hasURL(url("/admin/races?matchdayId=" + fixture.matchday().getId()));
            editor.navigate(editUrl);
            assertThat(editor.locator("#carId")).hasValue(replacementCar.getId().toString());
            assertThat(editor.locator("#trackId")).hasValue(replacementTrack.getId().toString());
            assertThat(editor.locator("#numberOfLaps")).hasValue("12");
        }
    }

    @org.junit.jupiter.api.Test
    void givenSeasonThatRacesByTime_whenChoosingItsMatchday_thenTheFormAsksForMinutes() {
        // given
        var laps = helper.createFullSeasonFixture("Test Laps " + UUID.randomUUID().toString().substring(0, 8));
        var timed = helper.createFullSeasonFixture("Test Minutes " + UUID.randomUUID().toString().substring(0, 8));
        page.navigate(url("/admin/seasons/" + timed.season().getId() + "/edit"));
        page.locator("#raceDistanceUnit").selectOption("MINUTES");
        page.locator("#raceDistanceUnit").evaluate("select => select.form.requestSubmit()");
        assertThat(page).hasURL(url("/admin/seasons"));
        page.navigate(url("/admin/races/new"));
        var label = page.locator("label[for='numberOfLaps']");

        // when / then
        page.locator("#matchdayId").selectOption(timed.matchday().getId().toString());
        assertThat(label).hasText("Race Duration (minutes)");
        assertThat(page.locator("#distanceUnit")).hasValue("MINUTES");
        page.locator("#matchdayId").selectOption(laps.matchday().getId().toString());
        assertThat(label).hasText("Number of Laps");
        assertThat(page.locator("#distanceUnit")).hasValue("LAPS");
    }

    @org.junit.jupiter.api.Test
    void givenRaceWithoutTyres_whenChoosingAllAtOnce_thenTheyAreStoredWithoutAMandatoryOne() {
        // given
        var fixture = helper.createFullSeasonFixture("Test Tyres " + UUID.randomUUID().toString().substring(0, 8));
        var edit = url("/admin/races/" + fixture.race().getId() + "/edit");
        page.navigate(edit);
        var status = page.locator("#tyre-choice-status");
        assertThat(status).containsText("No tyres chosen yet");

        // when
        page.locator("#availableTyres-RS").check();
        page.locator("#mandatoryTyres-RS").check();
        assertThat(status).hasText("Available: Racing Soft. Mandatory: Racing Soft.");
        page.locator("[data-all-tyres]").click();

        // then
        assertThat(status).hasText("Available: Racing Soft, Racing Medium, Racing Hard. Mandatory: none.");
        page.locator("#race-settings").scrollIntoViewIfNeeded();
        page.locator(".entity-editor-actions button").click();
        assertThat(page).hasURL(url("/admin/races?matchdayId=" + fixture.matchday().getId()));
        page.navigate(edit);
        assertThat(status).hasText("Available: Racing Soft, Racing Medium, Racing Hard. Mandatory: none.");
        assertThat(page.locator("#mandatoryTyres input:checked")).hasCount(0);
    }

    @org.junit.jupiter.api.Test
    void givenOlderTyreText_whenTickingItAgain_thenItIsNeverOfferedAsMandatory() {
        // given
        var fixture = helper.createFullSeasonFixture("Test Old Tyres " + UUID.randomUUID().toString().substring(0, 8));
        transaction.executeWithoutResult(tx -> {
            var race = races.findById(fixture.race().getId()).orElseThrow();
            var settings = new org.ctc.domain.model.RaceSettings(race);
            settings.setAvailableTyres("Test Softs");
            settings.setMandatoryTyres("None");
            race.setSettings(settings);
        });
        page.navigate(url("/admin/races/" + fixture.race().getId() + "/edit"));
        var saved = page.locator("#availableTyres-saved");
        var status = page.locator("#tyre-choice-status");
        assertThat(status).hasText("This older text is kept until you choose tyres.");

        // when
        saved.uncheck();
        saved.check();

        // then
        assertThat(status).hasText("This older text is kept until you choose tyres.");
        assertThat(page.locator("#mandatoryTyres input[type=checkbox]")).hasCount(0);
        page.locator("#availableTyres-RM").check();
        assertThat(saved).not().isChecked();
        assertThat(status).hasText("Available: Racing Medium. Mandatory: none.");
    }
}
