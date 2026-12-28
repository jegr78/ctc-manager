package org.ctc.domain.repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.PlayoffMatchup;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface PlayoffMatchupRepository extends JpaRepository<PlayoffMatchup, UUID> {

	@EntityGraph(attributePaths = {"team1", "team2", "winner"})
	List<PlayoffMatchup> findByRoundIdOrderByBracketPositionAsc(UUID roundId);

	@EntityGraph(attributePaths = {"team1", "team2", "winner", "round"})
	List<PlayoffMatchup> findByRoundPlayoffId(UUID playoffId);

	@Query("SELECT COUNT(pm) > 0 FROM PlayoffMatchup pm LEFT JOIN pm.team1 t1 LEFT JOIN pm.team2 t2 "
			+ "WHERE pm.round.playoff.phase.season.id = :seasonId AND (t1.id = :teamId OR t2.id = :teamId)")
	boolean existsInSeasonForTeam(UUID seasonId, UUID teamId);

	@Query("SELECT COUNT(pm) > 0 FROM PlayoffMatchup pm LEFT JOIN pm.team1 t1 LEFT JOIN pm.team2 t2 "
			+ "WHERE pm.round.playoff.phase.season.id = :seasonId AND (t1.id IN :teamIds OR t2.id IN :teamIds) "
			+ "AND (pm.homeScore IS NOT NULL OR pm.awayScore IS NOT NULL OR pm.winner IS NOT NULL)")
	boolean existsDecided(UUID seasonId, Collection<UUID> teamIds);

	@EntityGraph(attributePaths = {"round.playoff.phase.season"})
	@Query("SELECT pm FROM PlayoffMatchup pm WHERE pm.team1.id = :teamId AND pm.team2.id = :otherId OR pm.team1.id = :otherId AND pm.team2.id = :teamId")
	List<PlayoffMatchup> findBetween(UUID teamId, UUID otherId);

	List<PlayoffMatchup> findByRoundPlayoffPhaseIdAndWinnerIsNotNull(UUID phaseId);

	@Query("SELECT COUNT(pm) > 0 FROM PlayoffMatchup pm WHERE pm.round.playoff.phase.id = :phaseId AND pm.bye = false "
			+ "AND (pm.homeScore IS NOT NULL OR pm.awayScore IS NOT NULL OR pm.winner IS NOT NULL)")
	boolean existsScoredInPhase(UUID phaseId);

	/**
	 * Full-table finder used by {@code BackupExportService}.
	 *
	 * <p>Eager-fetches the six {@code @ManyToOne} associations: {@code round},
	 * {@code team1}, {@code team2}, {@code winner}, {@code nextMatchup} and {@code loserNextMatchup} (self-FKs).
	 */
	@EntityGraph(attributePaths = {"round", "team1", "team2", "winner", "nextMatchup", "loserNextMatchup"})
	@Query("SELECT e FROM PlayoffMatchup e")
	List<PlayoffMatchup> findAllForBackup();
}
