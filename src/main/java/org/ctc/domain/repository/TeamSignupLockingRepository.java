package org.ctc.domain.repository;

import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.TeamSignup;

public interface TeamSignupLockingRepository {

    /** Locks one signup and reads its current state; the caller locks the season first. */
    Optional<TeamSignup> findByIdForUpdate(UUID id);
}
