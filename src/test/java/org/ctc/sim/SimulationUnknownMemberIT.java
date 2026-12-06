package org.ctc.sim;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.ctc.TestHelper;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TeamPickChannelBinding;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamPickChannelBindingRepository;
import org.ctc.domain.repository.TeamRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"dev", "sim"})
@Tag("integration")
class SimulationUnknownMemberIT {

    private static final String DENIED = "Picks changed or are unavailable. Use /picks to reload the current submission.";

    @RegisterExtension
    static WireMockExtension standin = WireMockExtension.newInstance().options(options().dynamicPort()).build();

    @DynamicPropertySource
    static void standin(DynamicPropertyRegistry registry) {
        registry.add("app.discord.base-url", () -> standin.baseUrl() + "/api/v10");
        registry.add("app.discord.allowed-hosts", () -> "localhost");
        registry.add("app.discord.attachment-hosts", () -> "localhost");
        registry.add("app.sim.standin-host", () -> "localhost");
        registry.add("app.sim.standin-url", standin::baseUrl);
        registry.add("app.discord.bot-token", () -> "sim-token");
        registry.add("app.sim.first-reply-wait", () -> "10s");
    }

    @Autowired MockMvc mvc;
    @Autowired DiscordGlobalConfigRepository configs;
    @Autowired TeamPickChannelBindingRepository bindings;
    @Autowired SeasonRepository seasons;
    @Autowired TeamRepository teams;
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    @Autowired ObjectMapper json;

    Season season;
    boolean createdConfig;
    String previousGuildId;
    final List<Team> createdTeams = new ArrayList<>();

    @BeforeEach
    void boundTeamChannel() {
        standin.resetAll();
        standin.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(204)));
        standin.stubFor(get(urlPathEqualTo("/api/v10/guilds/900")).willReturn(okJson("""
                {"id": "900", "owner_id": "1"}""")));
        standin.stubFor(get(urlPathEqualTo("/api/v10/channels/10")).willReturn(okJson("""
                {"id": "10", "guild_id": "900", "type": 0, "permission_overwrites": [
                  {"id": "900", "type": 0, "allow": "0", "deny": "1024"},
                  {"id": "20", "type": 1, "allow": "1024", "deny": "0"},
                  {"id": "21", "type": 1, "allow": "1024", "deny": "0"}]}""")));
        standin.stubFor(get(urlPathEqualTo("/api/v10/guilds/900/roles")).willReturn(okJson("""
                [{"id": "900", "permissions": "0"}]""")));
        standin.stubFor(get(urlPathEqualTo("/api/v10/guilds/900/members/20")).willReturn(okJson("""
                {"user": {"id": "20", "username": "known"}, "roles": []}""")));
        standin.stubFor(get(urlPathEqualTo("/api/v10/guilds/900/members/21")).willReturn(aResponse().withStatus(404)
                .withHeader("Content-Type", "application/json").withBody("""
                {"message": "Unknown Member", "code": 10007}""")));
        tx.executeWithoutResult(status -> {
            var config = configs.findFirstByOrderByIdAsc();
            createdConfig = config == null;
            if (createdConfig) config = new DiscordGlobalConfig();
            previousGuildId = config.getGuildId();
            config.setGuildId("900");
            configs.save(config);
            var fixture = helper.createFullSeasonFixture("Test_SimMember" + UUID.randomUUID().toString().substring(0, 6));
            season = fixture.season();
            createdTeams.addAll(List.of(fixture.homeTeam(), fixture.awayTeam()));
            bindings.save(new TeamPickChannelBinding(season, fixture.homeTeam(), "900", "10"));
        });
    }

    @AfterEach
    void cleanUp() {
        tx.executeWithoutResult(status -> {
            bindings.deleteAll(bindings.findByGuildIdAndChannelId("900", "10"));
            var config = configs.findFirstByOrderByIdAsc();
            if (createdConfig) {
                configs.delete(config);
            } else {
                config.setGuildId(previousGuildId);
                configs.save(config);
            }
        });
        helper.deleteSeasonCascade(seasons.findById(season.getId()).orElseThrow());
        teams.deleteAll(createdTeams);
    }

    @Test
    void givenMemberDiscordKnows_whenRunningPicks_thenTheAccessCheckPasses() throws Exception {
        // when
        var answer = picks("m1", "20");

        // then
        assertThat(answer).as("the control case reaches the picks flow").isNotEqualTo(DENIED);
    }

    @Test
    void givenMemberDiscordDoesNotKnow_whenRunningPicks_thenThePrivateRefusalFollows() throws Exception {
        // when
        var answer = picks("m2", "21");

        // then
        assertThat(answer).as("a member lookup answered 404 ends in the normal private refusal").isEqualTo(DENIED);
    }

    private String picks(String interactionId, String userId) throws Exception {
        mvc.perform(post("/sim/discord/interactions").contentType(MediaType.APPLICATION_JSON).content("""
                        {"id": "%s", "guildId": "900", "channelId": "10", "userId": "%s", "userName": "Driver",
                         "kind": "COMMAND", "action": "picks", "values": {}}""".formatted(interactionId, userId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("deferred"));
        var path = "/sim/interactions/" + interactionId + "/followups";
        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> standin.verify(postRequestedFor(urlPathEqualTo(path))));
        var body = standin.findAll(postRequestedFor(urlPathEqualTo(path))).getFirst().getBodyAsString();
        return json.readTree(body).path("message").path("content").asText();
    }
}
