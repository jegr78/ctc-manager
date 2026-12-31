package org.ctc.discord.service;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.RosterRequestKind;
import org.ctc.domain.model.RosterRequestStatus;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TeamPickChannelBinding;
import org.ctc.domain.picks.ManagementPickActor;
import org.ctc.domain.picks.PickChannelPermissionSource;
import org.ctc.domain.picks.RosterChange;
import org.ctc.domain.repository.RosterRequestRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamPickChannelBindingRepository;
import org.ctc.domain.service.PickAccessService;
import org.ctc.domain.service.RosterAssessor;
import org.ctc.domain.service.RosterDecisionService;
import org.ctc.domain.service.RosterDecisionService.Shown;
import org.ctc.domain.service.RosterRequestService;
import org.ctc.domain.service.RosterRequestsReceived;
import org.ctc.testsupport.LocalWireMock;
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
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

/** Commits its data, because the notices are sent after the commit. */
@SpringBootTest
@ActiveProfiles("dev")
@ExtendWith(OutputCaptureExtension.class)
@Tag("integration")
class RosterNotifierIT {
    private static final String GUILD = "100000000000000051";
    private static final String MANAGEMENT = "200000000000000051";
    private static final String MAIN_CHANNEL = "200000000000000052";
    private static final String SUB_CHANNEL = "200000000000000053";
    private static final String MANAGER = "300000000000000051";
    private static final String TEAM_ROLE = "400000000000000051";
    private static final String MANAGER_ROLE = "400000000000000052";
    private static final ManagementPickActor ADMIN = new ManagementPickActor("test-admin");

    @RegisterExtension
    static WireMockExtension wm = LocalWireMock.server();

    @DynamicPropertySource
    static void discord(DynamicPropertyRegistry registry) {
        registry.add("app.discord.base-url", () -> wm.baseUrl() + "/api/v10");
        registry.add("app.discord.bot-token", () -> "test-bot-token");
        registry.add("app.discord.allowed-hosts", () -> "discord.com,localhost,127.0.0.1");
        registry.add("app.discord.rate-limit.jitter-ms", () -> "0");
        registry.add("app.discord.rate-limit.fivexx-backoff-ms", () -> "10,10,10");
    }

    @Autowired RosterRequestService service;
    @Autowired RosterDecisionService decisions;
    @Autowired RosterAssessor assessor;
    @Autowired PickAccessService access;
    @Autowired RosterRequestRepository requests;
    @Autowired SeasonRepository seasons;
    @Autowired TeamPickChannelBindingRepository bindings;
    @Autowired DiscordGlobalConfigService configs;
    @Autowired ApplicationEventPublisher events;
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    @MockitoBean PickChannelPermissionSource permissions;

    private final String id = UUID.randomUUID().toString().substring(0, 6);
    private UUID previouslyActive;
    private Season season;
    private Team main;
    private Driver driver;
    private Driver other;

    @BeforeEach
    void bindTwoChannelsOfOneTeam() {
        tx.executeWithoutResult(status -> {
            seasons.findByActiveTrue().ifPresent(active -> {
                previouslyActive = active.getId();
                active.setActive(false);
            });
            seasons.flush();
            season = helper.createSeason("Test_Notices_" + id);
            main = helper.createTeam("Test Notices Main " + id, "TNM" + id);
            var sub = helper.createSubTeam("Test Notices Sub " + id, "TNS" + id, main);
            main.setDiscordRoleId(TEAM_ROLE);
            season.addTeam(sub);
            season.setActive(true);
            season = seasons.saveAndFlush(season);
            driver = helper.createDriver("Kestrel" + id, "Test Notices Driver");
            other = helper.createDriver("Wombat" + id, "Test Notices Other");
            bindings.save(new TeamPickChannelBinding(season, main, GUILD, MAIN_CHANNEL));
            bindings.save(new TeamPickChannelBinding(season, sub, GUILD, SUB_CHANNEL));
            var config = configs.getOrInitialize();
            config.setGuildId(GUILD);
            config.setSignupChannelId(MANAGEMENT);
            config.setTeamManagerRoleId(MANAGER_ROLE);
        });
        when(permissions.currentPrivateRoles(eq(GUILD), any(), any())).thenReturn(Set.of(TEAM_ROLE, MANAGER_ROLE));
        wm.stubFor(post(urlPathMatching("/api/v10/channels/[0-9]+/messages")).willReturn(okJson("{\"id\":\"9\",\"channel_id\":\"1\"}")));
    }

    @AfterEach
    void restoreTheSharedDatabase() {
        helper.deleteCreated();
        helper.resetDiscordConfig();
        if (previouslyActive != null) tx.executeWithoutResult(status -> seasons.findById(previouslyActive).orElseThrow().setActive(true));
    }

