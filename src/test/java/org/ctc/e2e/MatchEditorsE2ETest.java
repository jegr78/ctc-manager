package org.ctc.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.repository.MatchRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@Tag("e2e")
class MatchEditorsE2ETest extends PlaywrightConfig {
    @Autowired private org.ctc.domain.repository.SeasonPhaseRepository phases;
    @Autowired private org.ctc.domain.repository.SeasonPhaseGroupRepository groups;
    @Autowired private org.ctc.domain.repository.PhaseTeamRepository roster;
    @Autowired TestHelper helper;
    @Autowired MatchRepository matches;

    @BeforeEach
    void setUp() { setupPage(); }

    @AfterEach
    void tearDown() {
        teardownPage();
        helper.deleteCreated();
    }

    @Test
    void givenMatchEdit_whenOverlongRoleIsCorrected_thenTeaserRemainsAndMetadataSaves() {
        // given
        var fixture = helper.createFullSeasonFixture("Test Match Editor " + UUID.randomUUID().toString().substring(0, 8));
        var path = "/admin/matches/" + fixture.match().getId();
        page.navigate(url(path + "/edit"));
        page.locator("#discordTeaser").fill("Test match broadcast preview");
        page.locator("#streamLink").fill("https://example.test/live");
        page.locator("#lobbyHost").fill("Test host");
        page.locator("#streamer").evaluate("el => el.removeAttribute('maxlength')");
        page.locator("#streamer").fill("x".repeat(101));

        // when
        page.locator("[data-testid='match-edit-save']").click();

        // then
        assertThat(page.locator("#streamer-error")).isVisible();
        assertThat(page.locator("#streamer")).hasAttribute("aria-invalid", "true");
        assertThat(page.locator("#discordTeaser")).hasValue("Test match broadcast preview");
        assertThat(page.locator("#streamLink")).hasValue("https://example.test/live");
        assertThat(page.getByLabel("Forfeiting team")).hasAttribute("aria-describedby", "walkoverTeamId-hint");
        assertThat(page.locator("#walkoverTeamId-hint")).containsText("The selected team forfeits");

        // when
        page.locator("#streamer").fill("Test streamer");
        page.locator("[data-testid='match-edit-save']").click();

        // then
        assertThat(page).hasURL(url(path));
        var saved = matches.findById(fixture.match().getId()).orElseThrow();
        assertEquals("Test match broadcast preview", saved.getDiscordTeaser());
        assertEquals("Test streamer", saved.getStreamer());
        assertEquals("Test host", saved.getLobbyHost());
    }

    @Test
    void givenNewMatch_whenByeIsToggledAndCreated_thenOpponentSelectionReturnsAndByeHasNoOpponent() {
        // given
        var fixture = helper.createFullSeasonFixture("Test Bye Editor " + UUID.randomUUID().toString().substring(0, 8));
        var matchday = helper.createMatchdayInRegularPhase(fixture.season(), "Test Bye Editor Matchday", 1);
        page.setViewportSize(390, 768);
        page.navigate(url("/admin/matches/new?matchdayId=" + matchday.getId()));
        page.locator("#homeTeamId").selectOption(fixture.homeTeam().getId().toString());
        page.locator("#awayTeamId").selectOption(fixture.awayTeam().getId().toString());

        // when
        page.locator("#bye").check();

        // then
        assertThat(page.locator("#awayTeamGroup")).isHidden();
        assertThat(page.locator("#awayTeamId")).isDisabled();

        // when
        page.locator("#bye").uncheck();

        // then
        assertThat(page.locator("#awayTeamId")).isEnabled();
        assertThat(page.locator("#awayTeamId")).hasValue(fixture.awayTeam().getId().toString());

        // when
        page.locator("#bye").check();
        page.locator(".entity-editor-actions button").click();

        // then
        assertThat(page).hasURL(url("/admin/matchdays/" + matchday.getId()));
        var created = matches.findByMatchdayId(matchday.getId()).getFirst();
        assertTrue(created.isBye());
        assertNull(created.getAwayTeam());
        page.navigate(url("/admin/matches/" + created.getId() + "/edit"));
        assertThat(page.locator("#match-decision")).hasCount(0);
    }

    @Test
    void givenTwoGroups_whenHomeTeamChosen_thenOnlyItsGroupOffersOpponentsAndTheMatchCanMove() {
        // given
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        var season = helper.createSeason("Test Group Pairing " + suffix);
        var phase = phases.findBySeasonIdAndPhaseType(season.getId(), org.ctc.domain.model.PhaseType.REGULAR).orElseThrow();
        phase.setLayout(org.ctc.domain.model.PhaseLayout.GROUPS);
        phases.save(phase);
        org.ctc.domain.model.SeasonPhaseGroup group = null;
        var teams = new org.ctc.domain.model.Team[4];
        for (int index = 0; index < 4; index++) {
            if (index % 2 == 0) group = groups.save(new org.ctc.domain.model.SeasonPhaseGroup(phase, "Test Group " + (index / 2 + 1), index));
            teams[index] = helper.createTeam("Test Pairing " + suffix + index, "TGP" + suffix + index);
            var place = new org.ctc.domain.model.PhaseTeam(phase, teams[index]);
            place.setGroup(group);
            roster.save(place);
        }
        var first = helper.createMatchdayInRegularPhase(season, "Test Pairing MD 1", 1);
        var second = helper.createMatchdayInRegularPhase(season, "Test Pairing MD 2", 2);
        page.navigate(url("/admin/matches/new?matchdayId=" + first.getId()));

        // when
        page.locator("#homeTeamId").selectOption(teams[2].getId().toString());

        // then
        assertThat(page.locator("#awayTeamId option[value='" + teams[0].getId() + "']")).isDisabled();
        assertThat(page.locator("#awayTeamId option[value='" + teams[2].getId() + "']")).isDisabled();
        assertThat(page.locator("#awayTeamId option[value='" + teams[3].getId() + "']")).isEnabled();

        // when
        page.locator("#awayTeamId").selectOption(teams[3].getId().toString());
        page.locator(".entity-editor-actions button").click();

        // then
        assertThat(page.locator("[data-testid='match-group']")).hasText("Test Group 2");

        // when
        page.locator("[data-testid='match-row-detail-link']").click();
        assertThat(page.locator(".season-context-place")).hasText("Regular season · Test Pairing MD 1 · Test Group 2");
        var match = matches.findByMatchdayId(first.getId()).getFirst();
        page.navigate(url("/admin/matches/" + match.getId() + "/edit"));
        page.locator("#moveMatchdayId").selectOption(second.getId().toString());
        page.locator("[data-testid='match-move']").click();

        // then
        assertThat(page.locator(".season-context-place")).hasText("Regular season · Test Pairing MD 2 · Test Group 2");

        // when
        page.navigate(url("/admin/races/new"));
        page.locator("#matchdayId").selectOption(first.getId().toString());
        page.locator("#homeTeamId").selectOption(teams[0].getId().toString());

        // then
        assertThat(page.locator("#homeTeamId option")).hasCount(5);
        assertThat(page.locator("#awayTeamId option[value='" + teams[1].getId() + "']")).isEnabled();
        assertThat(page.locator("#awayTeamId option[value='" + teams[2].getId() + "']")).isDisabled();
    }
}
