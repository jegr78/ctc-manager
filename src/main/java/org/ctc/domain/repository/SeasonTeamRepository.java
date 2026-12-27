package org.ctc.domain.repository;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.SeasonTeam;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

public interface SeasonTeamRepository extends JpaRepository<SeasonTeam, UUID> {

	@EntityGraph(attributePaths = {"team"})
	List<SeasonTeam> findBySeasonId(UUID seasonId);

	Optional<SeasonTeam> findBySeasonIdAndTeamId(UUID seasonId, UUID teamId);

	@Query("SELECT e.id FROM SeasonTeam e WHERE e.season.id = :seasonId AND e.team.id = :teamId")
	Optional<UUID> findIdBySeasonIdAndTeamId(UUID seasonId, UUID teamId);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("SELECT e FROM SeasonTeam e WHERE e.id = :id")
	Optional<SeasonTeam> findByIdForUpdate(UUID id);

	@Transactional
	void deleteBySeasonIdAndTeamId(UUID seasonId, UUID teamId);

	/**
	 * Full-table finder used by {@code BackupExportService}.
	 *
	 * <p>Eager-fetches the three {@code @ManyToOne} associations: {@code season},
	 * {@code team}, {@code successor} (the self-FK to another SeasonTeam).
	 */
	@EntityGraph(attributePaths = {"season", "team", "successor"})
	@Query("SELECT e FROM SeasonTeam e")
	List<SeasonTeam> findAllForBackup();
}
