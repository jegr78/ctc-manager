package org.ctc.discord.service;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.ctc.TestHelper;
import org.ctc.admin.service.BroadcastGraphicService;
import org.ctc.admin.service.TeamCardService;
import org.ctc.discord.DiscordTimestamps;
import org.ctc.discord.event.ChannelCreatedEvent;
import org.ctc.discord.event.MatchScheduleFieldsChangedEvent;
import org.ctc.discord.exception.DiscordApiException;
import org.ctc.discord.model.DiscordPost;
import org.ctc.discord.model.DiscordPostType;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.discord.repository.DiscordPostRepository;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@ActiveProfiles("dev")
@Tag("integration")
class DiscordPostConcurrencyIT {

	private static final String WEBHOOK_PATH = "/webhooks/99801/tok-concurrent";

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance().options(options().dynamicPort()).build();

	@DynamicPropertySource
	static void overrideDiscordConfig(DynamicPropertyRegistry registry) {
		registry.add("app.discord.base-url", () -> wm.baseUrl() + "/api/v10");
		registry.add("app.discord.bot-token", () -> "test-bot-token");
		registry.add("app.discord.allowed-hosts", () -> "discord.com,localhost,127.0.0.1");
	}

	@Autowired
	DiscordPostService service;

	@Autowired
	DiscordPostRepository posts;

	@Autowired
	DiscordGlobalConfigService globalConfigService;

	@Autowired
	DiscordGlobalConfigRepository globalConfigRepository;

	@Autowired
	TestHelper helper;

	@Autowired
	MatchRepository matches;

	@Autowired
	MatchdayRepository matchdays;

	@Autowired
	RaceRepository races;

	@Autowired
	TransactionTemplate tx;

	@Autowired
	SeasonTeamRepository seasonTeams;

	@Autowired
	DiscordAutoPostListener listener;

	@Value("${app.upload-dir}")
	String uploadDir;

	@MockitoSpyBean
	DiscordTimestamps timestamps;

	@MockitoBean
	BroadcastGraphicService broadcastGraphics;

	@MockitoBean
	TeamCardService teamCards;

	private String previousWebhook;
	private Matchday matchday;

	@BeforeEach
	void seed() {
		previousWebhook = globalConfigService.getOrInitialize().getAnnouncementWebhookUrl();
		setWebhook(wm.baseUrl() + WEBHOOK_PATH);
		matchday = tx.execute(status -> {
			String suffix = UUID.randomUUID().toString().substring(0, 6);
			var season = helper.createSeason("Test-Concurrent-Post " + suffix);
			var day = helper.createMatchdayInRegularPhase(season, "Match Day " + suffix, 0);
			var match = helper.createMatch(day, helper.createTeam("T-Post-Home-" + suffix, "tph" + suffix),
					helper.createTeam("T-Post-Away-" + suffix, "tpa" + suffix));
			var race = helper.createRace(day, match);
			race.setDateTime(Instant.parse("2026-05-30T19:00:00Z"));
			races.save(race);
			match.getRaces().add(race);
			matches.save(match);
			day.getMatches().add(match);
			return matchdays.save(day);
		});
	}

	@AfterEach
	void restoreConfig() {
		posts.deleteAll(posts.findAll().stream().filter(row -> "99801".equals(row.getWebhookId())).toList());
		setWebhook(previousWebhook);
		helper.deleteCreated();
	}

	@Test
	void givenTwoSubmitsOfTheSamePost_whenBothHaveRenderedBeforeEitherSends_thenTheSecondEditsTheFirstMessage()
			throws Exception {
		// given
		wm.stubFor(post(urlPathEqualTo(WEBHOOK_PATH))
				.willReturn(okJson("{\"id\":\"msg-one\",\"channel_id\":\"99801\"}").withFixedDelay(500)));
		wm.stubFor(patch(urlPathEqualTo(WEBHOOK_PATH + "/messages/msg-one"))
				.willReturn(okJson("{\"id\":\"msg-one\",\"channel_id\":\"99801\"}")));
		var bothRendered = new CyclicBarrier(2);
		when(broadcastGraphics.matchdaySchedule(any(Matchday.class))).thenAnswer(call -> {
			bothRendered.await(15, TimeUnit.SECONDS);
			return new byte[] {1};
		});

		// when
		try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
			var first = workers.submit(() -> service.postMatchdaySchedule(matchday));
			var second = workers.submit(() -> service.postMatchdaySchedule(matchday));
			first.get(30, TimeUnit.SECONDS);
			second.get(30, TimeUnit.SECONDS);
		}

