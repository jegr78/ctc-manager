package org.ctc.domain.repository;

import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.InfoGraphic;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface InfoGraphicRepository extends JpaRepository<InfoGraphic, UUID> {
    List<InfoGraphic> findBySeasonIdOrderBySortIndexAscIdAsc(UUID seasonId);

    List<InfoGraphic> findBySeasonIdAndShowInStreamTrueOrderBySortIndexAscIdAsc(UUID seasonId);

    boolean existsBySeasonId(UUID seasonId);

    @EntityGraph(attributePaths = {"season"})
    @Query("SELECT e FROM InfoGraphic e")
    List<InfoGraphic> findAllForBackup();
}
