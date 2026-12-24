package org.ctc.domain.repository;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.SeasonFormat;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface SeasonPhaseGroupRepository extends JpaRepository<SeasonPhaseGroup, UUID> {

    List<SeasonPhaseGroup> findByPhaseIdOrderBySortIndex(UUID phaseId);

    @Query("SELECT DISTINCT g.phase.season.id FROM SeasonPhaseGroup g WHERE g.phase.phaseType = :type AND g.phase.layout = :layout AND g.phase.format = :format")
    Set<UUID> findSeasonIdsByPhase(PhaseType type, PhaseLayout layout, SeasonFormat format);

    /**
     * Full-table finder used by {@code BackupExportService}.
     *
     * <p>Eager-fetches the {@code phase} {@code @ManyToOne} association.
     */
    @EntityGraph(attributePaths = {"phase"})
    @Query("SELECT e FROM SeasonPhaseGroup e")
    List<SeasonPhaseGroup> findAllForBackup();
}
