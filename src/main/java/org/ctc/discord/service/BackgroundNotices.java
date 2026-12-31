package org.ctc.discord.service;

import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.ctc.backup.lock.ImportLockService;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.exception.DiscordApiException;
import org.ctc.domain.service.PickSessionEpoch;
import org.ctc.integration.OutboundPolicy;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends notices once, one after the other and in the background, so that nobody waits for Discord. A failure is only
 * logged. Nothing is sent during a restore or for an event from before it.
 */
@Slf4j
final class BackgroundNotices {

    private static final int MAX_WAITING = 200;

    private final String kind;
    private final OutboundPolicy outbound;
    private final DiscordRestClient discord;
    private final TransactionTemplate reading;
    private final ImportLockService imports;
    private final PickSessionEpoch epoch;
    private final Executor executor;

    /**
     * One message.
     *
     * @param subject what the log calls it: its kind and IDs, never a name
     * @param nonce   differs between any two messages, at most 25 characters
     */
    record Notice(String subject, String nonce, String channelId, String content) {}

    BackgroundNotices(String kind, OutboundPolicy outbound, DiscordRestClient discord, PlatformTransactionManager transactions,
                      ImportLockService imports, PickSessionEpoch epoch, Executor executor) {
        this.kind = kind;
        this.outbound = outbound;
        this.discord = discord;
        this.reading = new TransactionTemplate(transactions);
        this.reading.setReadOnly(true);
        this.imports = imports;
        this.epoch = epoch;
        this.executor = executor;
    }

    static ExecutorService singleThread(String kind) {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(MAX_WAITING),
                Thread.ofPlatform().name(kind + "-notices").daemon().factory());
    }

    void shutdown() {
        if (!(executor instanceof ExecutorService service)) return;
        int dropped = service.shutdownNow().size();
        if (dropped > 0) log.warn("{} {} notices were dropped at shutdown", dropped, kind);
    }

    /** Queues the notices that {@code content} reads later, in the background and in a transaction of its own. */
    void send(String subject, Supplier<List<Notice>> content) {
        if (!outbound.isEnabled()) return;
        long generation = epoch.getAsLong();
        try {
            executor.execute(() -> sendNow(subject, content, generation));
        } catch (RejectedExecutionException fullOrStopping) {
            logFailure(subject, fullOrStopping);
        }
    }

    private void sendNow(String subject, Supplier<List<Notice>> content, long generation) {
        if (imports.isLocked() || epoch.getAsLong() != generation) {
            log.info("The notice for {} was skipped because of a restore", subject);
            return;
        }
        try {
            reading.execute(status -> content.get()).forEach(this::post);
        } catch (RuntimeException failure) {
            logFailure(subject, failure);
        }
    }

    private void post(Notice notice) {
        try {
            discord.createBotMessage(notice.channelId(), notice.nonce(), notice.content());
        } catch (DiscordApiException | RuntimeException failure) {
            logFailure(notice.subject(), failure);
        }
    }

    /** The ID in 22 characters, because Discord takes at most 25. */
    static String nonce(UUID id) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
                ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array());
    }

    private static void logFailure(String subject, Exception failure) {
        log.warn("The notice for {} was not sent: {}", subject, failure.getClass().getSimpleName());
    }
}
