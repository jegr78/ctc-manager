package org.ctc.domain.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.Playoff;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface PlayoffRepository extends JpaRepository<Playoff, UUID> {

	/** The bracket of the PLAYOFF phase; a placement bracket is found through {@link #findAllBySeasonId}. */
	@Query("SELECT p FROM Playoff p WHERE p.phase.season.id = :seasonId AND p.phase.phaseType = org.ctc.domain.model.PhaseType.PLAYOFF")
	Optional<Playoff> findBySeasonId(UUID seasonId);

	/** Every bracket of the season, the playoff before a placement bracket. */
	@Query("SELECT p FROM Playoff p WHERE p.phase.season.id = :seasonId "
			+ "ORDER BY CASE WHEN p.phase.phaseType = org.ctc.domain.model.PhaseType.PLAYOFF THEN 0 ELSE 1 END")
	List<Playoff> findAllBySeasonId(UUID seasonId);

	Optional<Playoff> findByPhaseId(UUID phaseId);

	boolean existsByPhaseSeasonId(UUID seasonId);

	/**
	 * Full-table finder used by {@code BackupExportService}.
	 *
	 * <p>Eager-fetches the {@code phase} {@code @ManyToOne} association.
	 */
	@EntityGraph(attributePaths = {"phase"})
	@Query("SELECT e FROM Playoff e")
	List<Playoff> findAllForBackup();
}
