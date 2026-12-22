package org.ctc.discord.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.ctc.TestHelper;
import org.ctc.admin.dto.PrivatePickBindingForm;
import org.ctc.admin.service.PrivatePicksAdminService;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.dto.Webhook;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.picks.PickChannelPermissionSource;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamPickChannelBindingRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@Tag("integration")
class PrivateChannelLinkConcurrencyIT {
    private static final String GUILD = "100000000000000031", CHANNEL = "200000000000000032", BOT = "300000000000000033";
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    @Autowired SeasonRepository seasons;
    @Autowired TeamRepository teams;
    @Autowired MatchRepository matches;
    @Autowired TeamPickChannelBindingRepository bindings;
    @Autowired DiscordGlobalConfigRepository configs;
    @Autowired DiscordChannelService channels;
    @Autowired PrivatePicksAdminService admin;
    @MockitoBean DiscordRestClient discord;
    @MockitoBean PickChannelPermissionSource permissions;
    private TestHelper.SeasonFixture linked;
    private TestHelper.SeasonFixture bound;
    private Long configId;
    private String originalGuild;
    private boolean createdConfig;

    @BeforeEach
    void setUp() throws Exception {
        tx.executeWithoutResult(status -> {
            linked = helper.createFullSeasonFixture("TCL" + UUID.randomUUID().toString().substring(0, 7));
            bound = helper.createFullSeasonFixture("TCB" + UUID.randomUUID().toString().substring(0, 7));
            var config = configs.findFirstByOrderByIdAsc();
            createdConfig = config == null;
            if (config == null) config = new DiscordGlobalConfig();
            originalGuild = config.getGuildId();
            config.setGuildId(GUILD);
            configId = configs.saveAndFlush(config).getId();
        });
        when(discord.fetchBotUser()).thenReturn(new DiscordRestClient.BotUser(BOT, "Test bot", "0"));
        when(discord.listWebhooks(CHANNEL)).thenReturn(List.of(new Webhook("test-hook", "CTC Manager", "test-token", "https://example.invalid/test", CHANNEL)));
        when(permissions.hasCurrentPrivateAccess(GUILD, CHANNEL, BOT)).thenReturn(true);
    }

    @AfterEach
    void cleanUp() {
        tx.executeWithoutResult(status -> {
            for (var fixture : List.of(linked, bound)) {
                bindings.deleteAll(bindings.findAll().stream().filter(row -> row.getSeason().getId().equals(fixture.season().getId())).toList());
                bindings.flush();
                helper.deleteSeasonCascade(seasons.findById(fixture.season().getId()).orElseThrow());
                seasons.flush();
                teams.deleteAllById(List.of(fixture.homeTeam().getId(), fixture.awayTeam().getId()));
            }
            if (createdConfig) configs.deleteById(configId);
            else configs.findById(configId).orElseThrow().setGuildId(originalGuild);
        });
    }

    @Test
    void givenPrivateTeamChannel_whenLinkingItToAMatch_thenRefuseBeforeAnyDiscordCall() throws Exception {
        // given
        bind();
        // when / then
        assertThatThrownBy(this::link).isInstanceOf(BusinessRuleException.class).hasMessageContaining("private channel of a team");
        verify(discord, never()).fetchChannel(any());
        assertThat(linkedChannel()).as("the match keeps no channel").isNull();
    }

    @Test
    void givenLinkInFlight_whenBindingTheSameChannel_thenTheBindingWaitsAndIsRefused() throws Exception {
        // given
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(discord.fetchChannel(CHANNEL)).thenAnswer(invocation -> { pause(reached, release); return null; });
        // when
        var refused = secondWhileFirstIsOpen(this::link, this::bind, reached, release);
        // then
        assertThat(refused).as("the binding sees the committed link").isInstanceOf(BusinessRuleException.class).hasMessageContaining("Shared match channels");
        assertThat(linkedChannel()).isEqualTo(CHANNEL);
        assertThat(bindings.existsByChannelId(CHANNEL)).as("no conflicting binding is stored").isFalse();
    }

    @Test
    void givenBindingInFlight_whenLinkingTheSameChannel_thenTheLinkWaitsAndIsRefused() throws Exception {
        // given
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(permissions.hasCurrentPrivateAccess(GUILD, CHANNEL, BOT)).thenAnswer(invocation -> { pause(reached, release); return true; });
        // when
        var refused = secondWhileFirstIsOpen(this::bind, this::link, reached, release);
        // then
        assertThat(refused).as("the link sees the committed binding").isInstanceOf(BusinessRuleException.class).hasMessageContaining("private channel of a team");
        assertThat(linkedChannel()).as("the match keeps no channel").isNull();
        assertThat(bindings.existsByChannelId(CHANNEL)).isTrue();
    }

    private Throwable secondWhileFirstIsOpen(Callable<?> first, Callable<?> second, CountDownLatch reached, CountDownLatch release) throws Exception {
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var open = workers.submit(first);
            try {
                assertThat(reached.await(10, TimeUnit.SECONDS)).as("the first change holds its locks").isTrue();
                var waiting = workers.submit(() -> {
                    try { second.call(); return null; } catch (Exception failure) { return failure; }
                });
                assertThatThrownBy(() -> waiting.get(500, TimeUnit.MILLISECONDS)).as("the second change waits").isInstanceOf(TimeoutException.class);
                release.countDown();
                open.get(10, TimeUnit.SECONDS);
                return waiting.get(10, TimeUnit.SECONDS);
            } finally { release.countDown(); }
        }
    }

    private static void pause(CountDownLatch reached, CountDownLatch release) throws InterruptedException {
        reached.countDown();
        if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("The test never released the first change");
    }

    private Object link() throws Exception { channels.linkExistingChannel(linked.match(), CHANNEL); return null; }
    private Object bind() {
        var form = new PrivatePickBindingForm();
        form.setSeasonId(bound.season().getId());
        form.setTeamId(bound.homeTeam().getId());
        form.setChannelId(CHANNEL);
        return admin.save(form);
    }
    private String linkedChannel() { return matches.findById(linked.match().getId()).orElseThrow().getDiscordChannelId(); }
}
