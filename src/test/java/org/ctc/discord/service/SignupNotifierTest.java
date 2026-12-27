package org.ctc.discord.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.ctc.backup.lock.ImportLockService;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.exception.DiscordAuthException;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.TeamRole;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.repository.TeamSignupRepository;
import org.ctc.domain.service.PickSessionEpoch;
import org.ctc.domain.service.TeamSignupReceived;
import org.ctc.integration.OutboundPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;

@ExtendWith(OutputCaptureExtension.class)
class SignupNotifierTest {
    private static final String CHANNEL = "123456789012345678";

    private final DiscordGlobalConfigRepository configs = mock(DiscordGlobalConfigRepository.class);
    private final TeamSignupRepository signups = mock(TeamSignupRepository.class);
    private final DiscordRestClient discord = mock(DiscordRestClient.class);
    private final ImportLockService imports = new ImportLockService(Duration.ofSeconds(1));
    private final PickSessionEpoch epoch = new PickSessionEpoch();
    private final Queue<Runnable> background = new ArrayDeque<>();
    private final DiscordGlobalConfig config = new DiscordGlobalConfig();
    private final TeamSignup signup = new TeamSignup();
    private final UUID id = UUID.randomUUID();

    @BeforeEach
    void storeSignup() {
        config.setSignupChannelId(CHANNEL);
        var season = new Season();
        season.setName("Test Season");
        season.setYear(2091);
        season.setNumber(1);
        signup.setSeason(season);
        signup.setName("Test Team");
        signup.addPerson(TeamRole.MANAGER, "Test Manager", "test.manager");
        when(configs.findFirstByOrderByIdAsc()).thenReturn(config);
        when(signups.findById(id)).thenReturn(Optional.of(signup));
        when(signups.countByStatus(SignupStatus.OPEN)).thenReturn(3L);
    }

    @Test
    void givenChannel_whenASignupArrives_thenTheNoticeIsSentInTheBackground() throws Exception {
        // when
        notifier(true, background::add).onSignupReceived(new TeamSignupReceived(id));

        // then
        verifyNoInteractions(discord);

        // when
        background.remove().run();

        // then
        var nonce = ArgumentCaptor.forClass(String.class);
        var content = ArgumentCaptor.forClass(String.class);
        verify(discord).createBotMessage(org.mockito.ArgumentMatchers.eq(CHANNEL), nonce.capture(), content.capture());
        assertThat(content.getValue()).isEqualTo("New team signup: `Test Team` for 2091 | #1 | Test Season. Open signups: 3");
        assertThat(nonce.getValue()).as("Discord takes at most 25 characters").hasSizeLessThanOrEqualTo(25);
        var bits = ByteBuffer.wrap(Base64.getUrlDecoder().decode(nonce.getValue()));
        assertThat(new UUID(bits.getLong(), bits.getLong())).isEqualTo(id);
    }

    @Test
    void givenMarkupInTheTeamName_whenASignupArrives_thenItStaysPlainText() throws Exception {
        // given
        signup.setName("` [x](https://e.vil) @everyone");

        // when
        notifier(true, Runnable::run).onSignupReceived(new TeamSignupReceived(id));

        // then
        var content = ArgumentCaptor.forClass(String.class);
        verify(discord).createBotMessage(any(), any(), content.capture());
        assertThat(content.getValue()).startsWith("New team signup: `' [x](https://e.vil) @everyone` for ");
    }

    @Test
    void givenNoChannelDisabledOutboundOrDeletedSignup_whenASignupArrives_thenNothingIsSent() {
        // when
        notifier(false, Runnable::run).onSignupReceived(new TeamSignupReceived(id));
        notifier(true, Runnable::run).onSignupReceived(new TeamSignupReceived(UUID.randomUUID()));
        config.setSignupChannelId(null);
        notifier(true, Runnable::run).onSignupReceived(new TeamSignupReceived(id));
        when(configs.findFirstByOrderByIdAsc()).thenReturn(null);
        notifier(true, Runnable::run).onSignupReceived(new TeamSignupReceived(id));

        // then
        verifyNoInteractions(discord);
    }

    @Test
    void givenFailures_whenASignupArrives_thenTheyAreLoggedWithoutNames(CapturedOutput output) throws Exception {
        // given
        when(discord.createBotMessage(any(), any(), any())).thenThrow(new DiscordAuthException("Test Team", null), new IllegalStateException("Test Team"));
        Executor stopped = task -> { throw new RejectedExecutionException("stopped"); };

        // when / then
        for (var executor : new Executor[] {Runnable::run, Runnable::run, stopped}) {
            assertThatCode(() -> notifier(true, executor).onSignupReceived(new TeamSignupReceived(id))).doesNotThrowAnyException();
        }
        assertThat(output.getOut()).contains(id.toString(), "DiscordAuthException", "IllegalStateException", "RejectedExecutionException")
                .doesNotContain("Test Team", "Test Manager", "test.manager");
    }

    @Test
    void givenFullQueue_whenAnotherSignupArrives_thenItsNoticeIsDroppedAndLoggedLikeTheRestAtShutdown(CapturedOutput output) {
        // given
        var release = new CountDownLatch(1);
        var executor = SignupNotifier.singleThread();
        executor.execute(() -> {
            try {
                release.await();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        var notifier = notifier(true, executor);
        for (int i = 0; i < 200; i++) notifier.onSignupReceived(new TeamSignupReceived(UUID.randomUUID()));
        assertThat(output.getOut()).doesNotContain("was not sent");

        // when
        notifier.onSignupReceived(new TeamSignupReceived(id));
        notifier.shutdown();

        // then
        assertThat(output.getOut()).contains("The notice for team signup " + id + " was not sent: RejectedExecutionException",
                "200 signup notices were dropped at shutdown");
        verifyNoInteractions(discord);
    }

    @Test
    void givenRunningRestore_whenTheNoticeIsDue_thenItIsSkippedWithoutReading() {
        // given
        assertThat(imports.tryLock()).isTrue();

        // when
        notifier(true, Runnable::run).onSignupReceived(new TeamSignupReceived(id));

        // then
        verifyNoInteractions(discord, configs, signups);
    }

    @Test
    void givenRestoreSinceTheSignup_whenTheNoticeIsDue_thenItIsSkippedWithoutReading() {
        // given
        notifier(true, background::add).onSignupReceived(new TeamSignupReceived(id));
        epoch.afterRestore(null);

        // when
        background.remove().run();

        // then
        verifyNoInteractions(discord, configs, signups);
    }

    private SignupNotifier notifier(boolean outbound, Executor executor) {
        return new SignupNotifier(new OutboundPolicy(outbound, new MockEnvironment()), configs, signups, discord,
                mock(PlatformTransactionManager.class), imports, epoch, executor);
    }
}
