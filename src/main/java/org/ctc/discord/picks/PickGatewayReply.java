package org.ctc.discord.picks;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

public final class PickGatewayReply {
    private static final String RESET = "This interaction was reset. Start again.";
    private static final String BUSY = "The bot is busy. Try again shortly.";
    private static final String FAILED = "This request could not be completed. Check your current submission before retrying.";
    private final PickGatewayResponse response;
    private final Clock clock;
    private final Instant createdAt;
    private final LongSupplier epoch;
    private final Executor work;
    private final long generation;
    private final AtomicBoolean acknowledged = new AtomicBoolean();

    public PickGatewayReply(PickGatewayResponse response, Clock clock, Instant createdAt,
                            LongSupplier epoch, Executor work) {
        this.response = Objects.requireNonNull(response);
        this.clock = Objects.requireNonNull(clock);
        this.createdAt = Objects.requireNonNull(createdAt);
        this.epoch = Objects.requireNonNull(epoch);
        this.work = Objects.requireNonNull(work);
        this.generation = epoch.getAsLong();
    }

    public boolean deferPrivate(Consumer<PickGatewayResponse.Continuation> operation) {
        return deferPrivate(operation, () -> { });
    }

    /**
     * Like {@link #deferPrivate(Consumer)}; once this returns true, {@code finished} runs exactly once, whether the
     * operation ran, failed or was skipped by expiry, restore or a saturated pool.
     */
    public boolean deferPrivate(Consumer<PickGatewayResponse.Continuation> operation, Runnable finished) {
        if (!claimInitial()) return false;
        var done = new AtomicBoolean();
        Runnable finish = () -> { if (done.compareAndSet(false, true)) finished.run(); };
        try {
            response.deferPrivate().thenAccept(continuation -> {
                if (continuation == null || !continuationValid()) { finish.run(); return; }
                PickGatewayResponse.Continuation guarded = new PickGatewayResponse.Continuation() {
                    @Override public void replyPrivate(String message) {
                        if (continuationValid()) safelyReply(continuation, currentGeneration() ? message : RESET);
                    }
                    @Override public void notice(String message) {
                        if (!continuationValid()) return;
                        if (!currentGeneration()) { safelyReply(continuation, RESET); return; }
                        try {
                            continuation.notice(message);
                        } catch (RuntimeException unavailable) {
                            // A lost hint changes nothing; the dialog stays usable.
                        }
                    }
                    @Override public void replyPrivate(PickGatewayMessage message) {
                        if (!continuationValid()) return;
                        if (!currentGeneration()) { safelyReply(continuation, RESET); return; }
                        try {
                            continuation.replyPrivate(message);
                        } catch (RuntimeException unavailable) {
                            // Interactive replies retain the same private failure boundary as text replies.
                        }
                    }
                    @Override public void postVisible(PickGatewayMessage message) {
                        if (!continuationValid()) return;
                        if (!currentGeneration()) { safelyReply(continuation, RESET); return; }
                        try {
                            continuation.postVisible(message);
                        } catch (RuntimeException unavailable) {
                            // A failed visible post must not fall back to another channel message.
                        }
                    }
                };
                if (!currentGeneration()) { guarded.replyPrivate(RESET); finish.run(); return; }
                try {
                    work.execute(new PickGatewayTask(() -> {
                        try {
                            if (!continuationValid()) return;
                            if (!currentGeneration()) { guarded.replyPrivate(RESET); return; }
                            operation.accept(guarded);
                        } catch (RuntimeException failure) {
                            guarded.notice(FAILED);
                        } finally {
                            finish.run();
                        }
                    }, finish));
                } catch (RejectedExecutionException saturated) {
                    guarded.notice(BUSY);
                    finish.run();
                }
            }).exceptionally(failure -> { finish.run(); return null; });
            return true;
        } catch (RuntimeException acknowledgementFailed) {
            return false;
        }
    }

    public boolean replyPrivate(String message) {
        if (!claimInitial()) return false;
        try {
            response.replyPrivate(message);
            return true;
        } catch (RuntimeException acknowledgementFailed) {
            return false;
        }
    }

    public boolean openModal(PickGatewayModal modal) {
        if (!claimInitial()) return false;
        try {
            response.openModal(modal);
            return true;
        } catch (RuntimeException acknowledgementFailed) {
            return false;
        }
    }

    /** Autocomplete has no acknowledgement step: the choices are the answer and must arrive within three seconds. */
    public boolean replyChoices(java.util.List<PickGatewayModal.Option> choices) {
        if (!claimInitial()) return false;
        try {
            response.replyChoices(choices.size() > 25 ? choices.subList(0, 25) : choices);
            return true;
        } catch (RuntimeException acknowledgementFailed) {
            return false;
        }
    }

    public boolean isAcknowledged() { return acknowledged.get(); }

    private boolean claimInitial() {
        if (!clock.instant().isBefore(createdAt.plusSeconds(3)) || !currentGeneration()) return false;
        if (!acknowledged.compareAndSet(false, true)) {
            throw new IllegalStateException("An initial response must be sent before acknowledgement");
        }
        return true;
    }

    private boolean continuationValid() { return clock.instant().isBefore(createdAt.plusSeconds(900)); }
    private boolean currentGeneration() { return generation == epoch.getAsLong(); }

    private static void safelyReply(PickGatewayResponse.Continuation continuation, String message) {
        try {
            continuation.replyPrivate(message);
        } catch (RuntimeException unavailable) {
            // An expired or failed private callback must never fall back to an ordinary channel post.
        }
    }
}
