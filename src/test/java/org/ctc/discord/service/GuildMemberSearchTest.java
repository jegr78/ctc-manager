package org.ctc.discord.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.Clock;
import org.ctc.discord.DiscordRateLimitInterceptor;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.exception.DiscordDisabledException;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.discord.service.GuildMemberSearch.MemberHit;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.integration.OutboundPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class GuildMemberSearchTest {
    private static final String GUILD = "123456789012345678";
    private static final String MEMBERS = "https://discord.com/api/v10/guilds/" + GUILD + "/members/search";

    /** Members as Discord sends them, with a nickname, with a global name only, with neither, and a bot. */
    private static final String PRODUCTION_ANSWER = """
            [{"avatar":null,"banner":null,"communication_disabled_until":null,"flags":0,"joined_at":"2024-02-11T18:22:07.114000+00:00",
              "nick":"Test Nick","pending":false,"premium_since":null,"roles":["223456789012345678"],"unusual_dm_activity_until":null,
              "user":{"id":"300000000000000001","username":"test.nick","avatar":"a1b2","discriminator":"0","public_flags":0,"flags":0,
                "banner":null,"accent_color":null,"global_name":"Test Global One","avatar_decoration_data":null,"collectibles":null,
                "display_name_styles":null,"banner_color":null,"clan":null,"primary_guild":null},
              "mute":false,"deaf":false},
             {"avatar":null,"flags":0,"joined_at":"2025-03-01T08:00:00+00:00","nick":null,"pending":false,"premium_since":null,"roles":[],
              "user":{"id":"300000000000000002","username":"test.global","avatar":null,"discriminator":"0","public_flags":0,"global_name":"Test Global Two"},
              "mute":false,"deaf":false},
             {"avatar":null,"flags":0,"joined_at":"2025-03-01T08:00:00+00:00","nick":null,"pending":false,"premium_since":null,"roles":[],
              "user":{"id":"300000000000000003","username":"test.plain","avatar":null,"discriminator":"0","public_flags":0,"global_name":null},
              "mute":false,"deaf":false},
             {"avatar":null,"flags":0,"joined_at":"2025-03-01T08:00:00+00:00","nick":null,"pending":false,"premium_since":null,"roles":[],
              "user":{"id":"300000000000000004","username":"Test Bot","avatar":null,"discriminator":"1234","public_flags":65536,"bot":true,"global_name":null},
              "mute":false,"deaf":false}]
            """;

    private final DiscordGlobalConfigRepository configs = mock(DiscordGlobalConfigRepository.class);
    private final DiscordGlobalConfig config = new DiscordGlobalConfig();
    private final RestClient.Builder builder = RestClient.builder().baseUrl("https://discord.com/api/v10");
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    @BeforeEach
    void configureGuild() {
        config.setGuildId(GUILD);
        when(configs.findFirstByOrderByIdAsc()).thenReturn(config);
    }

    @Test
    void givenProductionPayload_whenSearching_thenPeopleAreNamedAsTheServerShowsThem() throws Exception {
        // given
        server.expect(requestTo(MEMBERS + "?query=te%2Bst%26%7Bx%7D%25%20%C3%BC&limit=20")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(PRODUCTION_ANSWER, MediaType.APPLICATION_JSON));

        // when
        var hits = search().search(" @te+st&{x}% \u00FC ");

        // then
        assertThat(hits).as("without the bot").containsExactly(new MemberHit("300000000000000001", "test.nick", "Test Nick"),
                new MemberHit("300000000000000002", "test.global", "Test Global Two"),
                new MemberHit("300000000000000003", "test.plain", "test.plain"));
        assertThat(hits.toString()).as("names never reach a log").doesNotContain("Nick", "Global", "test.");
        server.verify();
    }

    @Test
    void givenUselessText_whenSearching_thenItIsRefusedWithoutARequestOrAnEcho() {
        // when / then
        for (var text : new String[] {null, " ", " @ ", "x".repeat(65)}) {
            assertThatThrownBy(() -> search().search(text)).isInstanceOf(BusinessRuleException.class).hasMessageNotContaining("xx");
        }
        server.verify();
    }

    @Test
    void givenNoServer_whenSearching_thenTheSettingIsNamed() {
        // given
        config.setGuildId("");

        // when / then
        assertThatThrownBy(() -> search().search("test")).isInstanceOf(BusinessRuleException.class).hasMessageContaining("Guild ID");
        when(configs.findFirstByOrderByIdAsc()).thenReturn(null);
        assertThatThrownBy(() -> search().search("test")).isInstanceOf(BusinessRuleException.class).hasMessageContaining("Guild ID");
        server.verify();
    }

    @Test
    void givenDisabledOutbound_whenSearching_thenNothingIsSent() {
        // given
        var environment = new MockEnvironment();
        environment.setActiveProfiles("recovery-check");
        builder.requestInterceptor(new DiscordRateLimitInterceptor(Clock.systemUTC(), "0", "", 0, new OutboundPolicy(true, environment)));

        // when / then
        assertThatThrownBy(() -> search().search("test")).isInstanceOf(DiscordDisabledException.class);
        server.verify();
    }

    private GuildMemberSearch search() {
        return new GuildMemberSearch(new DiscordRestClient(builder.build()), configs);
    }
}
