package org.ctc.racecast.repository;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.racecast.model.RacecastDraftStatus;
import org.ctc.racecast.model.RacecastResultDraft;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface RacecastResultDraftRepository extends JpaRepository<RacecastResultDraft, UUID> {

    Optional<RacecastResultDraft> findByRaceId(UUID raceId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from RacecastResultDraft d where d.raceId = :raceId")
    Optional<RacecastResultDraft> findByRaceIdForUpdate(UUID raceId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from RacecastResultDraft d where d.id = :id")
    Optional<RacecastResultDraft> findByIdForUpdate(UUID id);

    List<RacecastResultDraft> findByStatusOrderByReceivedAtDesc(RacecastDraftStatus status);
}
