package org.ctc.domain.picks;

import java.util.Set;

public interface PickChannelPermissionSource {
    boolean hasCurrentPrivateAccess(String guildId, String channelId, String userId);

    /** The member's current roles when the channel is private and visible to them, otherwise null. */
    Set<String> currentPrivateRoles(String guildId, String channelId, String userId);
}