		// then
		wm.verify(1, postRequestedFor(urlPathEqualTo(WEBHOOK_PATH)));
		wm.verify(1, patchRequestedFor(urlPathEqualTo(WEBHOOK_PATH + "/messages/msg-one")));
		assertThat(posts.findByChannelIdAndPostTypeAndMatchdayId("99801", DiscordPostType.MATCHDAY_SCHEDULE,
				matchday.getId())).as("the one stored post").isPresent();
	}

	@Test
	void givenMessageDeletedInDiscord_whenTwoSubmitsRepostIt_thenOnlyOneNewMessageAppears() throws Exception {
		// given
		var stale = deletedMessage("99801", DiscordPostType.MATCHDAY_SCHEDULE);
		stale.setMatchdayId(matchday.getId());
		posts.save(stale);
		wm.stubFor(patch(urlPathEqualTo(WEBHOOK_PATH + "/messages/msg-gone")).willReturn(aResponse().withStatus(404)
				.withHeader("Content-Type", "application/json").withBody("{\"message\":\"Unknown Message\",\"code\":10008}")));
		wm.stubFor(post(urlPathEqualTo(WEBHOOK_PATH))
				.willReturn(okJson("{\"id\":\"msg-new\",\"channel_id\":\"99801\"}").withFixedDelay(500)));
		wm.stubFor(patch(urlPathEqualTo(WEBHOOK_PATH + "/messages/msg-new"))
				.willReturn(okJson("{\"id\":\"msg-new\",\"channel_id\":\"99801\"}")));
		var bothRendered = new CyclicBarrier(2);
		when(broadcastGraphics.matchdaySchedule(any(Matchday.class))).thenAnswer(call -> {
			bothRendered.await(15, TimeUnit.SECONDS);
			return new byte[] {1};
		});

		// when
		try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
			var first = workers.submit(() -> service.postMatchdaySchedule(matchday));
			var second = workers.submit(() -> service.postMatchdaySchedule(matchday));
			first.get(30, TimeUnit.SECONDS);
			second.get(30, TimeUnit.SECONDS);
		}

		// then
		wm.verify(1, postRequestedFor(urlPathEqualTo(WEBHOOK_PATH)));
		wm.verify(1, patchRequestedFor(urlPathEqualTo(WEBHOOK_PATH + "/messages/msg-gone")));
		wm.verify(1, patchRequestedFor(urlPathEqualTo(WEBHOOK_PATH + "/messages/msg-new")));
		assertThat(posts.findByChannelIdAndPostTypeAndMatchdayId("99801", DiscordPostType.MATCHDAY_SCHEDULE,
				matchday.getId()).map(DiscordPost::getMessageId)).as("the one stored post").contains("msg-new");
	}

	@Test
	void givenMessageDeletedInDiscord_whenTwoAutomaticEditsFindItsPost_thenNeitherSendsANewMessage() throws Exception {
		// given
		UUID matchId = matchWithChannel();
		var stale = deletedMessage("chan-cards", DiscordPostType.SCHEDULE);
		stale.setMatchId(matchId);
		posts.save(stale);
		wm.stubFor(patch(urlPathEqualTo(WEBHOOK_PATH + "/messages/msg-gone")).willReturn(aResponse().withStatus(404)
				.withHeader("Content-Type", "application/json").withBody("{\"message\":\"Unknown Message\",\"code\":10008}")));
		wm.stubFor(post(urlPathEqualTo(WEBHOOK_PATH))
				.willReturn(okJson("{\"id\":\"msg-unwanted\",\"channel_id\":\"99801\"}")));
		var bothFoundThePost = new CyclicBarrier(2);
		doAnswer(call -> {
			bothFoundThePost.await(15, TimeUnit.SECONDS);
			return call.callRealMethod();
		}).when(timestamps).longDateTime(any(Instant.class));

		// when
		try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
			var first = workers.submit(() -> listener.onScheduleFieldsChanged(new MatchScheduleFieldsChangedEvent(matchId)));
			var second = workers.submit(() -> listener.onScheduleFieldsChanged(new MatchScheduleFieldsChangedEvent(matchId)));
			first.get(30, TimeUnit.SECONDS);
			second.get(30, TimeUnit.SECONDS);
		}

		// then
		wm.verify(1, patchRequestedFor(urlPathEqualTo(WEBHOOK_PATH + "/messages/msg-gone")));
		wm.verify(0, postRequestedFor(urlPathEqualTo(WEBHOOK_PATH)));
		assertThat(posts.findByChannelIdAndPostTypeAndMatchId("chan-cards", DiscordPostType.SCHEDULE, matchId)).isEmpty();
	}

	private static DiscordPost deletedMessage(String channelId, DiscordPostType type) {
		var stale = new DiscordPost();
		stale.setChannelId(channelId);
		stale.setMessageId("msg-gone");
		stale.setWebhookId("99801");
		stale.setWebhookToken("tok-concurrent");
		stale.setPostType(type);
		stale.setPostedAt(LocalDateTime.of(2026, 5, 1, 12, 0));
		return stale;
	}

	@Test
	void givenAutoPostReadTheMatchBeforeAManualPostCommits_whenItSends_thenItEditsTheManualMessage() throws Exception {
		// given
		wm.stubFor(post(urlPathEqualTo(WEBHOOK_PATH))
				.willReturn(okJson("{\"id\":\"msg-cards\",\"channel_id\":\"99801\"}")));
		wm.stubFor(patch(urlPathEqualTo(WEBHOOK_PATH + "/messages/msg-cards"))
				.willReturn(okJson("{\"id\":\"msg-cards\",\"channel_id\":\"99801\"}")));
		UUID matchId = matchWithChannel();
		var listenerHasRead = new CountDownLatch(1);
		var manualPostDone = new CountDownLatch(1);
		var listenerThread = new AtomicReference<Thread>();
		when(teamCards.cardExists(any())).thenAnswer(call -> {
			if (Thread.currentThread() == listenerThread.get()) {
				listenerHasRead.countDown();
				assertThat(manualPostDone.await(15, TimeUnit.SECONDS)).as("manual post finished").isTrue();
			}
			return true;
		});
		Path card = Files.createDirectories(Path.of(uploadDir)).resolve("test-concurrent-card.png");
		Files.write(card, new byte[] {1});
		when(teamCards.getCardPath(any())).thenReturn("/uploads/" + card.getFileName());
		org.mockito.Mockito.when(teamCards.cardBeforeMatch(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(new byte[] {1});

		// when
		try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
			var automatic = workers.submit(() -> {
				listenerThread.set(Thread.currentThread());
				listener.onChannelCreated(new ChannelCreatedEvent(matchId));
			});
			assertThat(listenerHasRead.await(15, TimeUnit.SECONDS)).as("the listener opened its transaction").isTrue();
			tx.executeWithoutResult(status -> {
				try {
					service.postTeamCards(matches.findById(matchId).orElseThrow());
				} catch (DiscordApiException e) {
					throw new IllegalStateException(e);
				}
			});
			manualPostDone.countDown();
			automatic.get(30, TimeUnit.SECONDS);
		} finally {
			manualPostDone.countDown();
			Files.delete(card);
		}

		// then
		wm.verify(1, postRequestedFor(urlPathEqualTo(WEBHOOK_PATH)));
		wm.verify(1, patchRequestedFor(urlPathEqualTo(WEBHOOK_PATH + "/messages/msg-cards")));
		assertThat(posts.findByChannelIdAndPostTypeAndMatchId("chan-cards", DiscordPostType.TEAM_CARDS, matchId))
				.as("the one stored post").isPresent();
	}

	private UUID matchWithChannel() {
		return tx.execute(status -> {
			var match = matches.findByMatchdayId(matchday.getId()).getFirst();
			match.setDiscordChannelId("chan-cards");
			match.setDiscordChannelWebhookUrl(wm.baseUrl() + WEBHOOK_PATH);
			var season = match.getMatchday().getSeason();
			seasonTeams.save(new SeasonTeam(season, match.getHomeTeam()));
			seasonTeams.save(new SeasonTeam(season, match.getAwayTeam()));
			return matches.save(match).getId();
		});
	}

	private void setWebhook(String url) {
		var config = globalConfigService.getOrInitialize();
		config.setAnnouncementWebhookUrl(url);
		globalConfigRepository.save(config);
	}
}
