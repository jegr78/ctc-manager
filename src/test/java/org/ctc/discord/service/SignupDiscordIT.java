package org.ctc.discord.service;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.TeamRole;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamSignupRepository;
import org.ctc.domain.service.SeasonManagementService;
import org.ctc.domain.service.SignupRequest;
import org.ctc.domain.service.TeamSignupService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.support.TransactionTemplate;

/** Commits its data, because the notice is sent after the commit. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@ExtendWith(OutputCaptureExtension.class)
@Tag("integration")
class SignupDiscordIT {
    private static final String GUILD = "123456789012345678";
    private static final String CHANNEL = "223456789012345678";
    private static final String SEARCH = "/api/v10/guilds/" + GUILD + "/members/search";
    private static final String MESSAGES = "/api/v10/channels/" + CHANNEL + "/messages";

    @RegisterExtension
    static WireMockExtension wm = WireMockExtension.newInstance().options(options().dynamicPort()).build();

    @DynamicPropertySource
    static void discord(DynamicPropertyRegistry registry) {
        registry.add("app.discord.base-url", () -> wm.baseUrl() + "/api/v10");
        registry.add("app.discord.bot-token", () -> "test-bot-token");
        registry.add("app.discord.allowed-hosts", () -> "discord.com,localhost,127.0.0.1");
        registry.add("app.discord.rate-limit.jitter-ms", () -> "0");
        registry.add("app.discord.rate-limit.fivexx-backoff-ms", () -> "10,10,10");
    }

    @Autowired MockMvc mvc;
    @Autowired TeamSignupService service;
    @Autowired TeamSignupRepository signups;
    @Autowired SeasonManagementService seasonService;
    @Autowired SeasonRepository seasons;
    @Autowired DiscordGlobalConfigRepository configs;
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    private Season season;

    @BeforeEach
    void openSeason() {
        season = seasonService.save(null, "Test Signup Notice " + UUID.randomUUID().toString().substring(0, 8), 2091, 1, "", false);
        tx.executeWithoutResult(status -> {
            var open = seasons.findById(season.getId()).orElseThrow();
            open.setSignupOpen(true);
            open.setSignupClosesAt(Instant.now().plus(Duration.ofDays(1)));
        });
        configure(GUILD, CHANNEL);
    }

    @AfterEach
    void removeData() {
        configure("", null);
        tx.executeWithoutResult(status -> {
            signups.deleteAll(signups.findBySeasonId(season.getId()));
            signups.flush();
            seasons.findById(season.getId()).ifPresent(helper::deleteSeasonCascade);
        });
    }

    @Test
    void givenMember_whenSearching_thenTheTextIsSentUnchangedAndNeverLogged(CapturedOutput output) throws Exception {
        // given
        String text = "te+st&{x}%41 \u00FC";
        wm.stubFor(get(urlPathEqualTo(SEARCH)).withQueryParam("query", equalTo(text)).withQueryParam("limit", equalTo("20"))
                .willReturn(okJson("""
                        [{"nick":"Test Nick","roles":[],"user":{"id":"300000000000000001","username":"test.nick","global_name":"Test Global"}}]
                        """)));

        // when / then
        search(text).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.message").value("")).andExpect(jsonPath("$.members.length()").value(1))
                .andExpect(jsonPath("$.members[0].userId").value("300000000000000001"))
                .andExpect(jsonPath("$.members[0].username").value("test.nick"))
                .andExpect(jsonPath("$.members[0].displayName").value("Test Nick"));
        assertThat(output.getAll()).doesNotContain("te+st", "te%2Bst", "Test Nick", "test.nick");
    }

    @Test
    void givenNoMatch_whenSearching_thenAMessageSaysSo() throws Exception {
        // given
        wm.stubFor(get(urlPathEqualTo(SEARCH)).withQueryParam("query", equalTo("nobody")).withQueryParam("limit", equalTo("20")).willReturn(okJson("[]")));

        // when / then
        search("nobody").andExpect(status().isOk()).andExpect(jsonPath("$.members").isEmpty())
                .andExpect(jsonPath("$.message").value("No member's username or nickname starts with this text."));
    }

    @Test
    void givenFailingDiscord_whenSearching_thenItIsAskedOnceAndTheMessageHoldsNoDetails(CapturedOutput output) throws Exception {
        // given
        var answers = List.of(aResponse().withStatus(500), aResponse().withStatus(429).withHeader("Retry-After", "1"),
                aResponse().withStatus(403).withBody("{\"code\":50001}"), okJson("<html>"));

        for (var answer : answers) {
            wm.resetAll();
            wm.stubFor(get(urlPathEqualTo(SEARCH)).withQueryParam("query", equalTo("secret.name")).withQueryParam("limit", equalTo("20")).willReturn(answer));

            // when / then
            search("secret.name").andExpect(status().isBadGateway()).andExpect(jsonPath("$.members").isEmpty())
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.startsWith("Discord ")));
            wm.verify(1, getRequestedFor(urlPathEqualTo(SEARCH)));
        }
        assertThat(output.getAll()).contains("Member search failed").doesNotContain("secret.name");
    }

    @Test
    void givenUselessTextOrNoServer_whenSearching_thenTheReasonIsShownWithoutARequest() throws Exception {
        // when / then
        search("").andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").isNotEmpty());
        search("x".repeat(65)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("64")));
        configure("", null);
        search("test").andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Guild ID")));
        assertThat(wm.getAllServeEvents()).isEmpty();
    }

    @Test
    void givenRolledBackSignup_whenAnotherIsStored_thenOnlyTheStoredOneIsAnnouncedWithoutPeople() {
        // given
        wm.stubFor(post(urlPathEqualTo(MESSAGES)).willReturn(okJson("{\"id\":\"9\",\"channel_id\":\"" + CHANNEL + "\"}")));
        tx.executeWithoutResult(status -> {
            service.submit(form("Test Rolled Back", "TRB"), null);
            status.setRollbackOnly();
        });

        // when
        service.submit(form("Test Announced", "TAN"), null);

        // then
        long open = signups.countByStatus(SignupStatus.OPEN);
        await().untilAsserted(() -> wm.verify(1, postRequestedFor(urlPathEqualTo(MESSAGES)).withHeader("Authorization", equalTo("Bot test-bot-token"))
                .withRequestBody(equalToJson("""
                        {"content":"New team signup: `Test Announced` for %s. Open signups: %d","allowed_mentions":{"parse":[]},"enforce_nonce":true}
                        """.formatted(season.getDisplayLabel(), open), true, true))
                .withRequestBody(matchingJsonPath("$.nonce", matching("[A-Za-z0-9_-]{22}")))));
        assertThat(wm.getAllServeEvents()).hasSize(1);
        assertThat(wm.getAllServeEvents().getFirst().getRequest().getBodyAsString()).doesNotContain("Test Manager", "test.manager", "Test Steward");
    }

    @Test
    void givenDiscordRefusesTheNotice_whenSubmitting_thenTheSignupStaysAndTheLogHoldsNoNames(CapturedOutput output) {
        // given
        wm.stubFor(post(urlPathEqualTo(MESSAGES)).willReturn(aResponse().withStatus(403).withBody("{\"code\":50001}")));

        // when
        var id = service.submit(form("Test Unannounced", "TUN"), null).getId();

        // then
        await().untilAsserted(() -> assertThat(output.getAll()).contains("The notice for team signup " + id + " was not sent"));
        assertThat(signups.findById(id).orElseThrow().getStatus()).isEqualTo(SignupStatus.OPEN);
        assertThat(output.getAll()).doesNotContain("Test Unannounced", "Test Manager", "test.manager");
    }

    private ResultActions search(String text) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.get("/admin/signups/members").param("query", text));
    }

    private void configure(String guild, String channel) {
        tx.executeWithoutResult(status -> {
            var config = configs.findFirstByOrderByIdAsc();
            config.setGuildId(guild);
            config.setSignupChannelId(channel);
        });
    }

    private static SignupRequest form(String name, String shortName) {
        return new SignupRequest(name, shortName, null, null, null, List.of(new SignupRequest.Person(TeamRole.MANAGER, "Test Manager", "test.manager"),
                new SignupRequest.Person(TeamRole.STEWARD, "Test Steward", null)));
    }
}
