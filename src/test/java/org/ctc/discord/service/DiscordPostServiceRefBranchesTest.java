package org.ctc.discord.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.TimeZone;
import java.util.UUID;
import org.ctc.admin.service.LineupGraphicService;
import org.ctc.admin.service.LobbySettingsGraphicService;
import org.ctc.admin.service.MatchResultsGraphicService;
import org.ctc.admin.service.ProvisionalScoresGraphicService;
import org.ctc.admin.service.ResultsGraphicService;
import org.ctc.admin.service.SettingsGraphicService;
import org.ctc.admin.service.TeamCardService;
import org.ctc.discord.DiscordHostValidator;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.DiscordTimestamps;
import org.ctc.discord.DiscordWebhookClient;
import org.ctc.discord.dto.DiscordPostRef;
import org.ctc.discord.exception.DiscordApiExceptionMapper;
import org.ctc.discord.exception.DiscordTransientException;
import org.ctc.discord.dto.WebhookMessage;
import org.ctc.discord.dto.WebhookPayload;
import org.ctc.discord.model.DiscordPost;
import org.ctc.discord.model.DiscordPostType;
import org.ctc.discord.repository.DiscordPostRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class DiscordPostServiceRefBranchesTest {

	private static final String CHANNEL_ID = "chan-1";
	private static final String WEBHOOK_URL = "https://discord.com/api/webhooks/12345/abctoken";

	private DiscordWebhookClient webhookClient;
	private DiscordPostRepository repository;
	private DiscordPostService service;

	private final DiscordRestClient restClient = mock(DiscordRestClient.class);
	private final DiscordGlobalConfigService configs = mock(DiscordGlobalConfigService.class);
	private final org.ctc.admin.service.BroadcastGraphicService graphics = mock(org.ctc.admin.service.BroadcastGraphicService.class);
	private final Clock emojiClock = mock(Clock.class);
	private final org.ctc.discord.DiscordEmojiCache emojis = new org.ctc.discord.DiscordEmojiCache(emojiClock);

	@BeforeEach
	void setUp() throws Exception {
		TransactionSynchronizationManager.initSynchronization();
		webhookClient = mock(DiscordWebhookClient.class);
		repository = mock(DiscordPostRepository.class);
		DiscordHostValidator hostValidator = mock(DiscordHostValidator.class);
		service = new DiscordPostService(
				webhookClient,
				restClient,
				repository,
				hostValidator,
				configs,
				Clock.fixed(Instant.parse("2026-07-01T18:00:00Z"), ZoneOffset.UTC),
				mock(TeamCardService.class),
				mock(SeasonTeamRepository.class),
				mock(SettingsGraphicService.class),
				mock(LobbySettingsGraphicService.class),
				mock(LineupGraphicService.class),
				mock(RaceLineupRepository.class),
				mock(MatchResultsGraphicService.class),
				mock(ResultsGraphicService.class),
				mock(ProvisionalScoresGraphicService.class),
				mock(DiscordTimestamps.class, org.mockito.Mockito.RETURNS_SMART_NULLS),
				emojis,
				mock(org.ctc.admin.service.MatchdayResultsGraphicService.class),
				mock(org.ctc.admin.service.PowerRankingsGraphicService.class),
				graphics,
                mock(org.ctc.domain.service.PickPublicationService.class),
                mock(org.ctc.domain.repository.RaceRepository.class),
                mock(org.springframework.core.env.Environment.class), new com.fasterxml.jackson.databind.ObjectMapper(),
				"uploads");

		WebhookMessage msg = new WebhookMessage("msg-1", CHANNEL_ID);
		when(webhookClient.execute(any(), any(), any())).thenReturn(msg);
		when(repository.save(any(DiscordPost.class))).thenAnswer(inv -> inv.getArgument(0));
	}

	@AfterEach
	void endTransaction() {
		TransactionSynchronizationManager.clearSynchronization();
	}

	@Test
	void givenBerlinServer_whenPosting_thenStoreThePostTimeAsServerTimeLikeTheAuditColumns() throws Exception {
		// given
		var ref = new DiscordPostRef.MatchRef(UUID.randomUUID());
		when(repository.findByChannelIdAndPostTypeAndMatchId(any(), any(), any())).thenReturn(Optional.empty());
		var original = TimeZone.getDefault();
		try {
			TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"));

			// when
			var post = service.postOrEdit(CHANNEL_ID, WEBHOOK_URL, DiscordPostType.SCHEDULE, WebhookPayload.empty(), List.of(), ref);

			// then
			assertThat(post.getPostedAt()).as("18:00Z in summer").isEqualTo(LocalDateTime.of(2026, 7, 1, 20, 0));
		} finally {
			TimeZone.setDefault(original);
		}
	}

	@Test
	void givenFirstPostFails_whenItsOutcomeIsUnknown_thenOnlyThatAsksToCheckDiscordFirst() throws Exception {
		// given
		var ref = new DiscordPostRef.MatchRef(UUID.randomUUID());
		when(repository.findByChannelIdAndPostTypeAndMatchId(any(), any(), any())).thenReturn(Optional.empty());
		when(webhookClient.execute(any(), any(), any()))
				.thenThrow(new DiscordTransientException("lost answer", null))
				.thenThrow(new DiscordTransientException("rejected content", null, true));

		// when / then
		assertThatThrownBy(() -> service.postOrEdit(CHANNEL_ID, WEBHOOK_URL, DiscordPostType.SCHEDULE, WebhookPayload.empty(), List.of(), ref))
				.hasMessage(DiscordApiExceptionMapper.UNCONFIRMED_CREATION_MESSAGE).hasMessageContaining("may have accepted");
		assertThatThrownBy(() -> service.postOrEdit(CHANNEL_ID, WEBHOOK_URL, DiscordPostType.SCHEDULE, WebhookPayload.empty(), List.of(), ref))
				.hasMessage("rejected content");
	}

	@Test
	void givenExpiredEmojiCache_whenPosting_thenLoadTheGuildEmojiAndKeepTheOldTagWhenThatFails() throws Exception {
		// given
		var config = new org.ctc.discord.model.DiscordGlobalConfig();
		config.setGuildId("100000000000000557");
		config.setAnnouncementWebhookUrl("https://discord.com/api/webhooks/900000000000000557/test-token");
		config.setVsEmojiName("CTC");
		config.setMatchdayPairingsTemplate("Game On! {{ctcEmoji}}");
		when(configs.getOrInitialize()).thenReturn(config);
		when(graphics.matchdayPairings(any())).thenReturn(new byte[] {1});
		when(webhookClient.executeMultipart(any(), any(), any(), any())).thenReturn(new WebhookMessage("msg-emoji", CHANNEL_ID));
		var start = java.time.Instant.parse("2026-05-21T10:00:00Z");
		when(emojiClock.instant()).thenReturn(start);
		when(restClient.fetchGuildEmojis("100000000000000557")).thenReturn(java.util.Map.of("CTC", "<:CTC:42>"))
				.thenThrow(new DiscordTransientException("down", null));
		var matchday = matchday();

		// when / then
		assertThat(service.canPostMatchdayPairings(matchday, config).canPost()).isTrue();
		verify(restClient, org.mockito.Mockito.never().description("viewing the page must not call Discord")).fetchGuildEmojis(any());
		service.postMatchdayPairings(matchday);
		service.postMatchdayPairings(matchday);
		verify(restClient, org.mockito.Mockito.times(1).description("one read within the hour")).fetchGuildEmojis(any());
		when(emojiClock.instant()).thenReturn(start.plusSeconds(3600));
		service.postMatchdayPairings(matchday);
		verify(restClient, org.mockito.Mockito.times(2)).fetchGuildEmojis(any());
		var sent = org.mockito.ArgumentCaptor.forClass(WebhookPayload.class);
		verify(webhookClient, org.mockito.Mockito.times(3)).executeMultipart(any(), sent.capture(), any(), any());
		assertThat(sent.getAllValues()).extracting(WebhookPayload::content).containsOnly("Game On! <:CTC:42>");
	}

	private static org.ctc.domain.model.Matchday matchday() {
		var match = new org.ctc.domain.model.Match();
		match.setHomeTeam(new org.ctc.domain.model.Team());
		match.setAwayTeam(new org.ctc.domain.model.Team());
		var matchday = new org.ctc.domain.model.Matchday();
		matchday.setId(UUID.randomUUID());
		matchday.setLabel("Match Day 1");
		matchday.setPickDeadline(java.time.LocalDateTime.of(2026, 5, 20, 20, 0));
		matchday.setScheduledWeekend("22-24 May");
		matchday.setMatches(List.of(match));
		return matchday;
	}

	@Test
	void givenMatchRef_whenPostOrEdit_thenDispatchesToFindByMatchId() throws Exception {
		UUID matchId = UUID.randomUUID();
		when(repository.findByChannelIdAndPostTypeAndMatchId(
				eq(CHANNEL_ID), eq(DiscordPostType.MATCH_RESULTS), eq(matchId)))
				.thenReturn(Optional.empty());

		service.postOrEdit(CHANNEL_ID, WEBHOOK_URL, DiscordPostType.MATCH_RESULTS,
				WebhookPayload.empty(), List.of(), new DiscordPostRef.MatchRef(matchId));

		verify(repository).findByChannelIdAndPostTypeAndMatchId(CHANNEL_ID, DiscordPostType.MATCH_RESULTS, matchId);
	}

	@Test
	void givenRaceRef_whenPostOrEdit_thenDispatchesToFindByRaceId() throws Exception {
		UUID raceId = UUID.randomUUID();
		when(repository.findByChannelIdAndPostTypeAndRaceId(
				eq(CHANNEL_ID), eq(DiscordPostType.RACE_RESULTS), eq(raceId)))
				.thenReturn(Optional.empty());

		service.postOrEdit(CHANNEL_ID, WEBHOOK_URL, DiscordPostType.RACE_RESULTS,
				WebhookPayload.empty(), List.of(), new DiscordPostRef.RaceRef(raceId));

		verify(repository).findByChannelIdAndPostTypeAndRaceId(CHANNEL_ID, DiscordPostType.RACE_RESULTS, raceId);
	}

	@Test
	void givenSeasonRefWithNullPhase_whenPostOrEdit_thenDispatchesToPhaseIdIsNullLookup() throws Exception {
		UUID seasonId = UUID.randomUUID();
		when(repository.findByChannelIdAndPostTypeAndSeasonIdAndPhaseIdIsNull(
				eq(CHANNEL_ID), eq(DiscordPostType.STANDINGS), eq(seasonId)))
				.thenReturn(Optional.empty());

		service.postOrEdit(CHANNEL_ID, WEBHOOK_URL, DiscordPostType.STANDINGS,
				WebhookPayload.empty(), List.of(), new DiscordPostRef.SeasonRef(seasonId, null));

		verify(repository).findByChannelIdAndPostTypeAndSeasonIdAndPhaseIdIsNull(
				CHANNEL_ID, DiscordPostType.STANDINGS, seasonId);
	}

	@Test
	void givenMatchdayRef_whenPostOrEdit_thenDispatchesToFindByMatchdayId() throws Exception {
		UUID matchdayId = UUID.randomUUID();
		when(repository.findByChannelIdAndPostTypeAndMatchdayId(
				eq(CHANNEL_ID), eq(DiscordPostType.MATCHDAY_OVERVIEW), eq(matchdayId)))
				.thenReturn(Optional.empty());

		service.postOrEdit(CHANNEL_ID, WEBHOOK_URL, DiscordPostType.MATCHDAY_OVERVIEW,
				WebhookPayload.empty(), List.of(), new DiscordPostRef.MatchdayRef(matchdayId));

		verify(repository).findByChannelIdAndPostTypeAndMatchdayId(
				CHANNEL_ID, DiscordPostType.MATCHDAY_OVERVIEW, matchdayId);
	}

	@Test
	void givenNullThreadId_whenPostOrEditViaSixArgOverload_thenDelegatesWithoutCallingRestClient() throws Exception {
		UUID matchId = UUID.randomUUID();
		when(repository.findByChannelIdAndPostTypeAndMatchId(any(), any(), any()))
				.thenReturn(Optional.empty());

		service.postOrEdit(CHANNEL_ID, WEBHOOK_URL, DiscordPostType.MATCH_RESULTS,
				WebhookPayload.empty(), List.of(), new DiscordPostRef.MatchRef(matchId));

		verify(webhookClient).execute(eq(WEBHOOK_URL), any(WebhookPayload.class), eq((String) null));
	}
}
