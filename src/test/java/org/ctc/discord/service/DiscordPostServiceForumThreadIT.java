package org.ctc.discord.service;

import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.aMultipart;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.util.List;
import org.ctc.TestHelper;
import org.ctc.admin.service.ResultsGraphicService;
import org.ctc.discord.dto.DiscordPostRef;
import org.ctc.discord.dto.NamedAttachment;
import org.ctc.discord.dto.WebhookPayload;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.model.DiscordPost;
import org.ctc.discord.model.DiscordPostType;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.discord.repository.DiscordPostRepository;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.SeasonRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class DiscordPostServiceForumThreadIT {

	private static final byte[] PNG_BYTES = new byte[] {
			(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
	};
	private static final String THREAD_ID = "444444444444444444";

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(options().dynamicPort())
			.build();

	@DynamicPropertySource
	static void overrideDiscordConfig(DynamicPropertyRegistry registry) {
		registry.add("app.discord.base-url", () -> wm.baseUrl() + "/api/v10");
		registry.add("app.discord.bot-token", () -> "test-bot-token");
		registry.add("app.discord.allowed-hosts", () -> "discord.com,localhost,127.0.0.1");
		registry.add("app.discord.rate-limit.jitter-ms", () -> "0");
		registry.add("app.discord.rate-limit.fivexx-backoff-ms", () -> "10,10,10");
	}

	@Autowired
	DiscordPostService service;

	@Autowired
	TestHelper helper;

	@Autowired
	SeasonRepository seasonRepository;

	@Autowired
	DiscordGlobalConfigRepository configRepository;

	@Autowired
	DiscordPostRepository discordPostRepository;

	@MockitoBean
	ResultsGraphicService resultsGraphicService;

	@BeforeEach
	void resetState() throws Exception {
		wm.resetAll();
		discordPostRepository.deleteAll();
		when(resultsGraphicService.generateResultsBytes(any(Race.class))).thenReturn(PNG_BYTES);
	}

	private Race seedRaceWithResults(String suffix, String webhookPath) {
		Season season = helper.createSeason("Forum " + suffix);
		season.setDiscordRaceResultsThreadId(THREAD_ID);
		seasonRepository.save(season);
		Matchday md = helper.createMatchdayInRegularPhase(season, "MD-F-" + suffix, 0);
		Team home = helper.createTeam("Forum Home " + suffix, "fh" + suffix);
		Team away = helper.createTeam("Forum Away " + suffix, "fa" + suffix);
		season.addTeam(home);
		season.addTeam(away);
		Match match = helper.createMatch(md, home, away);
		Driver driver = helper.createDriver("PSN-F-" + suffix, "Driver F-" + suffix);
		Race race = helper.createRace(md, match);
		RaceResult result = new RaceResult(race, driver, 1, 1, false);
		race.getResults().add(result);
		match.getRaces().add(race);

		DiscordGlobalConfig config = configRepository.findFirstByOrderByIdAsc();
		if (config == null) {
			config = new DiscordGlobalConfig();
		}
		config.setRaceResultsForumWebhookUrl(wm.baseUrl() + webhookPath);
		configRepository.save(config);
		return race;
	}

	@Test
	void givenAllPreFlightGreenAndThreadNotArchived_whenPostRaceResultToForumThread_thenWebhookPostWithThreadId()
			throws Exception {
		String webhookPath = "/webhooks/700/abc";
		Race race = seedRaceWithResults("A", webhookPath);
		wm.stubFor(get(urlPathEqualTo("/api/v10/channels/" + THREAD_ID))
				.willReturn(okJson("{\"id\":\"" + THREAD_ID + "\",\"name\":\"t\",\"type\":11,"
						+ "\"thread_metadata\":{\"archived\":false}}")));
		wm.stubFor(post(urlPathEqualTo(webhookPath))
				.willReturn(okJson("{\"id\":\"msg-forum-1\",\"channel_id\":\"700\"}")));

		DiscordPost saved = service.postRaceResultToForumThread(race);

		assertThat(saved.getMessageId()).isEqualTo("msg-forum-1");
		assertThat(saved.getRaceId()).isEqualTo(race.getId());
		wm.verify(getRequestedFor(urlPathEqualTo("/api/v10/channels/" + THREAD_ID)));
		wm.verify(postRequestedFor(urlPathEqualTo(webhookPath))
				.withQueryParam("thread_id", equalTo(THREAD_ID))
				.withRequestBodyPart(aMultipart("files[0]").build()));
	}

	@Test
	void givenArchivedThread_whenPostRaceResultToForumThread_thenUnarchivesBeforePost() throws Exception {
		String webhookPath = "/webhooks/701/abc";
		Race race = seedRaceWithResults("B", webhookPath);
		wm.stubFor(get(urlPathEqualTo("/api/v10/channels/" + THREAD_ID))
				.willReturn(okJson("{\"id\":\"" + THREAD_ID + "\",\"name\":\"t\",\"type\":11,"
						+ "\"thread_metadata\":{\"archived\":true}}")));
		wm.stubFor(patch(urlPathEqualTo("/api/v10/channels/" + THREAD_ID))
				.willReturn(okJson("{\"id\":\"" + THREAD_ID + "\",\"name\":\"t\",\"type\":11}")));
		wm.stubFor(post(urlPathEqualTo(webhookPath))
				.willReturn(okJson("{\"id\":\"msg-forum-2\",\"channel_id\":\"701\"}")));

		service.postRaceResultToForumThread(race);

		wm.verify(patchRequestedFor(urlPathEqualTo("/api/v10/channels/" + THREAD_ID)));
		wm.verify(postRequestedFor(urlPathEqualTo(webhookPath))
				.withQueryParam("thread_id", equalTo(THREAD_ID)));
	}

	@Test
	void givenArchivedThreadStaysArchived_whenPostRaceResultToForumThread_thenThrowsBusinessRuleException() throws Exception {
		String webhookPath = "/webhooks/799/abc";
		Race race = seedRaceWithResults("BX", webhookPath);
		wm.stubFor(get(urlPathEqualTo("/api/v10/channels/" + THREAD_ID))
				.willReturn(okJson("{\"id\":\"" + THREAD_ID + "\",\"name\":\"t\",\"type\":11,"
						+ "\"thread_metadata\":{\"archived\":true}}")));
		wm.stubFor(patch(urlPathEqualTo("/api/v10/channels/" + THREAD_ID))
				.willReturn(okJson("{\"id\":\"" + THREAD_ID + "\",\"name\":\"t\",\"type\":11,"
						+ "\"thread_metadata\":{\"archived\":true}}")));

		assertThatThrownBy(() -> service.postRaceResultToForumThread(race))
				.isInstanceOf(BusinessRuleException.class)
				.hasMessageContaining("still archived");

		wm.verify(0, postRequestedFor(urlPathEqualTo(webhookPath)));
	}

	@Test
	void givenNotArchivedThread_whenPostRaceResultToForumThread_thenNoPatchIssued() throws Exception {
		String webhookPath = "/webhooks/702/abc";
		Race race = seedRaceWithResults("C", webhookPath);
		wm.stubFor(get(urlPathEqualTo("/api/v10/channels/" + THREAD_ID))
				.willReturn(okJson("{\"id\":\"" + THREAD_ID + "\",\"name\":\"t\",\"type\":11,"
						+ "\"thread_metadata\":{\"archived\":false}}")));
		wm.stubFor(post(urlPathEqualTo(webhookPath))
				.willReturn(okJson("{\"id\":\"msg-forum-3\",\"channel_id\":\"702\"}")));

		service.postRaceResultToForumThread(race);

		wm.verify(0, patchRequestedFor(urlPathEqualTo("/api/v10/channels/" + THREAD_ID)));
	}

	@Test
	void givenExistingRaceResultsPost_whenPostRaceResultToForumThread_thenPatchWithThreadId() throws Exception {
		String webhookPath = "/webhooks/703/abc";
		Race race = seedRaceWithResults("D", webhookPath);
		wm.stubFor(get(urlPathEqualTo("/api/v10/channels/" + THREAD_ID))
				.willReturn(okJson("{\"id\":\"" + THREAD_ID + "\",\"name\":\"t\",\"type\":11,"
						+ "\"thread_metadata\":{\"archived\":false}}")));
		wm.stubFor(post(urlPathEqualTo(webhookPath))
				.willReturn(okJson("{\"id\":\"msg-forum-4\",\"channel_id\":\"703\"}")));
		wm.stubFor(patch(urlPathEqualTo(webhookPath + "/messages/msg-forum-4"))
				.willReturn(okJson("{\"id\":\"msg-forum-4\",\"channel_id\":\"703\"}")));

		service.postRaceResultToForumThread(race);
		service.postRaceResultToForumThread(race);

		wm.verify(patchRequestedFor(urlPathEqualTo(webhookPath + "/messages/msg-forum-4"))
				.withQueryParam("thread_id", equalTo(THREAD_ID))
				.withRequestBodyPart(aMultipart("files[0]").build()));
	}

	@Test
	void givenAnotherThreadIsLinked_whenPostRaceResultToForumThread_thenPostIntoTheNewThread() throws Exception {
		// given
		String webhookPath = "/webhooks/707/abc";
		Race race = seedRaceWithResults("H", webhookPath);
		for (String thread : new String[] {THREAD_ID, "999000111222333444"}) {
			wm.stubFor(get(urlPathEqualTo("/api/v10/channels/" + thread))
					.willReturn(okJson("{\"id\":\"" + thread + "\",\"name\":\"t\",\"type\":11,"
							+ "\"thread_metadata\":{\"archived\":false}}")));
		}
		wm.stubFor(post(urlPathEqualTo(webhookPath))
				.willReturn(okJson("{\"id\":\"msg-old-thread\",\"channel_id\":\"707\"}")));
		service.postRaceResultToForumThread(race);
		race.getMatchday().getSeason().setDiscordRaceResultsThreadId("999000111222333444");
		wm.stubFor(patch(urlPathEqualTo(webhookPath + "/messages/msg-old-thread")).willReturn(aResponse().withStatus(404)
				.withHeader("Content-Type", "application/json").withBody("{\"message\":\"Unknown Message\",\"code\":10008}")));
		wm.stubFor(post(urlPathEqualTo(webhookPath)).withQueryParam("thread_id", equalTo("999000111222333444"))
				.willReturn(okJson("{\"id\":\"msg-new-thread\",\"channel_id\":\"707\"}")));

		// when
		DiscordPost reposted = service.postRaceResultToForumThread(race);

		// then
		assertThat(reposted.getMessageId()).isEqualTo("msg-new-thread");
		assertThat(discordPostRepository.findAll()).extracting(DiscordPost::getMessageId).containsExactly("msg-new-thread");
	}

	@Test
	void givenWebhookWasDeleted_whenPostRaceResultToForumThread_thenKeepTheStoredPost() throws Exception {
		// given
		String webhookPath = "/webhooks/708/abc";
		Race race = seedRaceWithResults("I", webhookPath);
		wm.stubFor(get(urlPathEqualTo("/api/v10/channels/" + THREAD_ID))
				.willReturn(okJson("{\"id\":\"" + THREAD_ID + "\",\"name\":\"t\",\"type\":11,"
						+ "\"thread_metadata\":{\"archived\":false}}")));
		wm.stubFor(post(urlPathEqualTo(webhookPath))
				.willReturn(okJson("{\"id\":\"msg-kept\",\"channel_id\":\"708\"}")));
		service.postRaceResultToForumThread(race);
		wm.stubFor(patch(urlPathEqualTo(webhookPath + "/messages/msg-kept")).willReturn(aResponse().withStatus(404)
				.withHeader("Content-Type", "application/json").withBody("{\"message\":\"Unknown Webhook\",\"code\":10015}")));

		// when / then
		assertThatThrownBy(() -> service.postRaceResultToForumThread(race))
				.isInstanceOf(org.ctc.discord.exception.DiscordNotFoundException.class);
		wm.verify(1, postRequestedFor(urlPathEqualTo(webhookPath)));
		assertThat(discordPostRepository.findAll()).extracting(DiscordPost::getMessageId).containsExactly("msg-kept");
	}

	@Test
	void givenNoRaceResults_whenPostRaceResultToForumThread_thenBusinessRuleException() {
		Season season = helper.createSeason("Forum E");
		season.setDiscordRaceResultsThreadId(THREAD_ID);
		seasonRepository.save(season);
		Matchday md = helper.createMatchdayInRegularPhase(season, "MD-F-E", 0);
		Team home = helper.createTeam("Forum Home E", "fhE");
		Team away = helper.createTeam("Forum Away E", "faE");
		season.addTeam(home);
		season.addTeam(away);
		Match match = helper.createMatch(md, home, away);
		Race race = helper.createRace(md, match);
		match.getRaces().add(race);

		DiscordGlobalConfig config = configRepository.findFirstByOrderByIdAsc();
		if (config == null) {
			config = new DiscordGlobalConfig();
		}
		config.setRaceResultsForumWebhookUrl("https://discord.com/api/webhooks/704/abc");
		configRepository.save(config);

		assertThatThrownBy(() -> service.postRaceResultToForumThread(race))
				.isInstanceOf(BusinessRuleException.class)
				.hasMessageContaining("Race result cannot be posted");
	}

	@Test
	void givenRaceWithMatch_whenPostRaceResultToForumThread_thenFilenameIncludesMatchSlugAndLegNumber()
			throws Exception {
		String webhookPath = "/webhooks/706/abc";
		Race race = seedRaceWithResults("G", webhookPath);
		wm.stubFor(get(urlPathEqualTo("/api/v10/channels/" + THREAD_ID))
				.willReturn(okJson("{\"id\":\"" + THREAD_ID + "\",\"name\":\"t\",\"type\":11,"
						+ "\"thread_metadata\":{\"archived\":false}}")));
		wm.stubFor(post(urlPathEqualTo(webhookPath))
				.willReturn(okJson("{\"id\":\"msg-forum-name\",\"channel_id\":\"706\"}")));

		service.postRaceResultToForumThread(race);

		String expectedFilename = "race-result-" + race.getMatchday().getLabel()
				+ "-" + race.getMatch().getHomeTeam().getShortName()
				+ "-vs-" + race.getMatch().getAwayTeam().getShortName()
				+ "-race-1.png";
		wm.verify(postRequestedFor(urlPathEqualTo(webhookPath))
				.withRequestBodyPart(aMultipart("files[0]")
						.withHeader("Content-Disposition",
								equalTo("form-data; name=\"files[0]\"; filename=\"" + expectedFilename + "\""))
						.build()));
	}

	@Test
	void givenAnotherLegStartsFirst_whenPostRaceResultToForumThread_thenTheFileNameCarriesTheSharedLegNumber() throws Exception {
		// given
		String webhookPath = "/webhooks/707/abc";
		Race race = seedRaceWithResults("H", webhookPath);
		Race dated = helper.createRace(race.getMatchday(), race.getMatch());
		dated.setDateTime(java.time.Instant.parse("2035-01-10T20:00:00Z"));
		race.getMatch().getRaces().add(dated);
		wm.stubFor(get(urlPathEqualTo("/api/v10/channels/" + THREAD_ID)).willReturn(okJson("{\"id\":\"" + THREAD_ID
				+ "\",\"name\":\"t\",\"type\":11,\"thread_metadata\":{\"archived\":false}}")));
		wm.stubFor(post(urlPathEqualTo(webhookPath)).willReturn(okJson("{\"id\":\"msg-order\",\"channel_id\":\"chan-order\"}")));

		// when
		service.postRaceResultToForumThread(race);

		// then
		wm.verify(postRequestedFor(urlPathEqualTo(webhookPath)).withRequestBodyPart(aMultipart("files[0]")
				.withHeader("Content-Disposition", com.github.tomakehurst.wiremock.client.WireMock.containing("-race-2.png")).build()));
	}

	@Test
	void givenNullThreadId_whenPostOrEditViaSixArg_thenNoThreadIdAppendedAndNoGetChannelCall() throws Exception {
		String webhookPath = "/webhooks/705/abc";
		Race race = seedRaceWithResults("F", webhookPath);
		wm.stubFor(post(urlPathEqualTo(webhookPath))
				.willReturn(okJson("{\"id\":\"msg-no-thread\",\"channel_id\":\"705\"}")));

		service.postOrEdit(
				"705",
				wm.baseUrl() + webhookPath,
				DiscordPostType.RACE_RESULTS,
				WebhookPayload.empty(),
				List.of(new NamedAttachment("file.png", PNG_BYTES)),
				DiscordPostRef.race(race));

		wm.verify(postRequestedFor(urlPathEqualTo(webhookPath))
				.withQueryParam("thread_id", absent()));
		wm.verify(0, getRequestedFor(urlPathEqualTo("/api/v10/channels/" + THREAD_ID)));
	}
}
