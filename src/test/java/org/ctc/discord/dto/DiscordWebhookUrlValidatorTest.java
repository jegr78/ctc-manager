package org.ctc.discord.dto;

import static org.assertj.core.api.Assertions.assertThat;

import org.ctc.discord.DiscordHostValidator;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DiscordWebhookUrlValidatorTest {

    @ParameterizedTest
    @CsvSource({
            "'', true",
            "https://discord.com/api/webhooks/100/abc-token_XYZ, true",
            "https://discordapp.com/api/webhooks/555/legacy-token, true",
            "https://discord.com/api/v10/webhooks/9876/some-token, true",
            "https://discord.com/api/webhooks/123/token?wait=true, true",
            "https://evil.com/api/webhooks/1/abc, false",
            "http://discord.com/api/webhooks/1/abc, false",
            "http://discord-standin:8790/api/webhooks/1/abc, false",
            "https://discord.com/api/webhooks/abc/token, false"})
    void givenProductionHosts_whenValidating_thenTheFormerPatternDecides(String url, boolean valid) {
        // when / then
        assertThat(new DiscordWebhookUrlValidator(new DiscordHostValidator("discord.com")).isValid(url, null))
                .as(url).isEqualTo(valid);
    }

    @ParameterizedTest
    @CsvSource({
            "http://discord-standin:8790/api/webhooks/1/abc, true",
            "http://discord-standin:8790/api/v10/webhooks/1/abc?wait=true, true",
            "http://other-host:8790/api/webhooks/1/abc, false",
            "http://discord-standin:8790/api/hooks/1/abc, false"})
    void givenStandinAllowed_whenValidating_thenItsWebhooksPass(String url, boolean valid) {
        // when / then
        assertThat(new DiscordWebhookUrlValidator(new DiscordHostValidator("discord-standin")).isValid(url, null))
                .as(url).isEqualTo(valid);
    }
}
