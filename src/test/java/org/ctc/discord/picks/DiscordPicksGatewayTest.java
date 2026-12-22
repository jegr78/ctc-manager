package org.ctc.discord.picks;

import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DiscordPicksGatewayTest {
    final PickGatewaySettings settings = new PickGatewaySettings();
    final DiscordGlobalConfigRepository configs = mock(DiscordGlobalConfigRepository.class);
    final PickGatewayTransport transport = mock(PickGatewayTransport.class);
    final PickGatewayTransport.Session session = mock(PickGatewayTransport.Session.class);
    final PickGatewayDispatcher dispatcher = mock(PickGatewayDispatcher.class);
    final java.util.concurrent.ScheduledExecutorService retries = mock(java.util.concurrent.ScheduledExecutorService.class);
    final java.util.concurrent.ScheduledFuture<?> pending = mock(java.util.concurrent.ScheduledFuture.class);
    DiscordPicksGateway gateway;

    @BeforeEach
    void setUp() {
        // given
        var config = new DiscordGlobalConfig(); config.setGuildId("100000000000000001");
        when(configs.findFirstByOrderByIdAsc()).thenReturn(config);
        when(transport.connect(anyString(), anyString(), any())).thenReturn(session);
        when(session.state()).thenReturn(PickGatewayTransport.ConnectionState.CONNECTED);
        doReturn(pending).when(retries).schedule(any(Runnable.class), anyLong(), any());
        gateway = new DiscordPicksGateway(settings::isEnabled, configs, transport, "test-gateway-token", dispatcher, retries);
    }

    @Test
    void givenDiscordUnreachableAtStartup_whenRetrying_thenBackOffUpToFiveMinutesUntilConnected() {
        // given
        settings.setEnabled(true);
        when(transport.connect(anyString(), anyString(), any())).thenThrow(new IllegalStateException("no uplink"));
        gateway.start();
        // when
        for (int attempt = 0; attempt < 4; attempt++) nextRetry().run();
        reset(transport);
        when(transport.connect(anyString(), anyString(), any())).thenReturn(session);
        nextRetry().run();
        // then
        assertThat(gateway.health()).isEqualTo(DiscordPicksGateway.Health.CONNECTED);
        var minutes = org.mockito.ArgumentCaptor.forClass(Long.class);
        verify(retries, times(5)).schedule(any(Runnable.class), minutes.capture(), eq(java.util.concurrent.TimeUnit.MINUTES));
        assertThat(minutes.getAllValues()).containsExactly(1L, 2L, 4L, 5L, 5L);
    }

    @Test
    void givenRejectedToken_whenStarting_thenDoNotRetry() {
        // given
        settings.setEnabled(true);
        when(transport.connect(anyString(), anyString(), any())).thenThrow(new PickGatewayTransport.NotRetryableException("Discord rejected the bot token"));
        // when
        gateway.start();
        // then
        assertThat(gateway.health()).isEqualTo(DiscordPicksGateway.Health.FAILED);
        verifyNoInteractions(retries);
    }

    @ParameterizedTest
    @ValueSource(strings = {"stop", "destroy"})
    void givenPendingRetry_whenShuttingDown_thenCancelItAndNeverConnectAgain(String end) {
        // given
        settings.setEnabled(true);
        when(transport.connect(anyString(), anyString(), any())).thenThrow(new IllegalStateException("no uplink"));
        gateway.start();
        var scheduled = nextRetry();
        // when
        if (end.equals("stop")) gateway.stop(); else gateway.destroy();
        scheduled.run();
        // then
        verify(pending).cancel(false);
        verify(transport, times(1)).connect(anyString(), anyString(), any());
    }

    @Test
    void givenSessionEndedByDiscord_whenConfigIsSaved_thenConnectAgain() {
        // given
        settings.setEnabled(true);
        gateway.start();
        when(session.state()).thenReturn(PickGatewayTransport.ConnectionState.STOPPED);
        // when
        gateway.onConfigSaved(new org.ctc.discord.event.DiscordGlobalConfigSavedEvent());
        // then
        verify(session).close();
        verify(transport, times(2)).connect(eq("test-gateway-token"), eq("100000000000000001"), any());
    }

    private Runnable nextRetry() {
        var task = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        verify(retries, atLeastOnce()).schedule(task.capture(), anyLong(), any());
        return task.getValue();
    }

    @Test
    void givenDefaultSettings_whenStarting_thenCreateNoSessionAndReadNoDiscordConfiguration() {
        // when
        gateway.start();
        // then
        assertThat(gateway.isRunning()).isFalse();
        assertThat(gateway.health()).isEqualTo(DiscordPicksGateway.Health.DISABLED);
        verifyNoInteractions(transport, configs);
    }

    @Test
    void givenEnabledGateway_whenStartingTwice_thenConnectOneSessionWithExistingIdentity() {
        // given
        settings.setEnabled(true);
        // when
        gateway.start(); gateway.start();
        // then
        assertThat(gateway.isRunning()).isTrue();
        assertThat(gateway.health()).isEqualTo(DiscordPicksGateway.Health.CONNECTED);
        verify(transport, times(1)).connect(eq("test-gateway-token"), eq("100000000000000001"), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing-token", "missing-config", "invalid-guild"})
    void givenIncompleteIdentity_whenStarting_thenRefuseConnectionWithoutExposingToken(String cause) {
        // given
        settings.setEnabled(true);
        if (cause.equals("missing-token")) gateway = new DiscordPicksGateway(settings, configs, transport, " ", dispatcher);
        if (cause.equals("missing-config")) when(configs.findFirstByOrderByIdAsc()).thenReturn(null);
        if (cause.equals("invalid-guild")) { var config = new DiscordGlobalConfig(); config.setGuildId("spoofed"); when(configs.findFirstByOrderByIdAsc()).thenReturn(config); }
        // when
        gateway.start();
        // then
        assertThat(gateway.isRunning()).isFalse();
        assertThat(gateway.health()).isEqualTo(DiscordPicksGateway.Health.MISCONFIGURED);
        verifyNoInteractions(transport);
    }

    @Test
    void givenConnectedConsumer_whenStoppingTwice_thenCloseOnlyOwnedSessionOnce() {
        // given
        settings.setEnabled(true); gateway.start();
        // when
        gateway.stop(); gateway.stop();
        // then
        assertThat(gateway.isRunning()).isFalse();
        assertThat(gateway.health()).isEqualTo(DiscordPicksGateway.Health.STOPPED);
        verify(session, times(1)).close();
    }

    @Test
    void givenTransportReconnect_whenInspectingHealth_thenReportSdkStateWithoutAnotherConsumer() {
        // given
        settings.setEnabled(true); gateway.start();
        when(session.state()).thenReturn(PickGatewayTransport.ConnectionState.RECONNECTING);
        // when / then
        assertThat(gateway.health()).isEqualTo(DiscordPicksGateway.Health.RECONNECTING);
        assertThat(gateway.isRunning()).isTrue();
        verify(transport, times(1)).connect(anyString(), anyString(), any());
    }

    @Test
    void givenGatewayMisconfiguredAtStartup_whenGuildIsSavedLater_thenConnectWithoutRestart() {
        // given
        settings.setEnabled(true);
        when(configs.findFirstByOrderByIdAsc()).thenReturn(null);
        gateway.start();
        var config = new DiscordGlobalConfig(); config.setGuildId("100000000000000001");
        when(configs.findFirstByOrderByIdAsc()).thenReturn(config);
        // when
        gateway.onConfigSaved(new org.ctc.discord.event.DiscordGlobalConfigSavedEvent());
        // then
        assertThat(gateway.health()).isEqualTo(DiscordPicksGateway.Health.CONNECTED);
        verify(transport, times(1)).connect(eq("test-gateway-token"), eq("100000000000000001"), any());
    }

    @Test
    void givenConnectedGateway_whenConfigIsSaved_thenKeepTheSessionUnlessTheGuildChanged() {
        // given
        settings.setEnabled(true);
        gateway.start();
        // when
        gateway.onConfigSaved(new org.ctc.discord.event.DiscordGlobalConfigSavedEvent());
        var moved = new DiscordGlobalConfig(); moved.setGuildId("100000000000000002");
        when(configs.findFirstByOrderByIdAsc()).thenReturn(moved);
        gateway.onConfigSaved(new org.ctc.discord.event.DiscordGlobalConfigSavedEvent());
        // then
        verify(session, times(1)).close();
        verify(transport, times(1)).connect(anyString(), eq("100000000000000001"), any());
        verify(transport, times(1)).connect(anyString(), eq("100000000000000002"), any());
    }

    @Test
    void givenTransportFailure_whenStarting_thenReturnGenericHealthWithoutLeakingExceptionOrIdentity() {
        // given
        settings.setEnabled(true);
        when(transport.connect(anyString(), anyString(), any())).thenThrow(new IllegalStateException("test-gateway-token private payload"));
        // when / then
        assertThatCode(gateway::start).doesNotThrowAnyException();
        assertThat(gateway.isRunning()).isFalse();
        assertThat(gateway.health()).isEqualTo(DiscordPicksGateway.Health.FAILED);
        assertThat(gateway.toString()).doesNotContain("test-gateway-token", "private payload");
    }

    @Test
    void givenReadyConsumer_whenReceivingInteraction_thenForwardUsingConfiguredGuildAndStopOwnedWorkers() {
        // given
        settings.setEnabled(true);
        gateway.start();
        var receiver = org.mockito.ArgumentCaptor.forClass(java.util.function.Consumer.class);
        verify(transport).connect(anyString(), anyString(), receiver.capture());
        var event = mock(PickGatewayInteraction.class);
        // when
        receiver.getValue().accept(event);
        gateway.stop();
        // then
        verify(dispatcher).start();
        verify(dispatcher).accept("100000000000000001", event);
        verify(dispatcher).stop();
    }

    @Test
    void givenOnlyStatsSwitch_whenStarting_thenStartWorkersAndConnect() {
        // given
        var statsOnly = new DiscordPicksGateway(() -> true, configs, transport, "test-gateway-token", dispatcher);
        // when
        statsOnly.start();
        // then
        verify(dispatcher).start();
        verify(transport).connect(eq("test-gateway-token"), eq("100000000000000001"), any());
        assertThat(statsOnly.health()).isEqualTo(DiscordPicksGateway.Health.CONNECTED);
    }
}
