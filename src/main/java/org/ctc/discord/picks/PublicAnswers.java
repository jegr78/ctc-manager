package org.ctc.discord.picks;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.discord.picks.PublicReplyLimit.Outcome;
import org.ctc.domain.stats.StatsLookupException;
import org.springframework.stereotype.Component;

/**
 * Computes the answers of the public commands on a worker after the private acknowledgement. They hold at most the
 * permits of {@link PublicWorkBudget}, and {@link PublicReplyLimit} keeps one member from using them up.
 */
@Slf4j
@Component
@RequiredArgsConstructor
class PublicAnswers {
    static final String BUSY = "The bot is busy. Try again shortly.";
    static final String FAILED = "This answer could not be loaded. Try again shortly.";
    static final String GONE = "No longer available";
    private final PublicWorkBudget budget;
    private final PublicReplyLimit limit;

    /** An answer with its picture, or null without one, and the ID of its share button. */
    record Answer(PickGatewayMessage.Embed embed, PickGatewayMessage.Image image, String shareId) { }

    /** Answers privately with a "Share in channel" button. */
    void answer(PickGatewayInteraction event, PickGatewayReply reply, Supplier<Answer> work) {
        String refusal = limit.start(event.userId());
        if (refusal != null) {
            reply.replyPrivate(refusal);
            return;
        }
        run(reply, outcome -> limit.finish(event.userId(), outcome), continuation -> {
            var answer = work.get();
            continuation.replyPrivate(new PickGatewayMessage("", List.of(new PickGatewayMessage.Button(answer.shareId(), "Share in channel")),
                    null, answer.embed(), answer.image()));
        }, lookup -> PickInteractionViews.escape(lookup.getMessage()));
    }

    /** Computes the answer again and posts it visibly once it exists; failures stay private. */
    void share(PickGatewayInteraction event, PickGatewayReply reply, Supplier<Answer> work) {
        String refusal = limit.startShare(event.userId());
        if (refusal != null) {
            reply.replyPrivate(refusal);
            return;
        }
        String sharedBy = "Shared by " + (event.userName() == null || event.userName().isBlank() ? "a member" : PickInteractionViews.escape(event.userName()));
        run(reply, outcome -> limit.finishShare(event.userId(), outcome), continuation -> {
            var answer = work.get();
            continuation.replyPrivate("Sharing in this channel.");
            continuation.postVisible(new PickGatewayMessage(sharedBy, List.of(), null, answer.embed(), answer.image()));
        }, lookup -> GONE);
    }

    private void run(PickGatewayReply reply, Consumer<Outcome> finish, Consumer<PickGatewayResponse.Continuation> deliver,
                     Function<StatsLookupException, String> refusal) {
        var slots = budget.slots();
        if (!slots.tryAcquire()) {
            finish.accept(Outcome.NOT_RUN);
            reply.replyPrivate(BUSY);
            return;
        }
        var outcome = new AtomicReference<>(Outcome.NOT_RUN);
        Runnable release = () -> {
            slots.release();
            finish.accept(outcome.get());
        };
        boolean queued = false;
        try {
            queued = reply.deferPrivate(continuation -> {
                outcome.set(Outcome.FAILED);
                try {
                    deliver.accept(continuation);
                    outcome.set(Outcome.DELIVERED);
                } catch (StatsLookupException unknown) {
                    continuation.replyPrivate(refusal.apply(unknown));
                } catch (RuntimeException failure) {
                    log.warn("A public answer failed: {}", failure.getClass().getSimpleName());
                    continuation.replyPrivate(FAILED);
                }
            }, release);
        } finally {
            if (!queued) release.run();
        }
    }
}
