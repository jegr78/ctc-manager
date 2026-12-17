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

	private void match(String home, String homeShort, String away, String awayShort, Instant start) {
		var match = new Match(matchday, new Team(home, homeShort), new Team(away, awayShort));
		var race = new Race();
		race.setDateTime(start);
		match.getRaces().add(race);
		matchday.getMatches().add(match);
	}

	private Match bye() {
		var match = new Match(matchday, new Team("Test Bye", "T-BYE"), null);
		match.setBye(true);
		return match;
	}
}
