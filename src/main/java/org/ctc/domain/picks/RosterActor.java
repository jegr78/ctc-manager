package org.ctc.domain.picks;

import java.util.UUID;

/** A team manager in a team channel; {@code teamId} is the main team, {@code bindingTeamId} the team the channel is bound to. */
public record RosterActor(String guildId, String channelId, String userId, UUID seasonId, UUID teamId, UUID bindingTeamId,
                          long generation) { }
