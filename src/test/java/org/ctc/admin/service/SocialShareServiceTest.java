package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.ctc.admin.service.PowerRankingOrder.RankedSeasonTeam;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceScoring;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.ctc.domain.service.StandingsService.TeamStanding;
import org.ctc.domain.service.StatsSeasonService;
import org.ctc.sitegen.SiteProfileLinks;
import org.ctc.sitegen.SiteProperties;
import org.ctc.sitegen.SiteSlugger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SocialShareServiceTest {

	private final SiteProperties properties = new SiteProperties();
	private final StatsSeasonService seasons = mock(StatsSeasonService.class);
	private final PowerRankingOrder powerRankingOrder = mock(PowerRankingOrder.class);
	private final SocialShareService service = new SocialShareService(new SocialCaptionService(),
			new SiteProfileLinks(properties, null, new SiteSlugger()), seasons, powerRankingOrder);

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
	void givenPairingWithoutOpponent_whenAnnouncing_thenOnlyCompletePairingsAreListed() {
		// given
		when(seasons.counted()).thenReturn(List.of());
		match("Test Alpha", "T-ALF", "Test Bravo", "T-BRV", null);
		matchday.getMatches().add(withoutOpponent());

		// when
		var view = service.matchdayAnnouncement(matchday);

		// then
		assertThat(view.captions().shortText()).as("the pairing without an opponent is left out")
				.startsWith("Matchday 4 pairings are set: T-ALF vs T-BRV\n");
	}

	@Test
	void givenOnlyAPairingWithoutOpponent_whenAnnouncing_thenNothingToShare() {
		// given
		matchday.getMatches().add(withoutOpponent());

		// when / then
		assertThat(service.matchdayAnnouncement(matchday).available()).as("no complete pairing").isFalse();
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

	@Test
	void givenRegularPhase_whenSharingStandings_thenTheTableAndTheStandingsPageAreUsed() {
		// given
		when(seasons.counted()).thenReturn(List.of(season));
		var phase = matchday.getPhase();
		phase.setId(UUID.randomUUID());
		var leader = new TeamStanding(team("Test Alpha", "T-ALF"));
		leader.addWin();
		leader.addMatchPoints(3);

		// when
		var view = service.standings(phase, List.of(leader));

		// then
		assertThat(view.available()).isTrue();
		assertThat(view.captions().longText()).contains("1. Test Alpha · 3 pts (1-0-0)")
				.contains("https://example.org/ctc/season/" + new SiteSlugger().slugify(season.getDisplayLabel()) + "/standings.html");
	}

	@Test
	void givenPlayoffPhaseOrEmptyTable_whenSharingStandings_thenNothingToShare() {
		// given
		var leader = new TeamStanding(team("Test Alpha", "T-ALF"));

		// when / then
		assertThat(service.standings(new SeasonPhase(season, PhaseType.PLAYOFF, PhaseLayout.LEAGUE, 1), List.of(leader)).available()).isFalse();
		assertThat(service.standings(null, List.of(leader)).available()).isFalse();
		assertThat(service.standings(matchday.getPhase(), List.of()).available()).isFalse();
	}

	@Test
	void givenSubmittedOrder_whenSharingRankings_thenTextsKeepTheRanksTheGraphicShows() {
		// given
		var alpha = team("Test Alpha", "T-ALF");
		var bravo = team("Test Bravo", "T-BRV");
		var order = List.of(bravo.getId(), UUID.randomUUID(), alpha.getId());
		when(powerRankingOrder.resolve(2027, 1, order)).thenReturn(List.of(
				new RankedSeasonTeam(1, new SeasonTeam(season, bravo)), new RankedSeasonTeam(3, new SeasonTeam(season, alpha))));

		// when
		var view = service.powerRankings(2027, 1, "Week 3", order);

		// then
		assertThat(view.captions().shortText()).as("a team left out keeps its gap, like the graphic")
				.startsWith("Power Rankings 2027 · Week 3: 1. T-BRV, 3. T-ALF\n");
	}

	@Test
	void givenNoTeamOfTheSeasonGroup_whenSharingRankings_thenNothingToShare() {
		// given
		when(powerRankingOrder.resolve(2027, 1, List.of())).thenReturn(List.of());

		// when / then
		assertThat(service.powerRankings(2027, 1, "", List.of()).available()).isFalse();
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

	private Match withoutOpponent() {
		return new Match(matchday, team("Test Lone", "T-LON"), null);
	}

	private Match bye() {
		var match = new Match(matchday, new Team("Test Bye", "T-BYE"), null);
		match.setBye(true);
		return match;
	}
}
