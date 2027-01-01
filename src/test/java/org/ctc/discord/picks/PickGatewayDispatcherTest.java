package org.ctc.discord.picks;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.ctc.backup.lock.ImportLockService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PickGatewayDispatcherTest {
    static final String GUILD = "100000000000000001";
    final PickGatewaySettings settings = settings();
    final PickGatewayInteractionHandler handler = mock(PickGatewayInteractionHandler.class);
    final ImportLockService imports = new ImportLockService(Duration.ofSeconds(1));
    final AtomicLong epoch = new AtomicLong();
    final PickGatewayDispatcher dispatcher = new PickGatewayDispatcher(settings, handler, imports,
            Clock.fixed(PickGatewayReplyTest.NOW, ZoneOffset.UTC), epoch::get);
    final PickGatewayResponse response = mock(PickGatewayResponse.class);
    final PickGatewayResponse.Continuation continuation = mock(PickGatewayResponse.Continuation.class);

    @AfterEach
    void stop() { dispatcher.stop(); }

    @Test
    void givenConfiguredGuildCommand_whenDispatching_thenAcknowledgePrivatelyBeforeBoundedWork() throws Exception {
        // given
        when(response.deferPrivate()).thenReturn(CompletableFuture.completedFuture(continuation));
        var done = new CountDownLatch(1);
        doAnswer(invocation -> {
            ((PickGatewayReply) invocation.getArgument(1)).deferPrivate(result -> {
                result.replyPrivate("Test private processed"); done.countDown();
            }); return null;
        }).when(handler).onInteraction(any(), any());
        dispatcher.start();
        // when
        dispatcher.accept(GUILD, event(GUILD, PickGatewayInteraction.Kind.COMMAND, "picks"));
        // then
        assertThat(done.await(2, TimeUnit.SECONDS)).isTrue();
        verify(response).deferPrivate();
        verify(continuation).replyPrivate("Test private processed");
        verify(response, never()).replyPrivate(anyString());
    }

    @ParameterizedTest
    @CsvSource({"picks, Picks are unavailable in this channel.",
            "incidents, Incident reporting is unavailable in this channel.",
            "lineup, Lineups are unavailable in this channel.",
            "roster, Rosters are unavailable in this channel."})
    void givenDirectMessage_whenDispatching_thenDenyPrivatelyWithoutCallingFeature(String command, String wording) {
        // given
        dispatcher.start();
        // when
        dispatcher.accept(GUILD, event(null, PickGatewayInteraction.Kind.COMMAND, command));
        // then
        verify(response).replyPrivate(wording);
        verifyNoInteractions(handler);
    }

    @ParameterizedTest
    @CsvSource({"COMMAND, picks", "COMMAND, incidents", "COMMAND, lineup", "COMMAND, roster", "COMMAND, stats", "COMMAND, teamcard", "AUTOCOMPLETE, stats",
            "BUTTON, ctc-picks:opaque:nonce", "SELECT, ctc-lineup:opaque:nonce", "MODAL, ctc-incidents:opaque:nonce"})
    void givenInteractionFromAnotherServer_whenDispatching_thenLeaveItToTheInstallationOfThatServer(
            PickGatewayInteraction.Kind kind, String action) {
        // given
        dispatcher.start();
        // when
        dispatcher.accept(GUILD, event("999", kind, action));
        // then
        verifyNoInteractions(handler);
        verifyNoInteractions(response);
    }

    @Test
    void givenUnrelatedCommandOrComponent_whenDispatching_thenLeaveOtherFeaturesUntouched() {
        // given
        dispatcher.start();
        // when
        dispatcher.accept(GUILD, event(GUILD, PickGatewayInteraction.Kind.COMMAND, "unrelated"));
        dispatcher.accept(GUILD, event(GUILD, PickGatewayInteraction.Kind.BUTTON, "unrelated:button"));
        // then
        verifyNoInteractions(handler, response);
    }

    @Test
    void givenRestoreHoldingAdmission_whenDispatching_thenRefuseBeforeFeatureWork() {
        // given
        dispatcher.start(); assertThat(imports.tryLock()).isTrue();
        try {
            // when
            dispatcher.accept(GUILD, event(GUILD, PickGatewayInteraction.Kind.COMMAND, "picks"));
            // then
            verify(response).replyPrivate("A backup restore is in progress. Try again later.");
            verifyNoInteractions(handler);
        } finally { imports.unlock(); }
    }

    @Test
    void givenSaturatedWorkQueue_whenThirdInteractionArrives_thenReplyBusyPrivately() throws Exception {
        // given
        when(response.deferPrivate()).thenAnswer(invocation -> CompletableFuture.completedFuture(continuation));
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1); var busy = new CountDownLatch(1);
        doAnswer(invocation -> {
            if ("The bot is busy. Try again shortly.".equals(invocation.getArgument(0))) busy.countDown();
            return null;
        }).when(continuation).notice(anyString());
        doAnswer(invocation -> {
            ((PickGatewayReply) invocation.getArgument(1)).deferPrivate(result -> {
                entered.countDown();
                try { release.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            }); return null;
        }).when(handler).onInteraction(any(), any());
        dispatcher.start();
        try {
            dispatcher.accept(GUILD, event(GUILD, PickGatewayInteraction.Kind.COMMAND, "picks"));
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            // when
            dispatcher.accept(GUILD, event(GUILD, PickGatewayInteraction.Kind.COMMAND, "picks"));
            dispatcher.accept(GUILD, event(GUILD, PickGatewayInteraction.Kind.COMMAND, "picks"));
            // then
            assertThat(busy.await(2, TimeUnit.SECONDS)).isTrue();
            verify(response, never()).replyPrivate(anyString());
        } finally { release.countDown(); }
    }

    @Test
    void givenHandlerFailureBeforeAcknowledgement_whenDispatching_thenKeepDiagnosticPrivateAndGeneric() {
        // given
        doThrow(new IllegalStateException("secret token and private input")).when(handler).onInteraction(any(), any());
        dispatcher.start();
        // when / then
        assertThatCode(() -> dispatcher.accept(GUILD, event(GUILD, PickGatewayInteraction.Kind.COMMAND, "picks"))).doesNotThrowAnyException();
        verify(response).replyPrivate("This request could not be completed. Try again.");
    }

    @Test
    void givenStoppedDispatcher_whenReceivingInteraction_thenRefuseWithoutRunningFeature() {
        // given
        dispatcher.start(); dispatcher.stop();
        // when
        dispatcher.accept(GUILD, event(GUILD, PickGatewayInteraction.Kind.COMMAND, "picks"));
        // then
        verify(response).replyPrivate("Picks are unavailable. Try again later.");
        verifyNoInteractions(handler);
    }

    @Test
    void givenExpiredInitialWindow_whenDispatching_thenDropWithoutFeatureWorkOrLateCallback() {
        // given
        dispatcher.start();
        var event = event(GUILD, PickGatewayInteraction.Kind.COMMAND, "picks");
        var expired = new PickGatewayInteraction(event.id(), event.guildId(), event.channelId(), event.userId(), event.kind(),
                event.action(), event.values(), PickGatewayReplyTest.NOW.minusSeconds(3), response);
        // when
        dispatcher.accept(GUILD, expired);
        // then
        verifyNoInteractions(handler, response);
    }

    @Test
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void givenRepeatedStaleInteractions_whenDispatching_thenWarnAboutTheClockOnce(org.springframework.boot.test.system.CapturedOutput output) {
        // given
        dispatcher.start();
        var event = event(GUILD, PickGatewayInteraction.Kind.COMMAND, "picks");
        var stale = new PickGatewayInteraction(event.id(), event.guildId(), event.channelId(), event.userId(), event.kind(),
                event.action(), event.values(), PickGatewayReplyTest.NOW.minusSeconds(5), response);
        // when
        dispatcher.accept(GUILD, stale);
        dispatcher.accept(GUILD, stale);
        // then
        assertThat(output.getOut().split("check the host clock", -1)).as("one warning per minute").hasSize(2);
        assertThat(output.getOut()).contains("5000 ms after its creation");
    }

    @Test
    void givenPrivateInputValues_whenFormattingInteraction_thenExcludeThemFromDiagnostics() {
        // given
        var event = event(GUILD, PickGatewayInteraction.Kind.MODAL, "ctc-picks:opaque");
        // when / then
        assertThat(event.toString()).doesNotContain("Test private weather", "ctc-picks:opaque");
    }

    @ParameterizedTest
    @ValueSource(strings = {"zero-workers", "too-many-workers", "zero-queue", "too-large-queue"})
    void givenInvalidResourceBounds_whenStarting_thenRefuseBeforeAllocatingWorkers(String invalid) {
        // given
        if (invalid.equals("zero-workers")) settings.setWorkers(0);
        if (invalid.equals("too-many-workers")) settings.setWorkers(9);
        if (invalid.equals("zero-queue")) settings.setQueueCapacity(0);
        if (invalid.equals("too-large-queue")) settings.setQueueCapacity(257);
        // when / then
        assertThatThrownBy(dispatcher::start).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(handler);
    }

    PickGatewayInteraction event(String guild, PickGatewayInteraction.Kind kind, String action) {
        return new PickGatewayInteraction("opaque-event", guild, "200000000000000002", "300000000000000003", kind,
                action, Map.of("weather", List.of("Test private weather")), PickGatewayReplyTest.NOW, response);
    }
    static PickGatewaySettings settings() {
        var settings = new PickGatewaySettings(); settings.setWorkers(1); settings.setQueueCapacity(1); return settings;
    }

    @ParameterizedTest
    @ValueSource(strings = {"command", "component"})
    void givenIncidentInteraction_whenDispatching_thenReuseTheSharedPrivateTransport(String entry) {
        dispatcher.start();
        dispatcher.accept(GUILD, event(GUILD, entry.equals("command") ? PickGatewayInteraction.Kind.COMMAND : PickGatewayInteraction.Kind.BUTTON,
                entry.equals("command") ? "incidents" : "ctc-incidents:opaque:nonce"));
        verify(handler).onInteraction(any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"command", "component"})
    void givenLineupInteraction_whenDispatching_thenReachTheFeatureHandler(String entry) {
        // given
        dispatcher.start();
        // when
        dispatcher.accept(GUILD, event(GUILD, entry.equals("command") ? PickGatewayInteraction.Kind.COMMAND : PickGatewayInteraction.Kind.BUTTON,
                entry.equals("command") ? "lineup" : "ctc-lineup:opaque:nonce"));
        // then
        verify(handler).onInteraction(any(), any());
    }

    @Test
    void whenClassifyingActions_thenRouteEachCommandAndReuseOnlyPicksLineupAndRosterMessages() {
        // when / then
        assertThat(PickGatewayDispatcher.command("lineup")).isEqualTo("lineup");
        assertThat(PickGatewayDispatcher.command("ctc-lineup:a:b")).isEqualTo("lineup");
        assertThat(PickGatewayDispatcher.command("roster")).isEqualTo("roster");
        assertThat(PickGatewayDispatcher.command("ctc-roster:a:b")).isEqualTo("roster");
        assertThat(PickGatewayDispatcher.reusesPrivateMessage("ctc-roster:a:b")).isTrue();
        assertThat(PickGatewayDispatcher.command("ctc-picks:a:b")).isEqualTo("picks");
        assertThat(PickGatewayDispatcher.command("ctc-incidents:a:b")).isEqualTo("incidents");
        assertThat(PickGatewayDispatcher.command("ctc-lineups:a:b")).as("a lookalike prefix belongs to no command").isNull();
        assertThat(PickGatewayDispatcher.reusesPrivateMessage("ctc-lineup:a:b")).isTrue();
        assertThat(PickGatewayDispatcher.reusesPrivateMessage("incidents")).isFalse();
    }

    @Test
    void givenRestoreHoldingAdmission_whenStatsOrPicksArrive_thenUseEachMaintenanceWording() {
        // given
        var picksResponse = mock(PickGatewayResponse.class);
        dispatcher.start(); assertThat(imports.tryLock()).isTrue();
        try {
            // when
            dispatcher.accept(GUILD, event(GUILD, PickGatewayInteraction.Kind.COMMAND, "stats"));
            dispatcher.accept(GUILD, new PickGatewayInteraction("opaque-event", GUILD, "200000000000000002", "300000000000000003",
                    PickGatewayInteraction.Kind.COMMAND, "picks", Map.of(), PickGatewayReplyTest.NOW, picksResponse));
            // then
            verify(response).replyPrivate("Stats are unavailable during maintenance.");
            dispatcher.accept(GUILD, event(GUILD, PickGatewayInteraction.Kind.COMMAND, "teamcard"));
            verify(response).replyPrivate("Team cards are unavailable during maintenance.");
            verify(picksResponse).replyPrivate("A backup restore is in progress. Try again later.");
            verifyNoInteractions(handler);
        } finally { imports.unlock(); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"restore", "stopped"})
    void givenUnavailableAutocomplete_whenDispatching_thenAnswerWithoutChoicesAndSkipTheHandler(String cause) {
        // given
        if (!cause.equals("stopped")) dispatcher.start();
        if (cause.equals("restore")) assertThat(imports.tryLock()).isTrue();
        try {
            // when
            dispatcher.accept(GUILD, event(GUILD, PickGatewayInteraction.Kind.AUTOCOMPLETE, "stats"));
            // then
            verify(response).replyChoices(List.of());
            verifyNoInteractions(handler);
        } finally { if (cause.equals("restore")) imports.unlock(); }
    }

    @Test
    void givenQueuedWork_whenTheGatewayStops_thenItsPermitsAndCallbacksAreReleased() throws Exception {
        // given
        settings.setWorkers(1);
        settings.setQueueCapacity(4);
        var budget = new PublicWorkBudget(settings);
        var started = new java.util.concurrent.CountDownLatch(1);
        var finished = new java.util.concurrent.atomic.AtomicInteger();
        PickGatewayInteractionHandler blocking = (event, reply) -> reply.deferPrivate(continuation -> {
            started.countDown();
            java.util.concurrent.locks.LockSupport.parkNanos(java.time.Duration.ofSeconds(10).toNanos());
        }, finished::incrementAndGet);
        var stopping = new PickGatewayDispatcher(settings, blocking, imports, Clock.fixed(PickGatewayReplyTest.NOW, ZoneOffset.UTC), epoch::get,
                command -> true, budget.slots());
        when(response.deferPrivate()).thenReturn(java.util.concurrent.CompletableFuture.completedFuture(mock(PickGatewayResponse.Continuation.class)));
        stopping.start();
        stopping.accept(GUILD, event(GUILD, PickGatewayInteraction.Kind.COMMAND, "stats"));
        assertThat(started.await(2, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        stopping.accept(GUILD, event(GUILD, PickGatewayInteraction.Kind.COMMAND, "stats"));
        stopping.accept(GUILD, event(GUILD, PickGatewayInteraction.Kind.AUTOCOMPLETE, "stats"));
        assertThat(budget.slots().availablePermits()).as("the queued autocomplete holds the permit").isZero();
        // when
        stopping.stop();
        // then
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(3)).untilAsserted(() -> {
            assertThat(finished).as("running and queued answer").hasValue(2);
            assertThat(budget.slots().availablePermits()).isEqualTo(1);
        });
    }

    @Test
    void givenFailingAutocompleteHandler_whenDispatching_thenAnswerWithoutChoices() {
        // given
        dispatcher.start();
        doThrow(new IllegalStateException("Test failure")).when(handler).onInteraction(any(), any());
        // when
        dispatcher.accept(GUILD, event(GUILD, PickGatewayInteraction.Kind.AUTOCOMPLETE, "stats"));
        // then
        verify(response, timeout(2000)).replyChoices(List.of());
    }

    @Test
    void givenAutocompleteHoldingAllButOneWorker_whenAnotherArrives_thenAnswerWithoutChoicesAndKeepTheWorkerFree() throws Exception {
        // given
        settings.setWorkers(3);
        var dispatcher = new PickGatewayDispatcher(settings, handler, imports, Clock.fixed(PickGatewayReplyTest.NOW, ZoneOffset.UTC), epoch::get);
        dispatcher.start();
        var release = new java.util.concurrent.CountDownLatch(1);
        var running = new java.util.concurrent.CountDownLatch(settings.getWorkers() - 1);
        var second = mock(PickGatewayResponse.class);
        doAnswer(call -> { running.countDown(); release.await(); return null; }).when(handler).onInteraction(any(), any());
        try {
            for (int i = 0; i < settings.getWorkers() - 1; i++) dispatcher.accept(GUILD, event(GUILD, PickGatewayInteraction.Kind.AUTOCOMPLETE, "stats"));
            assertThat(running.await(2, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            var extra = new PickGatewayInteraction("2", GUILD, "200", "300", PickGatewayInteraction.Kind.AUTOCOMPLETE, "stats", Map.of(),
                    PickGatewayReplyTest.NOW, second, null, null, "Test Member");
            // when
            dispatcher.accept(GUILD, extra);
            // then
            verify(second).replyChoices(List.of());
            verify(handler, times(settings.getWorkers() - 1)).onInteraction(any(), any());
        } finally {
            release.countDown();
            dispatcher.stop();
        }
    }

    @Test
    void givenStatsAnswerHoldingThePublicBudget_whenAutocompleteArrives_thenAnswerWithoutChoices() {
        // given
        settings.setWorkers(2);
        var budget = new PublicWorkBudget(settings);
        var shared = new PickGatewayDispatcher(settings, handler, imports, java.time.Clock.fixed(PickGatewayReplyTest.NOW, java.time.ZoneOffset.UTC),
                () -> 0L, command -> true, budget.slots());
        shared.start();
        assertThat(budget.slots().tryAcquire()).as("a /stats answer holds the only public permit").isTrue();
        try {
            // when
            shared.accept(GUILD, event(GUILD, PickGatewayInteraction.Kind.AUTOCOMPLETE, "stats"));
            // then
            verify(response).replyChoices(List.of());
            verifyNoInteractions(handler);
        } finally {
            budget.slots().release();
            shared.stop();
        }
    }

    @Test
    void givenAvailableAutocomplete_whenDispatching_thenAnswerOnAWorkerInsteadOfTheGatewayThread() {
        // given
        dispatcher.start();
        var gatewayThread = Thread.currentThread();
        var answeringThread = new java.util.concurrent.atomic.AtomicReference<Thread>();
        doAnswer(call -> { answeringThread.set(Thread.currentThread()); return null; }).when(handler).onInteraction(any(), any());
        // when
        dispatcher.accept(GUILD, event(GUILD, PickGatewayInteraction.Kind.AUTOCOMPLETE, "stats"));
        // then
        verify(handler, timeout(2000)).onInteraction(any(), any());
        assertThat(answeringThread.get()).isNotSameAs(gatewayThread);
        verify(response, never()).deferPrivate();
    }
}
