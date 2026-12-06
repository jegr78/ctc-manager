package org.ctc.sim;

import java.util.List;
import java.util.Map;
import org.ctc.discord.picks.PickGatewayInteraction;

/** A Discord interaction as the stand-in sends it: a slash command, component use, modal submit or autocomplete. */
public record SimulationInteraction(String id, String guildId, String channelId, String userId, String userName,
                                    PickGatewayInteraction.Kind kind, String action, Map<String, List<String>> values,
                                    String subcommand, String focused) {
    public SimulationInteraction {
        values = values == null ? Map.of() : values;
    }
}
