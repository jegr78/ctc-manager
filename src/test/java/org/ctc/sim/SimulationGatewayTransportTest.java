package org.ctc.sim;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.time.Duration;
import java.util.List;
import org.ctc.discord.picks.PickGatewayMessage;
import org.ctc.integration.OutboundPolicy;
import org.ctc.testsupport.LocalWireMock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class SimulationGatewayTransportTest {

    @RegisterExtension
    static WireMockExtension standin = LocalWireMock.server();

    @Test
    void givenStandinThatHangs_whenSendingAFollowUp_thenTheWorkerIsReleasedByTheReadTimeout() {
        // given
        standin.stubFor(post(anyUrl()).willReturn(aResponse().withStatus(204).withFixedDelay(5_000)));
        var outbound = mock(OutboundPolicy.class);
        when(outbound.isEnabled()).thenReturn(true);
        var transport = new SimulationGatewayTransport(standin.baseUrl(), Duration.ofMillis(500), Duration.ofMillis(300),
                outbound, new ObjectMapper());
        var followup = new SimulationGatewayResponse.Followup("i1", "private", false, new PickGatewayMessage("hi", List.of(), null));

        // when
        long started = System.nanoTime();
        transport.send(followup);
        var took = Duration.ofNanos(System.nanoTime() - started);

        // then
        assertThat(took).as("a hanging stand-in never blocks a picks worker").isLessThan(Duration.ofSeconds(3));
    }

    @Test
    void givenFollowUpWithImage_whenSending_thenTheStandinGetsNameAndBytes() {
        // given
        standin.stubFor(post(anyUrl()).willReturn(aResponse().withStatus(204)));
        var outbound = mock(OutboundPolicy.class);
        when(outbound.isEnabled()).thenReturn(true);
        var transport = new SimulationGatewayTransport(standin.baseUrl(), Duration.ofSeconds(2), Duration.ofSeconds(2), outbound, new ObjectMapper());
        var message = new PickGatewayMessage("", List.of(), null, new PickGatewayMessage.Embed("Test driver", null, "Alltime", List.of(), null),
                new PickGatewayMessage.Image("driver-card.png", new byte[]{1, 2, 3}));

        // when
        transport.send(new SimulationGatewayResponse.Followup("i2", "private", false, message));

        // then
        standin.verify(postRequestedFor(urlPathEqualTo("/sim/interactions/i2/followups"))
                .withRequestBody(matchingJsonPath("$.message.image.name", equalTo("driver-card.png")))
                .withRequestBody(matchingJsonPath("$.message.image.bytes", equalTo("AQID"))));
    }
}
