package org.ctc.e2e;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;

@Tag("e2e")
class RaceOutcomeE2ETest extends PlaywrightConfig {
    @Autowired private TestHelper helper;
    @Autowired private TransactionTemplate tx;
    @Autowired private SeasonRepository seasons;
    @Autowired private DriverRepository drivers;
    @Autowired private RaceLineupRepository lineups;
    @Autowired private RaceRepository races;

    @BeforeEach
    void setUp() { setupPage(); }

    @AfterEach
    void tearDown() {
        teardownPage();
        helper.deleteCreated();
    }

    @Test
    void givenNewResults_whenChoosingOutcomes_thenOnlyExceptionsNeedInputAndTheyAreShownAgain() {
        // given
        String id = UUID.randomUUID().toString().substring(0, 6);
        var fixture = tx.execute(status -> helper.createFullSeasonFixture("Test_Outcome_" + id));
        var driverIds = tx.execute(status -> {
            var race = races.findById(fixture.race().getId()).orElseThrow();
            race.getMatchday().getPhase().getRaceScoring().setRacePoints("25,20,16,12");
            var home = List.of(helper.createDriver("T-OutA-" + id, "A"), helper.createDriver("T-OutB-" + id, "B"));
            var away = List.of(helper.createDriver("T-OutC-" + id, "C"), helper.createDriver("T-OutD-" + id, "D"));
            home.forEach(driver -> lineups.save(new RaceLineup(race, driver, race.getHomeTeam())));
            away.forEach(driver -> lineups.save(new RaceLineup(race, driver, race.getAwayTeam())));
            return new java.util.ArrayList<>(List.of(home.getFirst().getId(), home.getLast().getId(), away.getFirst().getId(), away.getLast().getId()));
        });
        try {
            page.setViewportSize(1440, 900);
            page.navigate(url("/admin/races/" + fixture.race().getId() + "/results"));
            for (int row = 0; row < 4; row++) assertThat(row(row).locator(".outcome-input")).hasValue("FINISHED");
            assertThat(row(0).locator(".race-points-input")).isDisabled();

            // when
            row(0).locator(".outcome-input").selectOption("DSQ");
            row(0).locator(".reason-input").fill("Test reason");
            row(1).locator(".outcome-input").selectOption("DNF");
            row(2).locator(".outcome-input").selectOption("DNF");
            row(2).locator(".race-points-input").uncheck();
            row(3).locator(".outcome-input").selectOption("DNS");

            // then
            assertThat(row(3).locator(".pos-input")).isDisabled();
            assertThat(row(0).locator(".points-breakdown")).not().containsText("R");
            assertThat(row(1).locator(".points-breakdown")).containsText("25R");
            assertThat(row(2).locator(".points-breakdown")).not().containsText("R");
            page.screenshot(new Page.ScreenshotOptions().setPath(Path.of(".screenshots/race-outcomes.png")));

            // when
            page.locator("button:has-text('Save Results')").click();

            // then
            assertThat(page.locator("body")).containsText("Results saved");
            for (var expected : List.of("DSQ", "DNF", "DNS")) {
                assertThat(page.locator(".classification-label", new Page.LocatorOptions().setHasText(expected)).first()).isVisible();
            }
            var dnf = page.locator(".result-row", new Page.LocatorOptions().setHas(page.locator("text=T-OutC-" + id)));
            assertThat(dnf.locator(".race-points-input")).not().isChecked();
            assertThat(page.locator(".outcome-reason:visible")).hasCount(0);

            // when
            tx.executeWithoutResult(status -> {
                var race = races.findById(fixture.race().getId()).orElseThrow();
                var late = helper.createDriver("T-OutE-" + id, "E");
                driverIds.add(late.getId());
                lineups.save(new RaceLineup(race, late, race.getAwayTeam()));
            });
            page.navigate(url("/admin/races/" + fixture.race().getId() + "/results"));

            // then
            var note = page.getByTestId("drivers-without-result");
            assertThat(note).containsText("T-OutE-" + id);
            var late = page.locator(".result-row", new Page.LocatorOptions().setHas(page.locator("text=T-OutE-" + id)));
            assertThat(late.locator(".outcome-input")).hasValue("FINISHED");
            assertThat(late.locator(".pos-input")).hasValue("");

            // when
            late.locator(".outcome-input").selectOption("DNS");
            page.locator("button:has-text('Save Results')").click();

            // then
            assertThat(page.locator("body")).containsText("Results saved");
            assertThat(note).hasCount(0);
            assertThat(late.locator(".classification-label")).hasText("DNS");
        } finally {
            tx.executeWithoutResult(status -> helper.deleteSeasonCascade(seasons.findById(fixture.season().getId()).orElseThrow()));
            drivers.deleteAllById(driverIds);
        }
    }

    private Locator row(int index) { return page.locator(".result-row").nth(index); }
}
