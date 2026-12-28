package org.ctc.discord.web;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.matching.RequestPatternBuilder;
import java.util.ArrayList;
import java.util.List;
import org.ctc.TestHelper;
import org.ctc.discord.DiscordBotIdentityCache;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.dto.DiscordConfigForm;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.model.DiscordWebhookTarget;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.discord.service.DiscordWebhookCreationService;
import org.ctc.testsupport.LocalWireMock;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
@ExtendWith(OutputCaptureExtension.class)
class DiscordWebhookCreationIT {

	private static final String GUILD = "100000000000000001";
	private static final String FORUM = "200000000000000002";
	private static final String TEXT = "200000000000000003";
	private static final String BOT = "300000000000000004";
	private static final String TOKEN = "Synthetic-creation-token";
	private static final String URL = "https://discord.com/api/webhooks/400000000000000005/" + TOKEN;
	private static final String OTHER_URL = "https://discord.com/api/webhooks/500000000000000006/Other-token";
	private static final String OWN = """
			{"id":"400000000000000005","type":1,"name":"CTC Manager","token":"%s","url":"%s","user":{"id":"%s"}}""".formatted(TOKEN, URL, BOT);

	@RegisterExtension
	static WireMockExtension wm = LocalWireMock.server();

	@DynamicPropertySource
	static void overrideDiscordConfig(DynamicPropertyRegistry registry) {
		registry.add("app.discord.base-url", () -> wm.baseUrl() + "/api/v10");
		registry.add("app.discord.bot-token", () -> "test-bot-token");
		registry.add("app.discord.allowed-hosts", () -> "discord.com,localhost,127.0.0.1");
		registry.add("app.discord.rate-limit.jitter-ms", () -> "0");
		registry.add("app.discord.rate-limit.fivexx-backoff-ms", () -> "10,10,10");
	}

	@Autowired
	private MockMvc mockMvc;
	@Autowired
	private DiscordGlobalConfigRepository configs;
	@Autowired
	private DiscordBotIdentityCache botIdentity;
	@Autowired
	private DiscordWebhookCreationService creation;
	@Autowired
	private JdbcTemplate jdbc;
	@Autowired
	private TransactionTemplate transactions;
	@Autowired
	private TestHelper testHelper;
	@MockitoSpyBean
	private DiscordRestClient discord;

	@BeforeEach
	void setUp() throws Exception {
		wm.resetAll();
		testHelper.resetDiscordConfig();
		jdbc.update("UPDATE discord_global_config SET guild_id = ?, race_results_forum_channel_id = ?, standings_forum_channel_id = ?",
				GUILD, FORUM, FORUM);
		wm.stubFor(get(urlPathEqualTo("/api/v10/users/@me")).willReturn(okJson("{\"id\":\"" + BOT + "\",\"username\":\"CTC-Bot\"}")));
		channel(FORUM, 15);
		channel(TEXT, 0);
		for (String id : List.of(FORUM, TEXT)) {
			wm.stubFor(get(urlPathEqualTo(webhooks(id))).willReturn(okJson("[]")));
			wm.stubFor(post(urlPathEqualTo(webhooks(id))).willReturn(okJson(OWN)));
		}
		botIdentity.refresh();
	}

	@AfterEach
	void tearDown() {
		testHelper.resetDiscordConfig();
	}

