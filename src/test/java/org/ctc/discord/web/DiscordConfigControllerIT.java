package org.ctc.discord.web;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

import org.ctc.TestHelper;
import org.ctc.testsupport.LocalWireMock;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
class DiscordConfigControllerIT {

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
	private DiscordGlobalConfigRepository configRepo;

	@Autowired
	private org.ctc.discord.DiscordRoleCache roleCache;

	@Autowired
	private TestHelper testHelper;

	@BeforeEach
	void resetWireMockAndConfigSeed() {
		wm.resetAll();
		testHelper.resetDiscordConfig();
	}

	@AfterEach
	void resetDiscordConfig() {
		testHelper.resetDiscordConfig();
	}

	@Test
	void givenSeedRow_whenGetView_thenRendersFormWithNotConfiguredBadges() throws Exception {
		mockMvc.perform(MockMvcRequestBuilders.get("/admin/discord-config"))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/discord-config"))
				.andExpect(content().string(Matchers.containsString("Discord Config")))
				.andExpect(content().string(Matchers.containsString("not configured")));
	}

	@Test
	void givenCsrfAndValidForm_whenPostSave_thenRedirectsWithSuccessFlash() throws Exception {
		mockMvc.perform(MockMvcRequestBuilders.post("/admin/discord-config/save")
						.with(csrf())
						.param("guildId", "123456789012345678")
						.param("announcementWebhookUrl", "")
						.param("raceResultsForumChannelId", "")
						.param("standingsForumChannelId", "")
						.param("vsEmojiName", "CTC")
						.param("botApplicationId", ""))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attribute("successMessage", "Configuration saved."));
	}

	@Test
	void givenCsrfAndWireMock200_whenPostTestConnection_thenFlashesSuccess() throws Exception {
		wm.stubFor(get(urlPathEqualTo("/api/v10/users/@me"))
				.willReturn(okJson("{\"id\":\"42\",\"username\":\"CTC-Bot\",\"discriminator\":\"0001\"}")));

		mockMvc.perform(MockMvcRequestBuilders.post("/admin/discord-config/test-connection").with(csrf()))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attribute("successMessage", "Connected as CTC-Bot"));
	}

	@Test
	void givenCsrfAndWireMock401_whenPostTestConnection_thenFlashesAuthCategory() throws Exception {
		wm.stubFor(get(urlPathEqualTo("/api/v10/users/@me"))
				.willReturn(aResponse().withStatus(401)
						.withHeader("Content-Type", "application/json")
						.withBody("{\"message\":\"Unauthorized\",\"code\":0}")));

		mockMvc.perform(MockMvcRequestBuilders.post("/admin/discord-config/test-connection").with(csrf()))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attribute("errorCategory", "auth"));
	}

	@Test
	void givenCsrfAndConfiguredGuildAndRoleList_whenPostRefreshRolesCache_thenFlashesSuccessAndPopulatesCache() throws Exception {
		// given — seed guildId so the precondition check passes
		mockMvc.perform(MockMvcRequestBuilders.post("/admin/discord-config/save")
						.with(csrf())
						.param("guildId", "123456789012345678")
						.param("vsEmojiName", "CTC"))
				.andExpect(status().is3xxRedirection());

		wm.stubFor(get(urlPathEqualTo("/api/v10/guilds/123456789012345678/roles"))
				.willReturn(okJson("[{\"id\":\"100\",\"name\":\"Admin\",\"position\":5},{\"id\":\"101\",\"name\":\"Member\",\"position\":1}]")));
		wm.stubFor(get(urlPathEqualTo("/api/v10/users/@me"))
				.willReturn(okJson("{\"id\":\"bot-id-42\",\"username\":\"CTC-Bot\",\"discriminator\":\"0001\"}")));

		// when / then
		mockMvc.perform(MockMvcRequestBuilders.post("/admin/discord-config/refresh-roles-cache").with(csrf()))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attribute("successMessage", "Server roles refreshed (2 entries)."));

		// and — cache is populated after the POST
		assertThat(roleCache.snapshot()).hasSize(2);
		assertThat(roleCache.get("100").name()).isEqualTo("Admin");
	}

	@Test
	void givenCsrfAndConfiguredGuildAndEmojiList_whenPostRefreshEmojiCache_thenFlashesSuccess() throws Exception {
		// Seed the guildId so refreshEmojiCache passes the precondition check
		mockMvc.perform(MockMvcRequestBuilders.post("/admin/discord-config/save")
						.with(csrf())
						.param("guildId", "123456789012345678")
						.param("vsEmojiName", "CTC"))
				.andExpect(status().is3xxRedirection());

		wm.stubFor(get(urlPathEqualTo("/api/v10/guilds/123456789012345678/emojis"))
				.willReturn(okJson("[{\"id\":\"100\",\"name\":\"flag_de\"},{\"id\":\"101\",\"name\":\"trophy\"}]")));

		mockMvc.perform(MockMvcRequestBuilders.post("/admin/discord-config/refresh-emoji-cache").with(csrf()))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attribute("successMessage", "Emoji cache refreshed (2 entries)."));
	}

	@Test
	void givenSignupChannel_whenSavingChangingAndClearingIt_thenOnlyAnIdIsStoredAndShown() throws Exception {
		// when
		saveSignupChannel("123456789012345678").andExpect(status().is3xxRedirection());

		// then
		assertThat(configRepo.findFirstByOrderByIdAsc().getSignupChannelId()).isEqualTo("123456789012345678");
		var page = org.jsoup.Jsoup.parse(mockMvc.perform(MockMvcRequestBuilders.get("/admin/discord-config")).andReturn().getResponse().getContentAsString());
		assertThat(page.select("label[for=signupChannelId]").text()).isEqualTo("Signups and roster requests channel ID");
		assertThat(page.select("#signupChannelId-hint").text()).contains("team signups", "roster requests");
		assertThat(page.select("#signupChannelId").val()).isEqualTo("123456789012345678");

		// when
		var refused = saveSignupChannel("system-messages").andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

		// then
		assertThat(org.jsoup.Jsoup.parse(refused).select("#signupChannelId-error").text()).contains("Must be a Discord snowflake");
		assertThat(configRepo.findFirstByOrderByIdAsc().getSignupChannelId()).isEqualTo("123456789012345678");

		// when
		saveSignupChannel("").andExpect(status().is3xxRedirection());

		// then
		assertThat(configRepo.findFirstByOrderByIdAsc().getSignupChannelId()).isNull();
	}

	@Test
	void givenTeamManagerRole_whenSavingChangingAndClearingIt_thenOnlyAnIdIsStoredAndShown() throws Exception {
		// when
		saveSetting("teamManagerRoleId", "123456789012345678").andExpect(status().is3xxRedirection());

		// then
		assertThat(configRepo.findFirstByOrderByIdAsc().getTeamManagerRoleId()).isEqualTo("123456789012345678");
		var page = org.jsoup.Jsoup.parse(mockMvc.perform(MockMvcRequestBuilders.get("/admin/discord-config")).andReturn().getResponse().getContentAsString());
		assertThat(page.select("label[for=teamManagerRoleId]").text()).isEqualTo("Team Manager role ID");
		assertThat(page.select("#teamManagerRoleId").val()).isEqualTo("123456789012345678");
		assertThat(page.select("#teamManagerRoleId-hint").text()).contains("besides their team role", "/roster");

		// when
		var refused = saveSetting("teamManagerRoleId", "Team Manager").andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

		// then
		assertThat(org.jsoup.Jsoup.parse(refused).select("#teamManagerRoleId-error").text()).contains("Must be a Discord snowflake");
		assertThat(configRepo.findFirstByOrderByIdAsc().getTeamManagerRoleId()).isEqualTo("123456789012345678");

		// when
		saveSetting("teamManagerRoleId", "").andExpect(status().is3xxRedirection());

		// then
		assertThat(configRepo.findFirstByOrderByIdAsc().getTeamManagerRoleId()).isNull();
	}

	private org.springframework.test.web.servlet.ResultActions saveSignupChannel(String channelId) throws Exception {
		return saveSetting("signupChannelId", channelId);
	}

	private org.springframework.test.web.servlet.ResultActions saveSetting(String field, String value) throws Exception {
		return mockMvc.perform(MockMvcRequestBuilders.post("/admin/discord-config/save").with(csrf())
				.param("vsEmojiName", "CTC").param(field, value));
	}
}
