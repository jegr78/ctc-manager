package org.ctc.live.repository;

import java.util.Optional;
import java.util.UUID;
import org.ctc.live.model.LiveShareToken;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LiveShareTokenRepository extends JpaRepository<LiveShareToken, UUID> {

    Optional<LiveShareToken> findByToken(String token);
}