	@Test
	void givenUnsavedInput_whenCreatingAForumWebhook_thenOnlyThatFieldIsStoredAndTheInputStays(CapturedOutput output) throws Exception {
		// given
		var transactionActive = new ArrayList<Boolean>();
		doAnswer(call -> {
			transactionActive.add(TransactionSynchronizationManager.isActualTransactionActive());
			return call.callRealMethod();
		}).when(discord).createWebhook(any(), any(), any());

		// when
		var page = create(load(), DiscordWebhookTarget.STANDINGS_FORUM, false, "vsEmojiName", "Unsaved");

		// then
		var stored = configs.findFirstByOrderByIdAsc();
		assertThat(stored.getStandingsForumWebhookUrl()).isEqualTo(URL);
		assertThat(stored.getRaceResultsForumWebhookUrl()).isNullOrEmpty();
		assertThat(stored.getAnnouncementWebhookUrl()).isNullOrEmpty();
		assertThat(stored.getInfoGraphicsWebhookUrl()).isNullOrEmpty();
		assertThat(stored.getVsEmojiName()).as("only the webhook is written").isEqualTo("CTC");
		assertThat(page.select("#vsEmojiName").val()).isEqualTo("Unsaved");
		assertThat(page.select("#standingsForumWebhookUrl").val()).isEqualTo(URL);
		assertThat(page.select(".alert-success").text()).contains("Standings Forum webhook was created", "only stored when you choose Save")
				.doesNotContain(TOKEN);
		assertThat(transactionActive).as("no remote call inside a transaction").containsExactly(false);
		wm.verify(1, postRequestedFor(anyUrl()));
		wm.verify(postRequestedFor(urlPathEqualTo(webhooks(FORUM))).withRequestBody(matchingJsonPath("$.name", equalTo("CTC Manager")))
				.withRequestBody(matchingJsonPath("$.avatar")));
		assertThat(output.getAll()).doesNotContain(TOKEN);
	}

	@Test
	void givenDoubleSubmitOfTheSamePage_whenCreating_thenOneWebhookIsCreated() throws Exception {
		// given
		var page = load();

		// when
		create(page, DiscordWebhookTarget.ANNOUNCEMENT, false, "announcementChannelId", TEXT);
		wm.stubFor(get(urlPathEqualTo(webhooks(TEXT))).willReturn(okJson("[" + OWN + "]")));
		var repeated = create(page, DiscordWebhookTarget.ANNOUNCEMENT, false, "announcementChannelId", TEXT);

		// then
		assertThat(repeated.select(".alert-success").text()).contains("already the bot's webhook");
		assertThat(stored(DiscordWebhookTarget.ANNOUNCEMENT)).isEqualTo(URL);
		wm.verify(1, postRequestedFor(anyUrl()));
	}

	@Test
	void givenAnotherAdminStoresAWebhookWhileDiscordAnswers_whenCreating_thenTheirValueStays() throws Exception {
		// given
		doAnswer(call -> {
			Object created = call.callRealMethod();
			jdbc.update("UPDATE discord_global_config SET announcement_webhook_url = ?, vs_emoji_name = 'Other'", OTHER_URL);
			return created;
		}).when(discord).createWebhook(any(), any(), any());

		// when
		var page = create(load(), DiscordWebhookTarget.ANNOUNCEMENT, false, "announcementChannelId", TEXT);

		// then
		assertThat(page.select(".alert-error").text()).contains("was changed in the meantime", "webhook exists in Discord");
		assertThat(stored(DiscordWebhookTarget.ANNOUNCEMENT)).isEqualTo(OTHER_URL);
		assertThat(configs.findFirstByOrderByIdAsc().getVsEmojiName()).isEqualTo("Other");
		assertThat(page.select("#announcementWebhookUrl").val()).isEqualTo(OTHER_URL);

		// when
		reset(discord);
		wm.stubFor(get(urlPathEqualTo(webhooks(TEXT))).willReturn(okJson("[" + OWN + "]")));
		create(page, DiscordWebhookTarget.ANNOUNCEMENT, true, "announcementChannelId", TEXT);

		// then
		assertThat(stored(DiscordWebhookTarget.ANNOUNCEMENT)).as("the confirmed retry reuses the created webhook").isEqualTo(URL);
		wm.verify(1, postRequestedFor(anyUrl()));
	}

	@Test
	void givenAnotherAdminChangesOtherSettingsWhileDiscordAnswers_whenCreating_thenBothAreKept() throws Exception {
		// given
		doAnswer(call -> {
			Object created = call.callRealMethod();
			jdbc.update("UPDATE discord_global_config SET vs_emoji_name = 'Other', info_graphics_webhook_url = ?", OTHER_URL);
			return created;
		}).when(discord).createWebhook(any(), any(), any());

		// when
		create(load(), DiscordWebhookTarget.ANNOUNCEMENT, false, "announcementChannelId", TEXT);

		// then
		var stored = configs.findFirstByOrderByIdAsc();
		assertThat(stored.getAnnouncementWebhookUrl()).isEqualTo(URL);
		assertThat(stored.getVsEmojiName()).isEqualTo("Other");
		assertThat(stored.getInfoGraphicsWebhookUrl()).isEqualTo(OTHER_URL);
	}

