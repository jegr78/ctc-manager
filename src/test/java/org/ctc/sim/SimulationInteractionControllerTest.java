package org.ctc.sim;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import org.ctc.discord.picks.DiscordPicksGateway;
import org.ctc.discord.picks.PickGatewayInteraction;
import org.junit.jupiter.api.Test;

class SimulationInteractionControllerTest {

    @Test
    void givenConfiguredFirstReplyWait_whenNobodyAnswers_thenTheInteractionFailsAfterThatWait() {
        // given
        var transport = mock(SimulationGatewayTransport.class);
        when(transport.deliver(any())).thenReturn(true);
        var controller = new SimulationInteractionController(transport, mock(DiscordPicksGateway.class), Clock.systemUTC(),
                Duration.ofMillis(100));
        var request = new SimulationInteraction("i1", "900", "10", "20", "Driver", PickGatewayInteraction.Kind.BUTTON, "ctc-unknown:x", Map.of(),
                null, null);

        // when
        long started = System.nanoTime();
        var answer = controller.interact(request).getBody();
        var took = Duration.ofNanos(System.nanoTime() - started);

        // then
        assertThat(answer).isInstanceOf(SimulationReply.Failed.class);
        assertThat(took).as("the wait comes from app.sim.first-reply-wait").isLessThan(Duration.ofSeconds(2));
    }
}
