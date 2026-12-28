package org.ctc.discord.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.FutureTask;
import org.ctc.discord.DiscordBotIdentityCache;
import org.ctc.discord.DiscordHostValidator;
import org.ctc.discord.DiscordRateLimitInterceptor;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.DiscordRestClient.AccessChannel;
import org.ctc.discord.dto.DiscordConfigForm;
import org.ctc.discord.dto.Webhook;
import org.ctc.discord.exception.DiscordApiException;
import org.ctc.discord.exception.DiscordApiExceptionMapper;
import org.ctc.discord.exception.DiscordAuthException;
import org.ctc.discord.exception.DiscordDisabledException;
import org.ctc.discord.exception.DiscordMissingPermissionsException;
import org.ctc.discord.exception.DiscordNotFoundException;
import org.ctc.discord.exception.DiscordTransientException;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.model.DiscordWebhookTarget;
import org.ctc.discord.service.DiscordWebhookCreationService.Outcome;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.integration.OutboundPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class DiscordWebhookCreationServiceTest {

	private static final String GUILD = "100000000000000001";
	private static final String CHANNEL = "200000000000000002";
	private static final String BOT = "300000000000000003";
	private static final String TOKEN = "Synthetic-token";
	private static final String NEW_URL = "https://discord.com/api/webhooks/400000000000000004/" + TOKEN;
	private static final String OLD_URL = "https://discord.com/api/webhooks/500000000000000005/Old-token";

	private final DiscordGlobalConfig config = new DiscordGlobalConfig();
	private final DiscordRestClient discord = mock(DiscordRestClient.class);
	private final DiscordBotIdentityCache bot = mock(DiscordBotIdentityCache.class);
	private final DiscordGlobalConfigService configs = mock(DiscordGlobalConfigService.class);
	private final DiscordWebhookCreationService service =
			new DiscordWebhookCreationService(configs, discord, bot, new DiscordHostValidator("discord.com"));

	@BeforeEach
	void setUp() throws Exception {
		config.setGuildId(GUILD);
		config.setRaceResultsForumChannelId(CHANNEL);
		config.setStandingsForumChannelId(CHANNEL);
		when(configs.current()).thenReturn(config);
		when(configs.storeWebhook(any(), any(), any())).thenAnswer(call -> {
			DiscordWebhookTarget target = call.getArgument(0);
			if (!WebhookDestination.of(config, target).equals(call.getArgument(1))) return false;
			target.setWebhookUrl(config, call.getArgument(2));
			return true;
		});
		when(bot.getBotUserId()).thenReturn(BOT);
		when(discord.createWebhook(eq(CHANNEL), eq("CTC Manager"), any())).thenReturn(webhook("CTC Manager", BOT, NEW_URL));
	}

	@ParameterizedTest
	@CsvSource({"ANNOUNCEMENT,0", "ANNOUNCEMENT,5", "INFO_GRAPHICS,0", "INFO_GRAPHICS,5", "RACE_RESULTS_FORUM,15", "STANDINGS_FORUM,15"})
	void givenFittingChannel_whenCreate_thenOnlyThisWebhookIsStored(DiscordWebhookTarget target, int type) throws Exception {
		// given
		channelIs(GUILD, type);
		var form = form();

		// when
		var outcome = service.create(target, form, false);

		// then
		assertThat(outcome).isEqualTo(Outcome.CREATED);
		for (var each : DiscordWebhookTarget.values()) {
			assertThat(each.webhookUrl(config)).as(each.name()).isEqualTo(each == target ? NEW_URL : "");
		}
		assertThat(form.webhookUrl(target)).as("the page shows the stored webhook").isEqualTo(NEW_URL);
	}

	@ParameterizedTest
	@CsvSource({"ANNOUNCEMENT,15", "ANNOUNCEMENT,2", "ANNOUNCEMENT,4", "ANNOUNCEMENT,11", "INFO_GRAPHICS,15", "RACE_RESULTS_FORUM,0",
			"RACE_RESULTS_FORUM,5", "STANDINGS_FORUM,16"})
	void givenChannelOfAnotherType_whenCreate_thenNothingIsCreated(DiscordWebhookTarget target, int type) throws Exception {
		// given
		channelIs(GUILD, type);

		// when / then
		assertThatThrownBy(() -> service.create(target, form(), false)).isInstanceOf(BusinessRuleException.class)
				.hasMessageContaining(target.isForum() ? "must be a forum channel" : "must be a text or announcement channel");
		verifyNothingCreated();
	}

	@Test
	void givenChannelOfAnotherServer_whenCreate_thenNothingIsCreated() throws Exception {
		// given
		channelIs("100000000000000009", 0);

		// when / then
		assertThatThrownBy(() -> service.create(DiscordWebhookTarget.ANNOUNCEMENT, form(), false))
				.isInstanceOf(BusinessRuleException.class).hasMessageContaining("does not belong to the configured server");
		verifyNothingCreated();
	}

	@ParameterizedTest
	@CsvSource({"RACE_RESULTS_FORUM,Race-Results Forum Channel ID", "STANDINGS_FORUM,Standings Forum Channel ID"})
	void givenNoSavedForum_whenCreate_thenTheMissingSettingIsNamed(DiscordWebhookTarget target, String setting) {
		// given
		config.setRaceResultsForumChannelId("");
		config.setStandingsForumChannelId("");

		// when / then
		assertThatThrownBy(() -> service.create(target, form(), false)).isInstanceOf(BusinessRuleException.class).hasMessageContaining(setting);
		verifyNoInteractions(discord);
	}

	@Test
	void givenNoSavedGuild_whenCreate_thenTheGuildIdIsNamed() {
		// given
		config.setGuildId("");

		// when / then
		assertThatThrownBy(() -> service.create(DiscordWebhookTarget.ANNOUNCEMENT, form(), false))
				.isInstanceOf(BusinessRuleException.class).hasMessageContaining("Guild ID");
		verifyNoInteractions(discord);
	}

	@Test
	void givenUnsavedForumOrGuild_whenCreate_thenItMustBeSavedFirst() {
		// given
		var otherForum = form();
		otherForum.setStandingsForumChannelId("200000000000000009");
		var otherGuild = form();
		otherGuild.setGuildId("100000000000000009");

		// when / then
		assertThatThrownBy(() -> service.create(DiscordWebhookTarget.STANDINGS_FORUM, otherForum, false))
				.isInstanceOf(BusinessRuleException.class).hasMessageContaining("Standings Forum Channel ID");
		assertThatThrownBy(() -> service.create(DiscordWebhookTarget.ANNOUNCEMENT, otherGuild, false))
				.isInstanceOf(BusinessRuleException.class).hasMessageContaining("Guild ID");
		verifyNoInteractions(discord);
	}

	@ParameterizedTest
	@CsvSource(value = {"''", "announcements", "200000000000000002/../1"})
	void givenNoValidChannelIdTyped_whenCreate_thenItIsAskedFor(String typed) {
		// given
		var form = form();
		form.setAnnouncementChannelId(typed);

		// when / then
		assertThatThrownBy(() -> service.create(DiscordWebhookTarget.ANNOUNCEMENT, form, false))
				.isInstanceOf(BusinessRuleException.class).hasMessageContaining("17 to 20 digits");
		verifyNoInteractions(discord);
	}

	@Test
	void givenOwnWebhookInTheChannel_whenCreate_thenItIsReused() throws Exception {
		// given
		channelIs(GUILD, 0);
		when(discord.listWebhooks(CHANNEL)).thenReturn(List.of(webhook("CTC Manager", BOT, NEW_URL)));

		// when
		var outcome = service.create(DiscordWebhookTarget.ANNOUNCEMENT, form(), false);

		// then
		assertThat(outcome).isEqualTo(Outcome.REUSED);
		assertThat(config.getAnnouncementWebhookUrl()).isEqualTo(NEW_URL);
		verifyNothingCreated();
	}

	@Test
	void givenSeveralOwnWebhooks_whenOneIsStored_thenThatOneStays() throws Exception {
		// given
		channelIs(GUILD, 0);
		config.setAnnouncementWebhookUrl(OLD_URL);
		when(discord.listWebhooks(CHANNEL)).thenReturn(List.of(webhook("CTC Manager", BOT, NEW_URL), webhook("CTC Manager", BOT, OLD_URL)));

		// when
		var outcome = service.create(DiscordWebhookTarget.ANNOUNCEMENT, form(), true);

		// then
		assertThat(outcome).isEqualTo(Outcome.UNCHANGED);
		assertThat(config.getAnnouncementWebhookUrl()).isEqualTo(OLD_URL);
	}

	@Test
	void givenOnlyForeignWebhooks_whenCreate_thenTheyAreIgnoredAndAnOwnOneIsCreated() throws Exception {
		// given
		channelIs(GUILD, 0);
		when(discord.listWebhooks(CHANNEL)).thenReturn(List.of(webhook("CTC Manager", "300000000000000009", OLD_URL),
				webhook("Something else", BOT, OLD_URL), webhook("CTC Manager", BOT, null)));

		// when
		var outcome = service.create(DiscordWebhookTarget.ANNOUNCEMENT, form(), false);

		// then
		assertThat(outcome).isEqualTo(Outcome.CREATED);
		assertThat(config.getAnnouncementWebhookUrl()).isEqualTo(NEW_URL);
		verify(discord, never()).deleteChannel(any());
	}

	@ParameterizedTest
	@EnumSource(DiscordWebhookTarget.class)
	void givenStoredWebhook_whenCreateWithoutConfirmation_thenItStaysAndDiscordIsNotAsked(DiscordWebhookTarget target) {
		// given
		target.setWebhookUrl(config, OLD_URL);

		// when / then
		assertThatThrownBy(() -> service.create(target, form(), false)).isInstanceOf(BusinessRuleException.class)
				.hasMessageContaining("Replace the stored webhook");
		assertThat(target.webhookUrl(config)).isEqualTo(OLD_URL);
		verifyNoInteractions(discord);
	}

	@Test
	void givenStoredWebhook_whenCreateWithConfirmation_thenItIsReplaced() throws Exception {
		// given
		channelIs(GUILD, 0);
		config.setAnnouncementWebhookUrl(OLD_URL);

		// when
		var outcome = service.create(DiscordWebhookTarget.ANNOUNCEMENT, form(), true);

		// then
		assertThat(outcome).isEqualTo(Outcome.CREATED);
		assertThat(config.getAnnouncementWebhookUrl()).isEqualTo(NEW_URL);
	}

	@Test
	void givenAnotherAdminStoredAWebhook_whenConfirmingAnOlderPage_thenTheStoredOneStaysAndIsShown() throws Exception {
		// given
		channelIs(GUILD, 0);
		var older = form();
		config.setAnnouncementWebhookUrl(OLD_URL);

		// when / then
		assertThatThrownBy(() -> service.create(DiscordWebhookTarget.ANNOUNCEMENT, older, true))
				.isInstanceOf(BusinessRuleException.class).hasMessageContaining("changed");
		assertThat(config.getAnnouncementWebhookUrl()).isEqualTo(OLD_URL);
		assertThat(older.webhookUrl(DiscordWebhookTarget.ANNOUNCEMENT)).isEqualTo(OLD_URL);
		verifyNothingCreated();
	}

	@Test
	void givenAnotherAdminStoresWhileDiscordAnswers_whenCreate_thenTheirValueStays() throws Exception {
		// given
		channelIs(GUILD, 0);
		var form = form();
		doAnswer(call -> {
			config.setAnnouncementWebhookUrl(OLD_URL);
			return webhook("CTC Manager", BOT, NEW_URL);
		}).when(discord).createWebhook(eq(CHANNEL), any(), any());

		// when / then
		assertThatThrownBy(() -> service.create(DiscordWebhookTarget.ANNOUNCEMENT, form, false))
				.isInstanceOf(BusinessRuleException.class).hasMessageContaining("changed").hasMessageNotContaining(TOKEN);
		assertThat(config.getAnnouncementWebhookUrl()).isEqualTo(OLD_URL);
	}

	@Test
	void givenTypedButUnsavedWebhook_whenCreate_thenItIsNotDropped() {
		// given
		var form = form();
		form.setAnnouncementWebhookUrl(OLD_URL);

		// when / then
		assertThatThrownBy(() -> service.create(DiscordWebhookTarget.ANNOUNCEMENT, form, true))
				.isInstanceOf(BusinessRuleException.class).hasMessageContaining("not saved");
		assertThat(form.getAnnouncementWebhookUrl()).isEqualTo(OLD_URL);
		verifyNoInteractions(discord);
	}

	@Test
	void givenDoubleClick_whenTheSecondRequestWaited_thenOneWebhookExistsAndBothSucceed() throws Exception {
		// given
		channelIs(GUILD, 0);
		var second = new FutureTask<>(() -> service.create(DiscordWebhookTarget.ANNOUNCEMENT, formShowing(""), false));
		var waiting = Thread.ofPlatform().unstarted(second);
		doAnswer(call -> {
			waiting.start();
			await().until(() -> waiting.getState() == Thread.State.TIMED_WAITING);
			when(discord.listWebhooks(CHANNEL)).thenReturn(List.of(webhook("CTC Manager", BOT, NEW_URL)));
			return webhook("CTC Manager", BOT, NEW_URL);
		}).when(discord).createWebhook(eq(CHANNEL), any(), any());

		// when
		var first = service.create(DiscordWebhookTarget.ANNOUNCEMENT, form(), false);

		// then
		assertThat(first).isEqualTo(Outcome.CREATED);
		assertThat(second.get()).isEqualTo(Outcome.UNCHANGED);
		verify(discord, times(1)).createWebhook(any(), any(), any());
	}

	@Test
	void givenAnotherCreationThatDoesNotEnd_whenCreate_thenThePageSaysItIsStillRunning() throws Exception {
		// given
		channelIs(GUILD, 0);
		service.setWaitLimit(Duration.ofMillis(1));
		var second = new FutureTask<>(() -> service.create(DiscordWebhookTarget.ANNOUNCEMENT, formShowing(""), false));
		doAnswer(call -> {
			Thread.ofPlatform().start(second).join();
			return webhook("CTC Manager", BOT, NEW_URL);
		}).when(discord).createWebhook(eq(CHANNEL), any(), any());

		// when
		service.create(DiscordWebhookTarget.ANNOUNCEMENT, form(), false);

		// then
		assertThatThrownBy(second::get).hasCauseInstanceOf(BusinessRuleException.class).hasMessageContaining("still running");
		verify(discord, times(1)).createWebhook(any(), any(), any());
	}

	@Test
	void givenStoringFailed_whenClickedAgain_thenTheWebhookIsFoundAndReused() throws Exception {
		// given
		channelIs(GUILD, 0);
		doThrow(new CannotAcquireLockException("row " + NEW_URL)).doReturn(true).when(configs).storeWebhook(any(), any(), any());

		// when / then
		assertThatThrownBy(() -> service.create(DiscordWebhookTarget.ANNOUNCEMENT, form(), false))
				.isInstanceOf(BusinessRuleException.class).hasMessageContaining("could not be stored").hasMessageNotContaining(TOKEN);

		// when
		when(discord.listWebhooks(CHANNEL)).thenReturn(List.of(webhook("CTC Manager", BOT, NEW_URL)));
		var outcome = service.create(DiscordWebhookTarget.ANNOUNCEMENT, form(), false);

		// then
		assertThat(outcome).isEqualTo(Outcome.REUSED);
		verify(discord, times(1)).createWebhook(any(), any(), any());
	}

	@Test
	void givenDiscordRefusesTheChannel_whenCreate_thenTheReasonIsUnderstandable() throws Exception {
		// given
		when(discord.fetchAccessChannel(CHANNEL))
				.thenThrow(new DiscordAuthException("m", null, true))
				.thenThrow(new DiscordNotFoundException("m", null))
				.thenThrow(new DiscordAuthException("check bot token", null));

		// when / then
		assertThat(failure()).isInstanceOf(DiscordMissingPermissionsException.class).hasMessageContaining("cannot see this channel");
		assertThat(failure()).isInstanceOf(DiscordNotFoundException.class).hasMessageContaining("does not know this channel ID");
		assertThat(failure()).hasMessage("check bot token");
		verifyNothingCreated();
	}

	@Test
	void givenDiscordRefusesTheCreation_whenCreate_thenTheReasonIsUnderstandable() throws Exception {
		// given
		channelIs(GUILD, 0);
		when(discord.createWebhook(any(), any(), any()))
				.thenThrow(new DiscordMissingPermissionsException("m", null))
				.thenThrow(new DiscordTransientException("limit", null, true))
				.thenThrow(new DiscordTransientException("lost", null))
				.thenReturn(null)
				.thenReturn(webhook("CTC Manager", BOT, "https://example.invalid/" + TOKEN));

		// when / then
		assertThat(failure()).hasMessageContaining("\"Manage Webhooks\"");
		assertThat(failure()).hasMessage("limit");
		for (int i = 0; i < 3; i++) {
			assertThat(failure()).isInstanceOf(DiscordTransientException.class).hasMessageContaining("did not confirm")
					.hasMessageNotContaining(TOKEN);
		}
		assertThat(config.getAnnouncementWebhookUrl()).isEmpty();
	}

	@Test
	void givenPausedIntegrations_whenCreate_thenNoRequestLeavesTheAppAndNothingIsStored() {
		// given
		var paused = new DiscordRateLimitInterceptor(Clock.systemUTC(), "0", "", 0, new OutboundPolicy(false, new MockEnvironment()));
		var builder = RestClient.builder().baseUrl("https://discord.com/api/v10");
		var server = MockRestServiceServer.bindTo(builder).build();
		var client = new DiscordRestClient(builder.requestInterceptor(paused).build());
		var pausedService = new DiscordWebhookCreationService(configs, client, bot, new DiscordHostValidator("discord.com"));

		// when / then
		assertThatThrownBy(() -> pausedService.create(DiscordWebhookTarget.ANNOUNCEMENT, form(), false))
				.isInstanceOf(DiscordDisabledException.class).hasMessage(DiscordApiExceptionMapper.DISABLED_MESSAGE);
		server.verify();
		assertThat(config.getAnnouncementWebhookUrl()).isEmpty();
	}

	private DiscordApiException failure() {
		return org.assertj.core.api.Assertions.catchThrowableOfType(DiscordApiException.class,
				() -> service.create(DiscordWebhookTarget.ANNOUNCEMENT, form(), false));
	}

	private void channelIs(String guild, int type) throws Exception {
		when(discord.fetchAccessChannel(CHANNEL)).thenReturn(new AccessChannel(CHANNEL, guild, type, List.of()));
	}

	private void verifyNothingCreated() throws Exception {
		verify(discord, never()).createWebhook(any(), any(), any());
	}

	private DiscordConfigForm form() {
		return formShowing(config.getAnnouncementWebhookUrl());
	}

	private DiscordConfigForm formShowing(String announcementUrl) {
		var form = new DiscordConfigForm();
		form.setGuildId(config.getGuildId());
		form.setRaceResultsForumChannelId(config.getRaceResultsForumChannelId());
		form.setStandingsForumChannelId(config.getStandingsForumChannelId());
		form.setAnnouncementChannelId(CHANNEL);
		form.setInfoGraphicsChannelId(CHANNEL);
		for (var target : DiscordWebhookTarget.values()) form.showWebhook(target, target.webhookUrl(config));
		form.showWebhook(DiscordWebhookTarget.ANNOUNCEMENT, announcementUrl);
		return form;
	}

	private static Webhook webhook(String name, String creator, String url) {
		return new Webhook("400000000000000004", name, null, url, CHANNEL, null, new Webhook.Creator(creator));
	}
}