	@Test
	void givenStoredWebhook_whenCreating_thenOnlyAConfirmedRequestReplacesIt() throws Exception {
		// given
		jdbc.update("UPDATE discord_global_config SET race_results_forum_webhook_url = ?", OTHER_URL);
		var page = load();
		assertThat(page.select("input[name=replace]").eachAttr("value")).containsExactly("RACE_RESULTS_FORUM");

		// when
		var refused = create(page, DiscordWebhookTarget.RACE_RESULTS_FORUM, false);

		// then
		assertThat(refused.select(".alert-error").text()).contains("Replace the stored webhook");
		assertThat(stored(DiscordWebhookTarget.RACE_RESULTS_FORUM)).isEqualTo(OTHER_URL);
		wm.verify(0, postRequestedFor(anyUrl()));

		// when
		create(refused, DiscordWebhookTarget.RACE_RESULTS_FORUM, true);

		// then
		assertThat(stored(DiscordWebhookTarget.RACE_RESULTS_FORUM)).isEqualTo(URL);
		wm.verify(0, new RequestPatternBuilder(RequestMethod.DELETE, anyUrl()));
	}

	@Test
	void givenOlderPageWithARemovedWebhook_whenSaving_thenItStaysRemovedAndIsNamed() throws Exception {
		// given
		jdbc.update("UPDATE discord_global_config SET announcement_webhook_url = ?", URL);
		var older = load();
		jdbc.update("UPDATE discord_global_config SET announcement_webhook_url = ''");

		// when
		submit("/admin/discord-config/save", older, "vsEmojiName", "Saved").andExpect(status().is3xxRedirection())
				.andExpect(flash().attribute("successMessage", containsString("left as stored: Announcement.")));

		// then
		assertThat(stored(DiscordWebhookTarget.ANNOUNCEMENT)).isEmpty();
	}

	@Test
	void givenOlderPage_whenSaving_thenAWebhookStoredSinceIsKeptAndATypedOneNeedsASecondSave() throws Exception {
		// given
		var older = load();
		jdbc.update("UPDATE discord_global_config SET announcement_webhook_url = ?", URL);

		// when
		submit("/admin/discord-config/save", older, "vsEmojiName", "Saved").andExpect(status().is3xxRedirection())
				.andExpect(flash().attribute("successMessage", containsString("left as stored: Announcement.")));

		// then
		assertThat(stored(DiscordWebhookTarget.ANNOUNCEMENT)).as("the untouched field keeps the newer webhook").isEqualTo(URL);
		assertThat(configs.findFirstByOrderByIdAsc().getVsEmojiName()).isEqualTo("Saved");

		// when
		var refused = parse(submit("/admin/discord-config/save", older, "announcementWebhookUrl", OTHER_URL));

		// then
		assertThat(refused.select(".alert-error").text()).contains("Nothing was saved");
		assertThat(stored(DiscordWebhookTarget.ANNOUNCEMENT)).isEqualTo(URL);

		// when
		submit("/admin/discord-config/save", refused).andExpect(status().is3xxRedirection());

		// then
		assertThat(stored(DiscordWebhookTarget.ANNOUNCEMENT)).isEqualTo(OTHER_URL);
	}

	@Test
	void givenOlderPageWithAnotherForum_whenSaving_thenItIsNotCombinedWithTheNewerWebhookSilently() throws Exception {
		// given
		var older = load();
		jdbc.update("UPDATE discord_global_config SET standings_forum_channel_id = '200000000000000009', standings_forum_webhook_url = ?", URL);

		// when
		var refused = parse(submit("/admin/discord-config/save", older));

		// then
		assertThat(refused.select(".alert-error").text()).contains("Nothing was saved", "Standings Forum");
		assertThat(refused.select("main a:contains(Open Discord Config again)").attr("href")).isEqualTo("/admin/discord-config");
		assertThat(configs.findFirstByOrderByIdAsc().getStandingsForumChannelId()).isEqualTo("200000000000000009");

		// when
		submit("/admin/discord-config/save", refused).andExpect(status().is3xxRedirection());

		// then
		assertThat(configs.findFirstByOrderByIdAsc().getStandingsForumChannelId()).as("the second save decides").isEqualTo(FORUM);
	}

