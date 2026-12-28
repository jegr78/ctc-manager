package org.ctc.discord;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class DiscordWebhookUrlsTest {

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = {
			"https://discord.com/api/webhooks/123/SyntheticToken_abc-123 | https://discord.com/api/webhooks/123/***",
			"https://discord.com/api/v10/webhooks/123/SyntheticToken_abc-123 | https://discord.com/api/v10/webhooks/123/***",
			"https://discordapp.com/webhooks/123/SyntheticToken_abc-123?wait=true | https://discordapp.com/webhooks/123/***?wait=true",
			"https://discord.com/API/Webhooks/123/SyntheticToken_abc-123 | https://discord.com/API/Webhooks/123/***",
			"not a webhook url | not a webhook url"})
	void givenWebhookUrl_whenRedacted_thenOnlyTheTokenIsHidden(String url, String expected) {
		// when / then
		assertThat(DiscordWebhookUrls.redact(url)).isEqualTo(expected);
	}

	@Test
	void givenNoUrl_whenRedacted_thenNull() {
		// when / then
		assertThat(DiscordWebhookUrls.redact(null)).isNull();
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = {
			"https://discord.com/api/webhooks/123/Token | https://discordapp.com/api/v10/webhooks/123/Token?wait=true | true",
			"https://discord.com/api/webhooks/123/Token | https://discord.com/api/webhooks/123/token | false",
			"https://discord.com/api/webhooks/123/Token | https://discord.com/api/webhooks/124/Token | false",
			"https://discord.com/api/webhooks/123/Token | '' | false",
			"nothing | nothing | false"})
	void givenTwoUrls_whenCompared_thenIdAndTokenDecide(String first, String second, boolean same) {
		// when / then
		assertThat(DiscordWebhookUrls.sameWebhook(first, second)).isEqualTo(same);
	}

	@Test
	void givenUrls_whenFingerprinted_thenOnlyEqualUrlsMatchAndNoTokenShows() {
		// given
		String url = "https://discord.com/api/webhooks/123/Token";

		// when / then
		assertThat(DiscordWebhookUrls.fingerprint(url)).isEqualTo(DiscordWebhookUrls.fingerprint(url))
				.isNotEqualTo(DiscordWebhookUrls.fingerprint("")).doesNotContain("Token");
		assertThat(DiscordWebhookUrls.fingerprint(null)).as("no webhook is always the same").isEqualTo(DiscordWebhookUrls.fingerprint(""));
	}
}
