package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceScoring;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.Team;
import org.ctc.domain.service.StatsSeasonService;
import org.ctc.sitegen.SiteProfileLinks;
import org.ctc.sitegen.SiteProperties;
import org.ctc.sitegen.SiteSlugger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SocialShareServiceTest {

	private final SiteProperties properties = new SiteProperties();
	private final StatsSeasonService seasons = mock(StatsSeasonService.class);
	private final SocialShareService service = new SocialShareService(new SocialCaptionService(),
			new SiteProfileLinks(properties, null, new SiteSlugger()), seasons);

	private Season season;
	private Matchday matchday;

	@BeforeEach
	void setUp() {
		properties.setPublicBaseUrl("https://example.org/ctc/");
		season = new Season("Spring Cup", 2027, 1);
		season.setId(UUID.randomUUID());
		matchday = new Matchday(new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.LEAGUE, 0), "Matchday 4", 4);
	}

	@Test
	void givenPublishedSeason_whenAnnouncing_thenPairingsRunByStartAndLinkTheMatchdayPage() {
		// given
		when(seasons.counted()).thenReturn(List.of(season));
		match("Test Late", "T-LAT", "Test Other", "T-OTH", Instant.parse("2027-01-15T21:00:00Z"));
		match("Test Early", "T-EAR", "Test Rival", "T-RIV", Instant.parse("2027-01-15T20:00:00Z"));
		match("Test Open", "T-OPN", "Test Free", "T-FRE", null);
		matchday.getMatches().add(bye());

		// when
		var view = service.matchdayAnnouncement(matchday);

		// then
		assertThat(view.available()).isTrue();
		assertThat(view.captions().shortText()).startsWith("Matchday 4 pairings are set: T-EAR vs T-RIV, T-LAT vs T-OTH, T-OPN vs T-FRE\n")
				.contains("https://example.org/ctc/season/" + new SiteSlugger().slugify(season.getDisplayLabel()) + "/matchday/matchday-4.html");
		assertThat(view.captions().longText()).contains("Test Early vs Test Rival · Fri, 15 Jan. 20:00 GMT\n")
				.contains("\nTest Open vs Test Free\n")
				.startsWith("Spring Cup (2027) · Matchday 4 pairings");
	}

	@Test
	void givenSeasonTheSiteDoesNotPublish_whenAnnouncing_thenTheTextsCarryNoLink() {
		// given
		when(seasons.counted()).thenReturn(List.of());
		match("Test Alpha", "T-ALF", "Test Bravo", "T-BRV", null);

		// when
		var view = service.matchdayAnnouncement(matchday);

		// then
		assertThat(view.captions().shortText()).as("the page would not exist").doesNotContain("https://");
	}

	@Test
	void givenOnlyByes_whenAnnouncing_thenNothingToShare() {
		// given
		matchday.getMatches().add(bye());

		// when / then
		assertThat(service.matchdayAnnouncement(matchday).available()).isFalse();
	}

	@Test
	void givenPlayedAndOpenPairings_whenSummarisingResults_thenOnlyPlayedOnesAreListed() {
		// given
		when(seasons.counted()).thenReturn(List.of(season));
		scored(match("Test Alpha", "T-ALF", "Test Bravo", "T-BRV", Instant.parse("2027-01-15T20:00:00Z")), 52, 38);
		match("Test Open", "T-OPN", "Test Free", "T-FRE", null);
		matchday.getMatches().add(bye());

		// when
		var view = service.matchdayResults(matchday);

		// then
		assertThat(view.available()).isTrue();
		assertThat(view.captions().shortText()).startsWith("Matchday 4 results: T-ALF 52:38 T-BRV\n");
		assertThat(view.captions().longText()).doesNotContain("Test Open");
	}

	@Test
	void givenNoPlayedPairing_whenSummarisingResults_thenNothingToShare() {
		// given
		match("Test Open", "T-OPN", "Test Free", "T-FRE", null);

		// when / then
		assertThat(service.matchdayResults(matchday).available()).isFalse();
		assertThat(service.matchResult(matchday.getMatches().getFirst()).available()).isFalse();
	}

	@Test
	void givenLevelScoreDecidedByTieBreak_whenAnnouncingTheMatch_thenTheTieBreakWinnerLeads() {
		// given
		when(seasons.counted()).thenReturn(List.of());
		var match = scored(match("Test Alpha", "T-ALF", "Test Bravo", "T-BRV", null), 45, 45);
		match.setTieBreakWinner(match.getAwayTeam());

		// when
		var view = service.matchResult(match);

		// then
		assertThat(view.captions().shortText()).isEqualTo("T-BRV beat T-ALF 45:45 on tie-break in Matchday 4\n#CTC #GT7 #SimRacing");
		assertThat(view.captions().longText()).contains("Test Alpha 45 : 45 Test Bravo (tie-break: Test Bravo)");
	}

	@Test
	void givenWalkover_whenSummarisingResults_thenOfficialScoresAndTheForfeitAreShown() {
		// given
		when(seasons.counted()).thenReturn(List.of());
		matchday.getPhase().setRaceScoring(new RaceScoring("Test Scoring", "15,12,10,8,6,4,2,1", "", 0));
		var match = match("Test Alpha", "T-ALF", "Test Bravo", "T-BRV", null);
		match.setWalkoverTeam(match.getAwayTeam());

		// when
		var results = service.matchdayResults(matchday);
		var single = service.matchResult(match);

		// then
		assertThat(results.captions().longText()).contains("Test Alpha 55 : 0 Test Bravo (walkover)");
		assertThat(results.captions().shortText()).startsWith("Matchday 4 results: T-ALF 55:0 T-BRV (w/o)\n");
		assertThat(single.captions().shortText()).startsWith("T-ALF win against T-BRV by walkover in Matchday 4\n");
	}

	private Match scored(Match match, int home, int away) {
		match.setHomeScore(home);
		match.setAwayScore(away);
		return match;
	}

	private Match match(String home, String homeShort, String away, String awayShort, Instant start) {
		var match = new Match(matchday, team(home, homeShort), team(away, awayShort));
		var race = new Race();
		race.setDateTime(start);
		match.getRaces().add(race);
		matchday.getMatches().add(match);
		return match;
	}

	private static Team team(String name, String shortName) {
		var team = new Team(name, shortName);
		team.setId(UUID.randomUUID());
		return team;
	}

	private Match bye() {
		var match = new Match(matchday, new Team("Test Bye", "T-BYE"), null);
		match.setBye(true);
		return match;
	}
}
