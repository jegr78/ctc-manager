package org.ctc.sim;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;
import org.ctc.discord.picks.PickGatewayInteraction;
import org.ctc.discord.picks.PickGatewayTransport;
import org.ctc.integration.OutboundPolicy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** The Gateway of the matchday simulation: interactions come from the Discord stand-in, follow-ups go back to it. */
@Slf4j
@Component
@Profile("sim")
public class SimulationGatewayTransport implements PickGatewayTransport {

    private final AtomicReference<Consumer<PickGatewayInteraction>> receiver = new AtomicReference<>();
    private final RestClient standin;
    private final OutboundPolicy outbound;
    private final ObjectWriter json;

    public SimulationGatewayTransport(@Value("${app.sim.standin-url}") String standinUrl,
                                      @Value("${app.sim.connect-timeout:2s}") Duration connectTimeout,
                                      @Value("${app.sim.read-timeout:5s}") Duration readTimeout,
                                      OutboundPolicy outbound, ObjectMapper json) {
        this.json = json.writer();
        var requestFactory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(connectTimeout).build());
        requestFactory.setReadTimeout(readTimeout);
        this.standin = RestClient.builder().requestFactory(requestFactory).baseUrl(standinUrl).build();
        this.outbound = outbound;
    }

    @Override
    public Session connect(String botToken, String guildId, Consumer<PickGatewayInteraction> interactions) {
        receiver.set(interactions);
        return new Session() {
            @Override public ConnectionState state() {
                return receiver.get() == interactions ? ConnectionState.CONNECTED : ConnectionState.STOPPED;
            }

            @Override public void close() {
                receiver.compareAndSet(interactions, null);
            }
        };
    }

    /** Hands the interaction to the connected Gateway; false when none is connected. */
    public boolean deliver(PickGatewayInteraction interaction) {
        var current = receiver.get();
        if (current == null) return false;
        current.accept(interaction);
        return true;
    }

    public void send(SimulationGatewayResponse.Followup followup) {
        if (!outbound.isEnabled()) return;
        try {
            standin.post().uri("/sim/interactions/{id}/followups", followup.interactionId())
                    .contentType(MediaType.APPLICATION_JSON).body(json.writeValueAsString(followup)).retrieve().toBodilessEntity();
        } catch (RuntimeException | JsonProcessingException e) {
            log.warn("Follow-up for simulated interaction {} was not delivered: {}", followup.interactionId(), e.getClass().getSimpleName());
        }
    }
}