	@Test
	void givenOlderPageWithAnotherServer_whenSaving_thenAllNewerWebhooksAreNamedInOneRefusal() throws Exception {
		// given
		var older = load();
		jdbc.update("UPDATE discord_global_config SET guild_id = '100000000000000009', announcement_webhook_url = ?, info_graphics_webhook_url = ?",
				URL, OTHER_URL);

		// when
		var refused = parse(submit("/admin/discord-config/save", older));

		// then
		assertThat(refused.select(".alert-error").text()).contains("Announcement, Info Graphics", "Guild ID");
		assertThat(configs.findFirstByOrderByIdAsc().getGuildId()).isEqualTo("100000000000000009");
		submit("/admin/discord-config/save", refused).andExpect(status().is3xxRedirection());
	}

	@Test
	void givenFormWithoutLoadedWebhooks_whenSaving_thenADifferentStoredWebhookRefusesOnce() throws Exception {
		// given
		var page = load();
		page.select("input[name^=loadedWebhooks]").remove();

		// when / then
		submit("/admin/discord-config/save", page).andExpect(status().is3xxRedirection());

		// when
		jdbc.update("UPDATE discord_global_config SET info_graphics_webhook_url = ?", URL);
		var refused = parse(submit("/admin/discord-config/save", page));

		// then
		assertThat(refused.select(".alert-error").text()).contains("Nothing was saved", "Info Graphics");
		assertThat(stored(DiscordWebhookTarget.INFO_GRAPHICS)).isEqualTo(URL);
		submit("/admin/discord-config/save", refused).andExpect(status().is3xxRedirection());
		assertThat(stored(DiscordWebhookTarget.INFO_GRAPHICS)).isEmpty();
	}

	@Test
	void givenFormWithoutLoadedWebhooks_whenConfirmingAReplacement_thenTheStoredWebhookStays() throws Exception {
		// given
		jdbc.update("UPDATE discord_global_config SET standings_forum_webhook_url = ?", OTHER_URL);
		var page = load();
		page.select("input[name^=loadedWebhooks]").remove();

		// when
		var refused = create(page, DiscordWebhookTarget.STANDINGS_FORUM, true);

		// then
		assertThat(refused.select(".alert-error").text()).contains("changed in the meantime");
		assertThat(stored(DiscordWebhookTarget.STANDINGS_FORUM)).isEqualTo(OTHER_URL);
	}

	@Test
	void givenTypedChannelIdWithoutAWebhook_whenSaving_thenTheIdStaysAndThePageSaysSo() throws Exception {
		// when
		var saved = submit("/admin/discord-config/save", load(), "announcementChannelId", TEXT).andExpect(status().is3xxRedirection()).andReturn();
		var page = parse(mockMvc.perform(MockMvcRequestBuilders.get("/admin/discord-config").flashAttrs(saved.getFlashMap())));

		// then
		assertThat(page.select("#announcementChannelId").val()).isEqualTo(TEXT);
		assertThat(page.select(".alert-warning").text()).contains("No webhook was created for: Announcement.").doesNotContain("Info Graphics");

		// when
		var created = create(page, DiscordWebhookTarget.ANNOUNCEMENT, false);

		// then
		assertThat(created.select("#announcementChannelId").val()).as("a used channel ID is done").isEmpty();
	}

