package org.ctc.sim;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.ctc.discord.picks.PickGatewayMessage;
import org.ctc.discord.picks.PickGatewayModal;
import org.junit.jupiter.api.Test;

class SimulationGatewayResponseTest {

    private final List<SimulationGatewayResponse.Followup> sent = new CopyOnWriteArrayList<>();

    @Test
    void whenDeferredThenRepliedTwice_thenBothFollowupsPostedInOrder() {
        // given
        var response = new SimulationGatewayResponse("i1", true, Duration.ofSeconds(3), sent::add);

        // when
        var continuation = response.deferPrivate().toCompletableFuture().join();
        continuation.replyPrivate(new PickGatewayMessage("first", List.of(new PickGatewayMessage.Button("b", "Next")), null));
        continuation.postVisible(new PickGatewayMessage("second", List.of(), null));

        // then
        assertThat(response.awaitFirst()).isInstanceOf(SimulationReply.Deferred.class);
        assertThat(sent).extracting(followup -> followup.message().content()).containsExactly("first", "second");
        assertThat(sent).extracting(SimulationGatewayResponse.Followup::visibility).containsExactly("private", "channel");
        assertThat(sent).extracting(SimulationGatewayResponse.Followup::replaces)
                .as("only the first private reply replaces the message the component sat on").containsExactly(true, false);
    }

    @Test
    void whenSendingANotice_thenTheDialogMessageStaysAndTheNextReplyReplacesIt() {
        // given
        var response = new SimulationGatewayResponse("i4", true, Duration.ofSeconds(3), sent::add);

        // when
        var continuation = response.deferPrivate().toCompletableFuture().join();
        continuation.notice("busy");
        continuation.replyPrivate("next");

        // then
        assertThat(sent).extracting(SimulationGatewayResponse.Followup::replaces).containsExactly(false, true);
    }

    @Test
    void whenOpeningModal_thenFirstReplyIsTheModal() {
        // given
        var response = new SimulationGatewayResponse("i2", false, Duration.ofSeconds(3), sent::add);

        // when
        response.openModal(new PickGatewayModal("m", "Report", List.of(
                new PickGatewayModal.Text("what", "What happened", true, null, 1, 500, true))));

        // then
        var reply = (SimulationReply.Modal) response.awaitFirst();
        assertThat(reply.id()).isEqualTo("m");
        assertThat(reply.fields()).singleElement().extracting(SimulationReply.ModalField::type).isEqualTo("text");
        assertThat(sent).isEmpty();
    }

    @Test
    void whenNoAnswerWithin3s_thenTheInteractionFailsAndLaterAnswersAreDropped() {
        // given
        var response = new SimulationGatewayResponse("i3", false, Duration.ofMillis(50), sent::add);

        // when
        var first = response.awaitFirst();
        response.replyPrivate("late answer");
        response.deferPrivate().toCompletableFuture().join().replyPrivate("later still");

        // then
        assertThat(first).as("Discord fails an interaction nobody acknowledged in time")
                .isInstanceOf(SimulationReply.Failed.class);
        assertThat(sent).as("a failed interaction takes no follow-ups").isEmpty();
    }
}
