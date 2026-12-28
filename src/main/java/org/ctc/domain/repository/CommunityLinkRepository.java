package org.ctc.domain.repository;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.CommunityLink;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface CommunityLinkRepository extends JpaRepository<CommunityLink, UUID> {

    List<CommunityLink> findAllByOrderBySortIndexAscIdAsc();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM CommunityLink e ORDER BY e.sortIndex, e.id")
    List<CommunityLink> findAllForUpdate();

    @EntityGraph(attributePaths = {})
    @Query("SELECT e FROM CommunityLink e")
    List<CommunityLink> findAllForBackup();
}
