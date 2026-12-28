package org.ctc.discord;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** Pins the documented shape of Discord's API v10, not a shortened stub. */
class DiscordWebhookProductionFormatTest {

	private static final String API = "https://discord.com/api/v10";
	private static final String CHANNEL = "199737254929760256";
	private static final String TOKEN = "Synthetic-Token_0123456789-abcdefghijklmnopqrstuvwxyz-ABCDEFGHIJKLMN";
	private static final String WEBHOOK = """
			{"application_id":"658822586720976555","avatar":"689161dc90ac261d00f1608694ac6bfd","channel_id":"%s",
			"guild_id":"199737254929760257","id":"752831914402115456","name":"CTC Manager","type":1,"token":"%s",
			"url":"https://discord.com/api/webhooks/752831914402115456/%s",
			"user":{"id":"658822586720976907","username":"Clyde","avatar":"689161dc90ac261d00f1608694ac6bfd",
			"discriminator":"0","public_flags":65536,"flags":65536,"bot":true,"banner":null,"accent_color":null,"global_name":null}}
			""".formatted(CHANNEL, TOKEN, TOKEN);

	private MockRestServiceServer discord;
	private DiscordRestClient client;

	@BeforeEach
	void setUp() {
		var builder = RestClient.builder().baseUrl(API).defaultHeader("Authorization", "Bot synthetic");
		discord = MockRestServiceServer.bindTo(builder).build();
		client = new DiscordRestClient(builder.build());
	}

	@Test
	void givenChannel_whenCreatingAWebhook_thenRequestAndAnswerHaveTheProductionFormat() throws Exception {
		// given
		discord.expect(requestTo(API + "/channels/" + CHANNEL + "/webhooks")).andExpect(method(HttpMethod.POST))
				.andExpect(header("Authorization", "Bot synthetic"))
				.andExpect(content().contentType(MediaType.APPLICATION_JSON))
				.andExpect(content().string("{\"name\":\"CTC Manager\",\"avatar\":\"data:image/png;base64,QUJD\"}"))
				.andRespond(withSuccess(WEBHOOK, MediaType.APPLICATION_JSON));

		// when
		var webhook = client.createWebhook(CHANNEL, "CTC Manager", "data:image/png;base64,QUJD");

		// then
		discord.verify();
		assertThat(webhook.executableUrl()).isEqualTo("https://discord.com/api/webhooks/752831914402115456/" + TOKEN);
		assertThat(webhook.belongsTo("658822586720976907")).isTrue();
		assertThat(webhook.toString()).as("no log may show the token").doesNotContain(TOKEN).doesNotContain("api/webhooks");
	}

	@Test
	void givenBotUserAndForeignWebhooks_whenListing_thenOwnerAndMissingTokensAreRecognised() throws Exception {
		// given
		String foreignApp = """
				{"application_id":"158822586720976555","avatar":null,"channel_id":"%s","guild_id":"199737254929760257",
				"id":"852831914402115456","name":"CTC Manager","type":1,
				"user":{"id":"158822586720976907","username":"Other","discriminator":"0","avatar":null}}""".formatted(CHANNEL);
		String follower = """
				{"type":2,"id":"752831914402115457","name":"Guildy name","avatar":null,"channel_id":"%s",
				"guild_id":"199737254929760257","application_id":null,"source_guild":{"id":"56188498421443265","name":"Guildy","icon":null},
				"source_channel":{"id":"5618852344134324","name":"announcements"},
				"user":{"id":"53908232506183680","username":"Mason","discriminator":"0","avatar":null}}""".formatted(CHANNEL);
		discord.expect(requestTo(API + "/channels/" + CHANNEL + "/webhooks")).andExpect(method(HttpMethod.GET))
				.andRespond(withSuccess("[" + foreignApp + "," + follower + "," + WEBHOOK + "]", MediaType.APPLICATION_JSON));

		// when
		var webhooks = client.listWebhooks(CHANNEL);

		// then
		assertThat(webhooks).extracting(hook -> hook.belongsTo("658822586720976907")).containsExactly(false, false, true);
		assertThat(webhooks).extracting(hook -> hook.executableUrl() != null).containsExactly(false, false, true);
	}

	@Test
	void givenAnswerWithTokenButWithoutUrl_whenListing_thenTheUrlIsBuiltFromIdAndToken() throws Exception {
		// given
		discord.expect(requestTo(API + "/channels/" + CHANNEL + "/webhooks"))
				.andRespond(withSuccess("[{\"id\":\"752831914402115456\",\"type\":1,\"name\":\"CTC Manager\",\"token\":\"" + TOKEN + "\"}]",
						MediaType.APPLICATION_JSON));

		// when
		var webhook = client.listWebhooks(CHANNEL).getFirst();

		// then
		assertThat(webhook.executableUrl()).isEqualTo("https://discord.com/api/webhooks/752831914402115456/" + TOKEN);
		assertThat(webhook.belongsTo("658822586720976907")).as("without a creator nobody owns it").isFalse();
	}

	@Test
	void givenForumChannel_whenReadingIt_thenServerAndTypeAreKnown() throws Exception {
		// given
		discord.expect(requestTo(API + "/channels/" + CHANNEL)).andExpect(method(HttpMethod.GET))
				.andRespond(withSuccess("""
						{"id":"%s","guild_id":"199737254929760257","name":"standings","type":15,"position":6,"parent_id":null,
						"permission_overwrites":[],"rate_limit_per_user":0,"nsfw":false,"topic":null,"last_message_id":null,
						"flags":16,"available_tags":[],"default_reaction_emoji":null,"default_sort_order":null,"default_forum_layout":0}
						""".formatted(CHANNEL), MediaType.APPLICATION_JSON));

		// when
		var channel = client.fetchAccessChannel(CHANNEL);

		// then
		assertThat(channel.guildId()).isEqualTo("199737254929760257");
		assertThat(channel.type()).isEqualTo(15);
	}
}