	@Test
	void givenDiscordAnswersWithAnError_whenCreating_thenThePageNamesTheReasonAndNothingIsStored() throws Exception {
		assertRefused(403, "{\"message\": \"Missing Permissions\", \"code\": 50013}", "\"Manage Webhooks\"");
		assertRefused(403, "{\"message\": \"Missing Access\", \"code\": 50001}", "cannot see this channel");
		assertRefused(404, "{\"message\": \"Unknown Channel\", \"code\": 10003}", "does not know this channel ID");
		assertRefused(400, "{\"message\": \"Maximum number of webhooks reached (15)\", \"code\": 30007}", "limit of 15 webhooks");
		assertRefused(400, "{\"message\": \"Maximum number of webhooks per guild reached (1000)\", \"code\": 30058}", "limit of 1000 webhooks");
		assertRefused(403, "{\"message\": \"Two factor is required for this operation\", \"code\": 60003}", "two-factor");
		assertRefused(502, "", "did not confirm the new webhook");
		assertRefused(200, "", "did not confirm the new webhook");
	}

	@Test
	void givenActiveTransaction_whenCreating_thenItIsRefusedBeforeDiscordIsAsked() {
		// when / then
		assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
			try {
				creation.create(DiscordWebhookTarget.ANNOUNCEMENT, new DiscordConfigForm(), false);
			} catch (java.io.IOException e) {
				throw new java.io.UncheckedIOException(e);
			}
		})).isInstanceOf(IllegalTransactionStateException.class);
	}

	@Test
	void givenUnknownTarget_whenCreating_thenTheRequestIsRejected() throws Exception {
		// when / then
		mockMvc.perform(MockMvcRequestBuilders.post("/admin/discord-config/create-webhook").with(csrf()).param("target", "OTHER"))
				.andExpect(status().isBadRequest());
	}

	private void assertRefused(int answer, String body, String reason) throws Exception {
		// given
		wm.stubFor(post(urlPathEqualTo(webhooks(TEXT))).willReturn(aResponse().withStatus(answer)
				.withHeader("Content-Type", "application/json").withBody(body)));

		// when
		var page = create(load(), DiscordWebhookTarget.INFO_GRAPHICS, false, "infoGraphicsChannelId", TEXT);

		// then
		assertThat(page.select(".alert-error").text()).contains(reason);
		assertThat(stored(DiscordWebhookTarget.INFO_GRAPHICS)).isEmpty();
	}

	private void channel(String id, int type) {
		wm.stubFor(get(urlPathEqualTo("/api/v10/channels/" + id))
				.willReturn(okJson("{\"id\":\"" + id + "\",\"guild_id\":\"" + GUILD + "\",\"type\":" + type + "}")));
	}

	private static String webhooks(String channelId) {
		return "/api/v10/channels/" + channelId + "/webhooks";
	}

	private String stored(DiscordWebhookTarget target) {
		DiscordGlobalConfig config = configs.findFirstByOrderByIdAsc();
		return target.webhookUrl(config);
	}

	private Document load() throws Exception {
		return parse(mockMvc.perform(MockMvcRequestBuilders.get("/admin/discord-config")).andExpect(status().isOk()));
	}

	private Document create(Document page, DiscordWebhookTarget target, boolean confirmed, String... changes) throws Exception {
		var params = new ArrayList<>(List.of("target", target.name()));
		if (confirmed) params.addAll(List.of("replace", target.name()));
		params.addAll(List.of(changes));
		return parse(submit("/admin/discord-config/create-webhook", page, params.toArray(String[]::new)));
	}

	/** Submits the fields of the shown page as a browser would, with the given names and values changed. */
	private org.springframework.test.web.servlet.ResultActions submit(String path, Document page, String... changes) throws Exception {
		var values = new java.util.LinkedHashMap<String, String>();
		for (var field : page.select("form[action$=/save] :is(input[name]:not([type=checkbox]), textarea[name])")) {
			values.put(field.attr("name"), field.is("textarea") ? field.wholeText() : field.val());
		}
		for (int i = 0; i < changes.length; i += 2) values.put(changes[i], changes[i + 1]);
		var request = MockMvcRequestBuilders.post(path).with(csrf());
		values.forEach(request::param);
		return mockMvc.perform(request);
	}

	private static Document parse(org.springframework.test.web.servlet.ResultActions result) throws Exception {
		return Jsoup.parse(result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
	}
}
