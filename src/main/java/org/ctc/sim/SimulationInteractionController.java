package org.ctc.sim;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import org.ctc.discord.picks.DiscordPicksGateway;
import org.ctc.discord.picks.PickGatewayDispatcher;
import org.ctc.discord.picks.PickGatewayInteraction;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Receives the interactions people make in the Discord stand-in and answers with the bot's first reply. */
@RestController
@Profile("sim")
@RequestMapping("/sim/discord")
public class SimulationInteractionController {

    private final SimulationGatewayTransport transport;
    private final DiscordPicksGateway gateway;
    private final Clock clock;
    private final Duration firstReplyWait;

    public SimulationInteractionController(SimulationGatewayTransport transport, DiscordPicksGateway gateway, Clock clock,
                                           @Value("${app.sim.first-reply-wait:3s}") Duration firstReplyWait) {
        this.transport = transport;
        this.gateway = gateway;
        this.clock = clock;
        this.firstReplyWait = firstReplyWait;
    }

    @PostMapping("/interactions")
    public ResponseEntity<?> interact(@RequestBody SimulationInteraction request) {
        var response = new SimulationGatewayResponse(request.id(), PickGatewayDispatcher.reusesPrivateMessage(request.action()),
                firstReplyWait, transport::send);
        var interaction = new PickGatewayInteraction(request.id(), request.guildId(), request.channelId(), request.userId(),
                request.kind(), request.action(), request.values(), clock.instant(), response, request.subcommand(),
                request.focused(), request.userName());
        if (!transport.deliver(interaction)) {
            gateway.start();
            if (!transport.deliver(interaction)) {
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                        .body(Map.of("error", "Gateway " + gateway.health().name().toLowerCase()));
            }
        }
        return ResponseEntity.ok(response.awaitFirst());
    }
}
