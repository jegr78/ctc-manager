package org.ctc.discord.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.RETURNS_SMART_NULLS;
import static org.mockito.Mockito.mock;

import java.time.temporal.ChronoUnit;
import java.time.Instant;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.UUID;
import org.ctc.admin.dto.MatchPreviewPreFlightResult;
import org.ctc.admin.service.LineupGraphicService;
import org.ctc.admin.service.LobbySettingsGraphicService;
import org.ctc.admin.service.MatchResultsGraphicService;
import org.ctc.admin.service.MatchdayResultsGraphicService;
import org.ctc.admin.service.PowerRankingsGraphicService;
import org.ctc.admin.service.ProvisionalScoresGraphicService;
import org.ctc.admin.service.ResultsGraphicService;
import org.ctc.admin.service.SettingsGraphicService;
import org.ctc.admin.service.TeamCardService;
import org.ctc.discord.DiscordEmojiCache;
import org.ctc.discord.DiscordHostValidator;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.DiscordTimestamps;
import org.ctc.discord.DiscordWebhookClient;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.repository.DiscordPostRepository;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DiscordPostServiceByeMatchdayGuardTest {

	private DiscordPostService service;

	@BeforeEach
	void setUp() {
		service = new DiscordPostService(
				mock(DiscordWebhookClient.class),
				mock(DiscordRestClient.class),
				mock(DiscordPostRepository.class),
				mock(DiscordHostValidator.class),
				mock(DiscordGlobalConfigService.class),
				Clock.systemUTC(),
				mock(TeamCardService.class),
				mock(SeasonTeamRepository.class),
				mock(SettingsGraphicService.class),
				mock(LobbySettingsGraphicService.class),
				mock(LineupGraphicService.class),
				mock(RaceLineupRepository.class),
				mock(MatchResultsGraphicService.class),
				mock(ResultsGraphicService.class),
				mock(ProvisionalScoresGraphicService.class),
				mock(DiscordTimestamps.class, RETURNS_SMART_NULLS),
				mock(DiscordEmojiCache.class, RETURNS_SMART_NULLS),
				mock(MatchdayResultsGraphicService.class),
				mock(PowerRankingsGraphicService.class),
				mock(org.ctc.admin.service.BroadcastGraphicService.class),
                mock(org.ctc.domain.service.PickPublicationService.class),
                mock(org.ctc.domain.repository.RaceRepository.class),
                mock(org.springframework.core.env.Environment.class), new com.fasterxml.jackson.databind.ObjectMapper(),
				"uploads");
	}

	private static Team team(String shortName) {
		Team t = new Team();
		t.setShortName(shortName);
		return t;
	}

	private static Matchday baseMatchday() {
		Matchday md = new Matchday();
		md.setId(UUID.randomUUID());
		md.setLabel("Match Day 1");
		md.setPickDeadline(LocalDateTime.now().plusDays(7));
		md.setScheduledWeekend("22-24 May");
		md.setMatches(new ArrayList<>());
		return md;
	}

	private static Match regularMatchWithRaceTime(Matchday md, String homeShort, String awayShort) {
		Match m = new Match();
		m.setId(UUID.randomUUID());
		m.setMatchday(md);
		m.setHomeTeam(team(homeShort));
		m.setAwayTeam(team(awayShort));
		m.setBye(false);
		Race r = new Race();
		r.setMatch(m);
		r.setMatchday(md);
		r.setDateTime(Instant.now().plus(7, ChronoUnit.DAYS));
		m.getRaces().add(r);
		return m;
	}

	private static Match byeMatch(Matchday md, String homeShort) {
		Match m = new Match();
		m.setId(UUID.randomUUID());
		m.setMatchday(md);
		m.setHomeTeam(team(homeShort));
		m.setAwayTeam(null);
		m.setBye(true);
		return m;
	}

	private static DiscordGlobalConfig configWithWebhook() {
		DiscordGlobalConfig c = new DiscordGlobalConfig();
		c.setAnnouncementWebhookUrl("https://discord.com/api/webhooks/1/tok");
		return c;
	}

	private static final String NO_NON_BYE_MATCH_REASON = "Add at least one non-bye match to the matchday first";

	@Test
	void givenEmptyMatchday_whenCanPostMatchdayPairings_thenFalseWithNonByeReason() {
		// given
		Matchday md = baseMatchday();
		DiscordGlobalConfig cfg = configWithWebhook();

		// when
		MatchPreviewPreFlightResult result = service.canPostMatchdayPairings(md, cfg);

		// then
		assertThat(result.canPost()).isFalse();
		assertThat(result.disabledReason()).isEqualTo(NO_NON_BYE_MATCH_REASON);
	}

	@Test
	void givenEmptyMatchday_whenCanPostMatchdaySchedule_thenFalseWithNonByeReason() {
		// given
		Matchday md = baseMatchday();
		DiscordGlobalConfig cfg = configWithWebhook();

		// when
		MatchPreviewPreFlightResult result = service.canPostMatchdaySchedule(md, cfg);

		// then
		assertThat(result.canPost()).isFalse();
		assertThat(result.disabledReason()).isEqualTo(NO_NON_BYE_MATCH_REASON);
	}

	@Test
	void givenScheduledMatchWithoutOpponent_whenCanPostMatchdaySchedule_thenAsksForTeams() {
		// given
		Matchday md = baseMatchday();
		Match open = regularMatchWithRaceTime(md, "T-ALF", "T-BRV");
		open.setAwayTeam(null);
		md.getMatches().add(open);

		// when
		MatchPreviewPreFlightResult result = service.canPostMatchdaySchedule(md, configWithWebhook());

		// then
		assertThat(result.disabledReason()).as("the graphic would leave the pairing out")
				.isEqualTo("Assign teams to all matches first");
	}

	@Test
	void givenMatchWithoutOpponent_whenCanPostMatchPreview_thenAsksForTeams() {
		// given
		Match open = regularMatchWithRaceTime(baseMatchday(), "T-ALF", "T-BRV");
		open.setAwayTeam(null);

		// when
		MatchPreviewPreFlightResult result = service.canPostMatchPreview(open);

		// then
		assertThat(result.disabledReason()).as("a preview names both teams").isEqualTo("Assign both teams first");
	}

	@Test
	void givenMatchWithoutOpponent_whenPostTeamCards_thenRejectedWithReason() {
		// given
		Match open = regularMatchWithRaceTime(baseMatchday(), "T-ALF", "T-BRV");
		open.setAwayTeam(null);

		// when / then
		assertThatThrownBy(() -> service.postTeamCards(open)).as("there is only one card")
				.isInstanceOf(org.ctc.domain.exception.BusinessRuleException.class)
				.hasMessageContaining("Assign both teams first");
	}

	@Test
	void givenAllByeMatchday_whenCanPostMatchdayPairings_thenFalseWithNonByeReason() {
		// given
		Matchday md = baseMatchday();
		md.getMatches().add(byeMatch(md, "T-A"));
		md.getMatches().add(byeMatch(md, "T-B"));
		DiscordGlobalConfig cfg = configWithWebhook();

		// when
		MatchPreviewPreFlightResult result = service.canPostMatchdayPairings(md, cfg);

		// then
		assertThat(result.canPost()).isFalse();
		assertThat(result.disabledReason()).isEqualTo(NO_NON_BYE_MATCH_REASON);
	}

	@Test
	void givenAllByeMatchday_whenCanPostMatchdaySchedule_thenFalseWithNonByeReason() {
		// given
		Matchday md = baseMatchday();
		md.getMatches().add(byeMatch(md, "T-A"));
		md.getMatches().add(byeMatch(md, "T-B"));
		DiscordGlobalConfig cfg = configWithWebhook();

		// when
		MatchPreviewPreFlightResult result = service.canPostMatchdaySchedule(md, cfg);

		// then
		assertThat(result.canPost()).isFalse();
		assertThat(result.disabledReason()).isEqualTo(NO_NON_BYE_MATCH_REASON);
	}

	@Test
	void givenMixedByeAndRegularMatchday_whenCanPostMatchdayPairings_thenTrue() {
		// given
		Matchday md = baseMatchday();
		md.getMatches().add(regularMatchWithRaceTime(md, "T-H1", "T-A1"));
		md.getMatches().add(byeMatch(md, "T-H2"));
		DiscordGlobalConfig cfg = configWithWebhook();

		// when
		MatchPreviewPreFlightResult result = service.canPostMatchdayPairings(md, cfg);

		// then
		assertThat(result.canPost()).as(result.disabledReason()).isTrue();
	}

	@Test
	void givenMixedByeAndRegularMatchday_whenCanPostMatchdaySchedule_thenTrue() {
		// given
		Matchday md = baseMatchday();
		md.getMatches().add(regularMatchWithRaceTime(md, "T-H1", "T-A1"));
		md.getMatches().add(byeMatch(md, "T-H2"));
		DiscordGlobalConfig cfg = configWithWebhook();

		// when
		MatchPreviewPreFlightResult result = service.canPostMatchdaySchedule(md, cfg);

		// then
		assertThat(result.canPost()).as(result.disabledReason()).isTrue();
	}
}
