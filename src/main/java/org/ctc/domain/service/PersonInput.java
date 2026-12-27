package org.ctc.domain.service;

import java.util.UUID;
import org.ctc.domain.model.TeamRole;

/** One person of a season team as entered; the ID is null for a new one, the Discord user ID is optional. */
public record PersonInput(UUID id, TeamRole role, String name, String discordUserId) {

    /** Leaves the name out, because it must not reach a log. */
    @Override
    public String toString() {
        return "PersonInput[id=" + id + ", role=" + role + "]";
    }
}
