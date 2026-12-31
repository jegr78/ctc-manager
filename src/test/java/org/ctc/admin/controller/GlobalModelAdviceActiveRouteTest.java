package org.ctc.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.servlet.http.HttpServletRequest;
import org.ctc.admin.service.RosterRequestAdminService;
import org.ctc.domain.service.TeamSignupDecisionService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class GlobalModelAdviceActiveRouteTest {

	private final TeamSignupDecisionService signups = mock(TeamSignupDecisionService.class);
	private final RosterRequestAdminService rosterRequests = mock(RosterRequestAdminService.class);
	private final GlobalModelAdvice advice = new GlobalModelAdvice(signups, rosterRequests);

	@ParameterizedTest
	@CsvSource({
			"/admin/seasons,seasons",
			"/admin/seasons/abc-def,seasons",
			"/admin/seasons/abc/phases,seasons",
			"/admin/matchdays,matchdays",
            "/admin/swiss-rounds,matchdays",
            "/admin/swiss-rounds/edit,matchdays",
			"/admin/matchday-picks,matchdays",
			"/admin/matchday-picks/abc/correction,matchdays",
			"/admin/matchdays/123/pairings,matchdays",
			"/admin/matches,matchdays",
			"/admin/matches/abc-def,matchdays",
			"/admin/races,races",
			"/admin/recorded-incidents/abc/edit,races",
			"/admin/playoffs,playoffs",
			"/admin/playoff-matchups/abc,playoffs",
			"/admin/signups,signups",
			"/admin/signups/abc-def,signups",
			"/admin/roster-requests,roster-requests",
			"/admin/roster-requests/abc/approve,roster-requests",
			"/admin/teams,teams",
			"/admin/teams/abc-def,teams",
			"/admin/drivers,drivers",
			"/admin/drivers/import,drivers",
			"/admin/cars,cars",
			"/admin/tracks,tracks",
			"/admin/race-scorings,race-scorings",
			"/admin/match-scorings,match-scorings",
			"/admin/standings,standings",
			"/admin/tools/power-rankings,power-rankings",
			"/admin/tools/team-cards,team-cards",
			"/admin/tools/template-editors,template-editors",
			"/admin/community-links,community-links",
			"/admin/community-links/abc/edit,community-links",
			"/admin/import,import",
			"/admin/gt7-sync,gt7-sync",
			"/admin/backup,backup",
			"/admin/data-audit,data-audit",
			"/admin/discord-config,discord-config",
			"/admin/discord-config/save,discord-config",
			"/admin/discord/posts,discord-posts",
			"/admin/discord/posts/filter,discord-posts",
			"/admin/racecast,racecast",
			"/admin/racecast/keys/abc/revoke,racecast"
	})
	void givenAdminUri_whenActiveRoute_thenReturnsExpectedKey(String uri, String expected) {
		assertThat(advice.activeRoute(requestWith(uri))).isEqualTo(expected);
	}

	@Test
	void givenGenerateUri_whenActiveRoute_thenIdentifiesGenerationPage() {
		assertThat(advice.activeRoute(requestWith("/admin/generate"))).isEqualTo("generate");
	}

	@Test
	void givenNonAdminUri_whenActiveRoute_thenReturnsNull() {
		assertThat(advice.activeRoute(requestWith("/public"))).isNull();
		assertThat(advice.activeRoute(requestWith("/"))).isNull();
	}

	@Test
	void givenTeamCardsBeforeTeams_whenActiveRoute_thenReturnsTeamCardsNotTeams() {
		assertThat(advice.activeRoute(requestWith("/admin/tools/team-cards"))).isEqualTo("team-cards");
	}

	@Test
	void givenDiscordConfigBeforeDiscordPosts_whenActiveRoute_thenReturnsDiscordConfig() {
		assertThat(advice.activeRoute(requestWith("/admin/discord-config"))).isEqualTo("discord-config");
	}

	@Test
	void givenNullUri_whenActiveRoute_thenReturnsNull() {
		HttpServletRequest req = mock(HttpServletRequest.class);
		when(req.getRequestURI()).thenReturn(null);
		assertThat(advice.activeRoute(req)).isNull();
	}

	@Test
	void givenAdminPage_whenItShowsTheOpenSignups_thenTheyAreCountedOnceAndNotBefore() {
		// given
		when(signups.openCount()).thenReturn(3L);

		// when
		var count = advice.openSignups(requestWith("/admin/teams"));

		// then
		verifyNoInteractions(signups);
		assertThat(count.getValue()).isEqualTo(3L);
		assertThat(count.getValue()).isEqualTo(3L);
		verify(signups, times(1)).openCount();
	}

	@Test
	void givenAdminPage_whenItShowsTheOpenRosterRequests_thenTheyAreCountedOnceAndNotBefore() {
		// given
		when(rosterRequests.openCount()).thenReturn(2L);

		// when
		var count = advice.openRosterRequests(requestWith("/admin/teams"));

		// then
		verifyNoInteractions(rosterRequests);
		assertThat(count.getValue()).isEqualTo(2L);
		assertThat(count.getValue()).isEqualTo(2L);
		verify(rosterRequests, times(1)).openCount();
	}

	@ParameterizedTest
	@ValueSource(strings = {"/", "/live/token", "/signup/state", "/error", "/admin/access-denied"})
	void givenPublicOrErrorPage_whenPreparingTheModel_thenThereIsNoCountOfSignupsOrRosterRequests(String uri) {
		// when / then
		assertThat(advice.openSignups(requestWith(uri))).isNull();
		assertThat(advice.openRosterRequests(requestWith(uri))).isNull();
	}

	private static HttpServletRequest requestWith(String uri) {
		HttpServletRequest req = mock(HttpServletRequest.class);
		when(req.getRequestURI()).thenReturn(uri);
		return req;
	}
}
