package org.ctc.domain.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.Season;

public interface SeasonLockingRepository {
    Optional<Season> findByIdForUpdate(UUID id);

    /** Locks every season, so that only one transaction at a time can open signups, and returns those switched on. */
    List<Season> findSignupOpenForUpdate();
}