    @Test
    void givenARolledBackAnnouncement_whenAnotherSendingIsStored_thenManagementLearnsOnceOfEachStoredOneWithoutNames() {
        // given
        var first = send(MAIN_CHANNEL, driver);
        var batch = requests.findById(first).orElseThrow().getBatchId();
        tx.executeWithoutResult(status -> {
            events.publishEvent(new RosterRequestsReceived(batch));
            status.setRollbackOnly();
        });
        awaitMessage(MANAGEMENT, managementText("1 change"));

        // when
        send(MAIN_CHANNEL, other, helper.createDriver("Zyx" + id, "Test Notices Third"));

        // then
        awaitMessage(MANAGEMENT, managementText("2 changes"));
        assertThat(wm.getAllServeEvents()).hasSize(2).allSatisfy(sent -> assertThat(sent.getRequest().getBodyAsString())
                .doesNotContain(driver.getPsnId(), other.getPsnId(), "Zyx", MANAGER));
    }

    @Test
    void givenRequestsFromTwoChannels_whenApprovedTogetherOutsideATransaction_thenEachBoundChannelGetsItsMessage() {
        // given
        var first = send(MAIN_CHANNEL, driver);
        var second = send(SUB_CHANNEL, other);

        // when
        decisions.approveAll(List.of(shown(first), shown(second)), ADMIN);

        // then
        var heading = "Roster of " + main.getShortName() + " for " + season.title().replace("_", "\\_") + "\n";
        awaitMessage(MAIN_CHANNEL, heading + "+ add " + driver.getPsnId() + ": approved");
        awaitMessage(SUB_CHANNEL, heading + "+ add " + other.getPsnId() + ": approved");
    }

    @Test
    void givenAChannelThatLostItsBinding_whenItsRequestIsDecided_thenOnlyTheOtherChannelIsTold() {
        // given
        var unbound = send(SUB_CHANNEL, other);
        var bound = send(MAIN_CHANNEL, driver);
        tx.executeWithoutResult(status -> bindings.delete(bindings.findBySeasonIdAndGuildIdAndChannelId(season.getId(), GUILD, SUB_CHANNEL).orElseThrow()));

        // when
        decisions.reject(shown(unbound), "Not yet", ADMIN);
        decisions.reject(shown(bound), "Not yet", ADMIN);

        // then
        awaitMessage(MAIN_CHANNEL, "Roster of " + main.getShortName() + " for " + season.title().replace("_", "\\_")
                + "\n+ add " + driver.getPsnId() + ": rejected: Not yet");
        wm.verify(0, postRequestedFor(urlPathEqualTo(path(SUB_CHANNEL))));
    }

    @Test
    void givenDiscordRefusesTheMessage_whenRejected_thenTheDecisionStaysAndTheLogHoldsOnlyTheId(CapturedOutput output) {
        // given
        wm.stubFor(post(urlPathEqualTo(path(MAIN_CHANNEL))).willReturn(aResponse().withStatus(403).withBody("{\"code\":50001}")));
        var request = send(MAIN_CHANNEL, driver);

        // when
        decisions.reject(shown(request), "Secret reason", ADMIN);

        // then
        await().untilAsserted(() -> assertThat(output.getAll()).contains("The notice for roster requests [" + request + "] was not sent: "));
        assertThat(requests.findById(request).orElseThrow().getStatus()).isEqualTo(RosterRequestStatus.REJECTED);
        assertThat(output.getAll()).doesNotContain("Secret reason", driver.getPsnId(), MAIN_CHANNEL, MANAGER);
    }

    private void awaitMessage(String channel, String content) {
        await().untilAsserted(() -> wm.verify(1, postRequestedFor(urlPathEqualTo(path(channel))).withHeader("Authorization", equalTo("Bot test-bot-token"))
                .withRequestBody(equalToJson("{\"allowed_mentions\":{\"parse\":[]},\"enforce_nonce\":true}", true, true))
                .withRequestBody(matchingJsonPath("$.content", equalTo(content)))
                .withRequestBody(matchingJsonPath("$.nonce", matching("[A-Za-z0-9_-]{22}")))));
    }

    private String managementText(String changes) {
        return "New roster requests: `%s` for %s, %s. Open roster requests: %d".formatted(main.getShortName(), season.getDisplayLabel(), changes,
                requests.countByStatus(RosterRequestStatus.OPEN));
    }

    private static String path(String channel) {
        return "/api/v10/channels/" + channel + "/messages";
    }

    private UUID send(String channel, Driver... added) {
        var changes = List.of(added).stream().map(each -> new RosterChange(RosterRequestKind.ADD, each.getId(), null, null)).toList();
        return service.send(access.authorizeRoster(GUILD, channel, MANAGER), UUID.randomUUID(), changes).getFirst();
    }

    private Shown shown(UUID requestId) {
        return tx.execute(status -> {
            var request = requests.findById(requestId).orElseThrow();
            return new Shown(requestId, assessor.assess(request.getSeason(), request.getTeam(), RosterChange.of(request)).token());
        });
    }
}
