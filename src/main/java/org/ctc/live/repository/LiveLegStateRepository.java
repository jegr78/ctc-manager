package org.ctc.live.repository;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.ctc.live.model.LiveLegState;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface LiveLegStateRepository extends JpaRepository<LiveLegState, UUID> {

    Optional<LiveLegState> findByRaceId(UUID raceId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from LiveLegState s where s.raceId = :raceId")
    Optional<LiveLegState> findByRaceIdForUpdate(UUID raceId);
}
