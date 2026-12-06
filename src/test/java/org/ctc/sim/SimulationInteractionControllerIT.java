package org.ctc.sim;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.time.Duration;
import org.awaitility.Awaitility;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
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

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"dev", "sim"})
@Tag("integration")
class SimulationInteractionControllerIT {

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

    boolean createdConfig;
    String previousGuildId;

    @BeforeEach
    void guild() {
        standin.resetAll();
        standin.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(204)));
        var config = configs.findFirstByOrderByIdAsc();
        createdConfig = config == null;
        if (createdConfig) config = new DiscordGlobalConfig();
        previousGuildId = config.getGuildId();
        config.setGuildId("900");
        configs.save(config);
    }

    @AfterEach
    void restoreGuild() {
        var config = configs.findFirstByOrderByIdAsc();
        if (createdConfig) {
            configs.delete(config);
        } else {
            config.setGuildId(previousGuildId);
            configs.save(config);
        }
    }

    @Test
    void givenStatsCommand_whenPosting_thenDeferredAndThePrivateAnswerFollows() throws Exception {
        // when
        mvc.perform(post("/sim/discord/interactions").contentType(MediaType.APPLICATION_JSON).content("""
                        {"id": "s1", "guildId": "900", "channelId": "10", "userId": "20", "userName": "Test Driver",
                         "kind": "COMMAND", "action": "stats", "values": {"name": ["Nobody Known Here"]}, "subcommand": "driver"}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("deferred"));

        // then
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> standin.verify(
                postRequestedFor(urlPathEqualTo("/sim/interactions/s1/followups"))
                        .withRequestBody(matchingJsonPath("$.visibility", com.github.tomakehurst.wiremock.client.WireMock.equalTo("private")))
                        .withRequestBody(matchingJsonPath("$.message.content"))));
    }

    @Test
    void givenOtherGuild_whenPosting_thenPrivateRefusalReturned() throws Exception {
        // when / then
        mvc.perform(post("/sim/discord/interactions").contentType(MediaType.APPLICATION_JSON).content("""
                        {"id": "s2", "guildId": "901", "channelId": "10", "userId": "20", "userName": "Test Driver",
                         "kind": "COMMAND", "action": "picks", "values": {}}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("private"))
                .andExpect(jsonPath("$.message.content").value("Picks are unavailable in this channel."));
    }

    @Test
    void givenExpiredDialogButton_whenPosting_thenPrivateRefusalReturned() throws Exception {
        // when / then
        mvc.perform(post("/sim/discord/interactions").contentType(MediaType.APPLICATION_JSON).content("""
                        {"id": "s3", "guildId": "900", "channelId": "10", "userId": "20", "userName": "Test Driver",
                         "kind": "BUTTON", "action": "ctc-picks:expired-nonce", "values": {}}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("private"))
                .andExpect(jsonPath("$.message.content").value("This dialog expired or was reset. Use /picks to start again."));
    }

    @Test
    void givenModalSubmitForExpiredDialog_whenPosting_thenDeferredAndAPrivateRefusalFollows() throws Exception {
        // when
        mvc.perform(post("/sim/discord/interactions").contentType(MediaType.APPLICATION_JSON).content("""
                        {"id": "s4", "guildId": "900", "channelId": "10", "userId": "20", "userName": "Test Driver",
                         "kind": "MODAL", "action": "ctc-picks:expired-nonce", "values": {"notes": ["late"]}}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("deferred"));

        // then
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> standin.verify(
                postRequestedFor(urlPathEqualTo("/sim/interactions/s4/followups"))
                        .withRequestBody(matchingJsonPath("$.visibility", com.github.tomakehurst.wiremock.client.WireMock.equalTo("private")))
                        .withRequestBody(matchingJsonPath("$.message.content"))));
    }

    @Test
    void givenCallerFromAnotherPrivateAddress_whenPosting_thenForbidden() throws Exception {
        // when / then
        mvc.perform(post("/sim/discord/interactions").contentType(MediaType.APPLICATION_JSON)
                        .with(request -> { request.setRemoteAddr("192.168.1.20"); return request; })
                        .content("""
                        {"id": "s5", "guildId": "900", "channelId": "10", "userId": "20", "userName": "Test Driver",
                         "kind": "COMMAND", "action": "stats", "values": {}}"""))
                .andExpect(status().isForbidden());
    }

    @Test
    void givenActionNoHandlerKnows_whenPosting_thenTheInteractionFails() throws Exception {
        // when / then
        mvc.perform(post("/sim/discord/interactions").contentType(MediaType.APPLICATION_JSON).content("""
                        {"id": "s6", "guildId": "900", "channelId": "10", "userId": "20", "userName": "Test Driver",
                         "kind": "BUTTON", "action": "ctc-unknown:x", "values": {}}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("failed"));
    }
}
