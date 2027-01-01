package org.ctc.discord.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.exception.DiscordAuthException;
import org.ctc.discord.exception.DiscordTransientException;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.integration.OutboundPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class GuildMemberDirectoryTest {
    private static final String GUILD = "123456789012345678";
    private static final String MEMBERS = "https://discord.com/api/v10/guilds/" + GUILD + "/members?limit=1000&after=";

    private final DiscordGlobalConfigRepository configs = mock(DiscordGlobalConfigRepository.class);
    private final DiscordGlobalConfig config = new DiscordGlobalConfig();
    private final DiscordRestClient discord = mock(DiscordRestClient.class);

    @BeforeEach
    void configureGuild() {
        config.setGuildId(GUILD);
        when(configs.findFirstByOrderByIdAsc()).thenReturn(config);
    }

    @Test
    void givenMoreThanOnePage_whenLoading_thenJoinsThemWithoutBots() {
        // given
        var builder = RestClient.builder().baseUrl("https://discord.com/api/v10");
        var server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(MEMBERS + "0")).andRespond(withSuccess(IntStream.rangeClosed(1, 1000).mapToObj(number -> member(number, false))
                .collect(Collectors.joining(",", "[", "]")), MediaType.APPLICATION_JSON));
        server.expect(requestTo(MEMBERS + id(1000))).andRespond(withSuccess("[" + member(1001, false) + "," + member(1002, true) + "]", MediaType.APPLICATION_JSON));

        // when
        var listing = new GuildMemberDirectory(new DiscordRestClient(builder.build()), configs, outbound(true)).load();

        // then
        server.verify();
        assertThat(listing.problem()).isNull();
        assertThat(listing.members()).hasSize(1001).last().isEqualTo(new GuildMemberDirectory.Member(id(1001), "user1001", "Nick 1001",
                Set.of("user1001", "Global 1001", "Nick 1001"), Set.of("500000000000000001")));
        assertThat(listing.toString()).as("names never reach a log").doesNotContain("Nick", "user1");
    }

    @Test
    void givenMissingIntent_whenLoading_thenSaysWhichSwitchToUse() throws Exception {
        when(discord.listGuildMembers(any(), any())).thenThrow(new DiscordAuthException("no", null, true));

        assertThat(directory(true).load()).isEqualTo(new GuildMemberDirectory.Listing(List.of(),
                "Discord does not show the member list. Switch on \"Server Members Intent\" for the bot in the Developer Portal"));
    }

    @Test
    void givenNoAnswer_whenLoading_thenSaysSo() throws Exception {
        when(discord.listGuildMembers(any(), any())).thenThrow(new DiscordTransientException("slow", null));

        assertThat(directory(true).load().problem()).isEqualTo("Discord did not answer, so there are no suggestions");
    }

    @Test
    void givenIntegrationsOffOrNoServer_whenLoading_thenNothingIsAsked() {
        assertThat(directory(false).load().problem()).isEqualTo("Discord is not connected, so there are no suggestions");
        config.setGuildId(null);
        assertThat(directory(true).load().problem()).isEqualTo("Discord is not connected, so there are no suggestions");

        verifyNoInteractions(discord);
    }

    private GuildMemberDirectory directory(boolean enabled) {
        return new GuildMemberDirectory(discord, configs, outbound(enabled));
    }

    private static OutboundPolicy outbound(boolean enabled) {
        return new OutboundPolicy(enabled, new MockEnvironment());
    }

    private static String id(int number) {
        return String.valueOf(300000000000000000L + number);
    }

    private static String member(int number, boolean bot) {
        return """
                {"avatar":null,"flags":0,"joined_at":"2025-03-01T08:00:00+00:00","nick":"Nick %1$d","pending":false,"roles":["500000000000000001"],
                 "user":{"id":"%2$s","username":"user%1$d","avatar":null,"discriminator":"0","public_flags":0,"global_name":"Global %1$d","bot":%3$s},
                 "mute":false,"deaf":false}""".formatted(number, id(number), bot);
    }
}
