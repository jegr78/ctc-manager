package org.ctc.sim;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.ctc.discord.picks.PickGatewayMessage;
import org.ctc.discord.picks.PickGatewayModal;
import org.ctc.discord.picks.PickGatewayResponse;

/**
 * Answers one simulated interaction: the first reply goes back in the stand-in's request, everything after it is sent
 * as a follow-up, like Discord's interaction webhook.
 */
public class SimulationGatewayResponse implements PickGatewayResponse {

    /** A reply after the first; {@code visibility} is {@code private} or {@code channel}. */
    public record Followup(String interactionId, String visibility, boolean replaces, PickGatewayMessage message) { }

    private final String interactionId;
    private final boolean reusesPrivateMessage;
    private final CompletableFuture<SimulationReply> first = new CompletableFuture<>();
    private final Consumer<Followup> followups;

    public SimulationGatewayResponse(String interactionId, boolean reusesPrivateMessage, Duration firstReplyWait,
                                     Consumer<Followup> followups) {
        this.interactionId = interactionId;
        this.reusesPrivateMessage = reusesPrivateMessage;
        this.followups = followups;
        first.completeOnTimeout(new SimulationReply.Failed(), firstReplyWait.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** The first reply, or {@code Failed} when none came within the wait. */
    public SimulationReply awaitFirst() {
        return first.join();
    }

    @Override
    public CompletionStage<Continuation> deferPrivate() {
        first.complete(new SimulationReply.Deferred());
        var unused = new AtomicBoolean(true);
        return CompletableFuture.completedFuture(new Continuation() {
            @Override public void replyPrivate(String message) {
                replyPrivate(text(message));
            }

            @Override public void notice(String message) {
                follow(new Followup(interactionId, "private", false, text(message)));
            }

            @Override public void replyPrivate(PickGatewayMessage message) {
                follow(new Followup(interactionId, "private", reusesPrivateMessage && unused.getAndSet(false), message));
            }

            @Override public void postVisible(PickGatewayMessage message) {
                follow(new Followup(interactionId, "channel", false, message));
            }
        });
    }

    @Override
    public void replyPrivate(String message) {
        var reply = text(message);
        if (!first.complete(new SimulationReply.Private(reply))) {
            follow(new Followup(interactionId, "private", false, reply));
        }
    }

    @Override
    public void openModal(PickGatewayModal modal) {
        if (!first.complete(SimulationReply.Modal.of(modal))) throw new IllegalStateException("Interaction already acknowledged");
    }

    @Override
    public void replyChoices(List<PickGatewayModal.Option> choices) {
        first.complete(new SimulationReply.Choices(choices));
    }

    private void follow(Followup followup) {
        if (!(first.join() instanceof SimulationReply.Failed)) followups.accept(followup);
    }

    private static PickGatewayMessage text(String message) {
        return new PickGatewayMessage(message, List.of(), null);
    }
}
