package org.ctc.racecast.repository;

import java.util.List;
import java.util.UUID;
import org.ctc.racecast.model.RacecastKey;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RacecastKeyRepository extends JpaRepository<RacecastKey, UUID> {

    boolean existsByKeyHashAndRevokedAtIsNull(String keyHash);

    List<RacecastKey> findAllByOrderByCreatedAtDesc();
}
