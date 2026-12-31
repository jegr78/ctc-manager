package org.ctc.discord;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class TeamCardGuildCommandRegistrationTest {

    @Test
    void givenExplicitRegistration_whenPosting_thenUpsertOnlyTheTeamCardCommand() throws Exception {
        // given
        var builder = RestClient.builder().baseUrl("https://discord.com/api/v10").defaultHeader("Authorization", "Bot test-existing-token");
        var server = MockRestServiceServer.bindTo(builder).build();
        var discord = new DiscordRestClient(builder.build());
        server.expect(requestTo("https://discord.com/api/v10/applications/900/guilds/100/commands"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("""
                        {"type":1,"name":"teamcard","description":"The current card of a team","options":[
                          {"type":3,"name":"name","description":"Team name or short name","required":true,"autocomplete":true}]}""", JsonCompareMode.STRICT))
                .andRespond(withSuccess("{\"id\":\"802\",\"guild_id\":\"100\",\"name\":\"teamcard\"}", MediaType.APPLICATION_JSON));
        // when
        discord.registerTeamCardGuildCommand("900", "100");
        // then
        server.verify();
    }
}
