package org.ctc.discord.picks;

import java.time.Clock;
import org.ctc.discord.incidents.IncidentInteractionHandler;
import org.ctc.backup.lock.ImportLockService;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.domain.service.PickSessionEpoch;
import org.ctc.integration.OutboundPolicy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration
@EnableConfigurationProperties({PickGatewaySettings.class, StatsGatewaySettings.class})
public class PickGatewayConfiguration {
    @Bean
    @Profile("!sim")
    public PickGatewayTransport pickGatewayTransport(OutboundPolicy outbound) {
        return new JdaPickGatewayTransport(outbound);
    }

    @Bean
    public PickDraftSessionStore pickDraftSessionStore(Clock clock, PickSessionEpoch epoch) {
        return new PickDraftSessionStore(clock, epoch, 512);
    }

    @Bean
    public LineupSessionStore lineupSessionStore(Clock clock, PickSessionEpoch epoch) {
        return new LineupSessionStore(clock, epoch, 512);
    }

    @Bean
    public RosterSessionStore rosterSessionStore(Clock clock, PickSessionEpoch epoch) {
        return new RosterSessionStore(clock, epoch, 512);
    }

    @Bean
    public PickGatewayDispatcher pickGatewayDispatcher(PickGatewaySettings settings, StatsGatewaySettings stats, PickInteractionHandler picks,
                                                       IncidentInteractionHandler incidents, LineupInteractionHandler lineups,
                                                       RosterInteractionHandler rosters,
                                                       StatsInteractionHandler statistics, TeamCardInteractionHandler teamCards,
                                                       ImportLockService imports, Clock clock, PickSessionEpoch epoch,
                                                       PublicWorkBudget budget) {
        return new PickGatewayDispatcher(settings, (event, reply) -> {
            switch (String.valueOf(PickGatewayDispatcher.command(event.action()))) {
                case "incidents" -> incidents.onInteraction(event, reply);
                case "lineup" -> lineups.onInteraction(event, reply);
                case "roster" -> rosters.onInteraction(event, reply);
                case "stats" -> statistics.onInteraction(event, reply);
                case "teamcard" -> teamCards.onInteraction(event, reply);
                default -> picks.onInteraction(event, reply);
            }
        }, imports, clock, epoch, command -> PickGatewayDispatcher.isPublic(command) ? stats.isEnabled() : settings.isEnabled() || !stats.isEnabled(),
                budget.slots());
    }

    @Bean
    public DiscordPicksGateway discordPicksGateway(PickGatewaySettings settings, StatsGatewaySettings stats,
                                                  DiscordGlobalConfigRepository configs, PickGatewayTransport transport,
                                                  @Value("${app.discord.bot-token:}") String token, PickGatewayDispatcher dispatcher) {
        return new DiscordPicksGateway(() -> settings.isEnabled() || stats.isEnabled(), configs, transport, token, dispatcher);
    }
}
