package org.ctc.discord.service;

import static org.springframework.util.StringUtils.hasText;

import jakarta.annotation.PreDestroy;
import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.ctc.backup.lock.ImportLockService;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.exception.DiscordApiException;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.repository.TeamSignupRepository;
import org.ctc.domain.service.PickSessionEpoch;
import org.ctc.domain.service.TeamSignupReceived;
import org.ctc.integration.OutboundPolicy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/** Announces a stored team signup in the configured channel, in the background so that the applicant never waits for Discord. */
@Slf4j
@Component
public class SignupNotifier {

    private static final int MAX_WAITING = 200;

    private final OutboundPolicy outbound;
    private final DiscordGlobalConfigRepository configs;
    private final TeamSignupRepository signups;
    private final DiscordRestClient discord;
    private final TransactionTemplate reading;
    private final ImportLockService imports;
    private final PickSessionEpoch epoch;
    private final Executor executor;

    private record Notice(String channelId, String content) {}

    @Autowired
    public SignupNotifier(OutboundPolicy outbound, DiscordGlobalConfigRepository configs, TeamSignupRepository signups, DiscordRestClient discord,
                          PlatformTransactionManager transactions, ImportLockService imports, PickSessionEpoch epoch) {
        this(outbound, configs, signups, discord, transactions, imports, epoch, singleThread());
    }

    SignupNotifier(OutboundPolicy outbound, DiscordGlobalConfigRepository configs, TeamSignupRepository signups, DiscordRestClient discord,
                   PlatformTransactionManager transactions, ImportLockService imports, PickSessionEpoch epoch, Executor executor) {
        this.outbound = outbound;
        this.configs = configs;
        this.signups = signups;
        this.discord = discord;
        this.reading = new TransactionTemplate(transactions);
        this.reading.setReadOnly(true);
        this.imports = imports;
        this.epoch = epoch;
        this.executor = executor;
    }

    static ExecutorService singleThread() {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(MAX_WAITING),
                Thread.ofPlatform().name("signup-notices").daemon().factory());
    }

    @PreDestroy
    void shutdown() {
        if (!(executor instanceof ExecutorService service)) return;
        int dropped = service.shutdownNow().size();
        if (dropped > 0) log.warn("{} signup notices were dropped at shutdown", dropped);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onSignupReceived(TeamSignupReceived event) {
        if (!outbound.isEnabled()) return;
        long generation = epoch.getAsLong();
        try {
            executor.execute(() -> send(event.signupId(), generation));
        } catch (RejectedExecutionException fullOrStopping) {
            logFailure(event.signupId(), fullOrStopping);
        }
    }

    private void send(UUID signupId, long generation) {
        if (imports.isLocked() || epoch.getAsLong() != generation) {
            log.info("The notice for team signup {} was skipped because of a restore", signupId);
            return;
        }
        try {
            var notice = reading.execute(status -> notice(signupId));
            if (notice != null) discord.createBotMessage(notice.channelId(), nonce(signupId), notice.content());
        } catch (DiscordApiException | RuntimeException failure) {
            logFailure(signupId, failure);
        }
    }

    /** Null when no channel is configured or the signup is gone. */
    private Notice notice(UUID signupId) {
        var config = configs.findFirstByOrderByIdAsc();
        if (config == null || !hasText(config.getSignupChannelId())) return null;
        return signups.findById(signupId).map(signup -> new Notice(config.getSignupChannelId(), content(signup))).orElse(null);
    }

    private String content(TeamSignup signup) {
        // Strangers choose the name, and inline code shows links, mentions and markup as plain text.
        return "New team signup: `" + signup.getName().replace('`', '\'') + "` for " + signup.getSeason().getDisplayLabel()
                + ". Open signups: " + signups.countByStatus(SignupStatus.OPEN);
    }

    /** The ID in 22 characters, because Discord takes at most 25. */
    private static String nonce(UUID id) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
                ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array());
    }

    private static void logFailure(UUID signupId, Exception failure) {
        log.warn("The notice for team signup {} was not sent: {}", signupId, failure.getClass().getSimpleName());
    }
}
