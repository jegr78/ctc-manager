package org.ctc.e2e.discord;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.ViewportSize;
import org.ctc.TestHelper;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.e2e.PlaywrightConfig;
import org.ctc.testsupport.LocalWireMock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@Tag("e2e")
class DiscordConfigPageE2ETest extends PlaywrightConfig {

	@RegisterExtension
	static WireMockExtension wm = LocalWireMock.server();

	@Autowired
	DiscordGlobalConfigRepository repo;

	@DynamicPropertySource
	static void overrideDiscordConfig(DynamicPropertyRegistry registry) {
		registry.add("app.discord.base-url", () -> wm.baseUrl() + "/api/v10");
		registry.add("app.discord.bot-token", () -> "e2e-bot-token");
		registry.add("app.discord.allowed-hosts", () -> "discord.com,localhost,127.0.0.1");
		registry.add("app.discord.rate-limit.jitter-ms", () -> "0");
		registry.add("app.discord.rate-limit.fivexx-backoff-ms", () -> "10,10,10");
	}

	@Autowired
	private TestHelper testHelper;

	@BeforeEach
	void setUp() {
		setupPage();
		wm.resetAll();
		testHelper.resetDiscordConfig();
	}

	@AfterEach
	void tearDown() {
		teardownPage();
		testHelper.resetDiscordConfig();
	}

	@Test
	void givenEmptySeedRow_whenLoadDesktopPage_thenRendersNotConfiguredBadges() {
		page.navigate(url("/admin/discord-config"));

		assertThat(page).hasURL(url("/admin/discord-config"));
		assertThat(page.locator("h1")).containsText("Discord Config");
		assertThat(page.locator(".badge-warning").first()).isVisible();
	}

	@Test
	void givenEmptySeedRow_whenLoadMobilePage_thenFormStillRenders() {
		try (BrowserContext mobileContext = browser.newContext(
				new com.microsoft.playwright.Browser.NewContextOptions()
						.setViewportSize(new ViewportSize(375, 667)))) {
			Page mobile = mobileContext.newPage();
			mobile.navigate(url("/admin/discord-config"));

			assertThat(mobile.locator("h1")).containsText("Discord Config");
			assertThat(mobile.locator("#vsEmojiName")).hasValue("CTC");
		}
	}

	@Test
	void givenFilledForm_whenSave_thenSuccessBadgeAndFieldsPersist() {
		page.navigate(url("/admin/discord-config"));

		page.fill("#guildId", "123456789012345678");
		page.fill("#vsEmojiName", "CTC");
		page.click("button:has-text('Save')");

		assertThat(page.locator(".alert-success")).containsText("Configuration saved.");
		assertThat(page.locator("#guildId")).hasValue("123456789012345678");
	}

	@Test
	void givenTestConnectionClicked_whenWireMockReturns200_thenSuccessBadgeShown() {
		wm.stubFor(get(urlPathEqualTo("/api/v10/users/@me"))
				.willReturn(okJson("{\"id\":\"42\",\"username\":\"CTC-Bot\",\"discriminator\":\"0001\"}")));

		page.navigate(url("/admin/discord-config"));
		page.click("button:has-text('Test Connection')");

		assertThat(page.locator(".alert-success")).containsText("Connected as CTC-Bot");
	}

	@Test
	void givenEmptyGuildId_whenLoadPage_thenRefreshButtonsAreDisabled() {
		page.navigate(url("/admin/discord-config"));

		assertThat(page.locator("button:has-text('Refresh Server Roles')")).isDisabled();
		assertThat(page.locator("button:has-text('Refresh Emoji Cache')")).isDisabled();
		assertThat(page.locator("button:has-text('Test Announcement Webhook')")).isDisabled();
	}

	@Test
	void givenUnsavedInput_whenWebhookIsCreatedAndReplaced_thenInputStaysAndEnterStillSaves() {
		// given
		String channel = "200000000000000002";
		String url = "https://discord.com/api/webhooks/400000000000000004/Synthetic-token";
		wm.stubFor(get(urlPathEqualTo("/api/v10/users/@me")).willReturn(okJson("{\"id\":\"300000000000000003\",\"username\":\"CTC-Bot\"}")));
		wm.stubFor(get(urlPathEqualTo("/api/v10/channels/" + channel))
				.willReturn(okJson("{\"id\":\"" + channel + "\",\"guild_id\":\"123456789012345678\",\"type\":0}")));
		wm.stubFor(get(urlPathEqualTo("/api/v10/channels/" + channel + "/webhooks")).willReturn(okJson("[]")));
		wm.stubFor(post(urlPathEqualTo("/api/v10/channels/" + channel + "/webhooks")).willReturn(okJson("{\"id\":\"400000000000000004\","
				+ "\"name\":\"CTC Manager\",\"token\":\"Synthetic-token\",\"url\":\"" + url + "\"}")));
		page.navigate(url("/admin/discord-config"));
		page.fill("#guildId", "123456789012345678");
		page.press("#guildId", "Enter");
		assertThat(page.locator(".alert-success")).containsText("Configuration saved.");

		// when
		page.fill("#vsEmojiName", "Unsaved");
		page.fill("#announcementChannelId", channel);
		page.click("[data-webhook=ANNOUNCEMENT] button");

		// then
		assertThat(page.locator(".alert-success")).containsText("The Announcement webhook was created and stored.");
		assertThat(page.locator("#announcementWebhookUrl")).hasValue(url);
		assertThat(page.locator("#vsEmojiName")).hasValue("Unsaved");
		org.assertj.core.api.Assertions.assertThat(repo.findFirstByOrderByIdAsc().getVsEmojiName()).isEqualTo("CTC");

		// when
		page.fill("#announcementChannelId", channel);
		page.click("[data-webhook=ANNOUNCEMENT] button");

		// then
		assertThat(page.locator(".alert-error")).containsText("Replace the stored webhook");

		// when
		String newUrl = "https://discord.com/api/webhooks/400000000000000005/Synthetic-token-2";
		wm.stubFor(post(urlPathEqualTo("/api/v10/channels/" + channel + "/webhooks")).willReturn(okJson("{\"id\":\"400000000000000005\","
				+ "\"name\":\"CTC Manager\",\"token\":\"Synthetic-token-2\",\"url\":\"" + newUrl + "\"}")));
		page.check("[data-webhook=ANNOUNCEMENT] input[name=replace]");
		page.click("[data-webhook=ANNOUNCEMENT] button");

		// then
		assertThat(page.locator(".alert-success")).containsText("The Announcement webhook was created and stored.");
		assertThat(page.locator("#announcementWebhookUrl")).hasValue(newUrl);

		// when
		page.press("#vsEmojiName", "Enter");

		// then
		assertThat(page.locator(".alert-success")).containsText("Configuration saved.");
		assertThat(page.locator("#vsEmojiName")).hasValue("Unsaved");
		assertThat(page.locator("#announcementWebhookUrl")).hasValue(newUrl);
	}
}
