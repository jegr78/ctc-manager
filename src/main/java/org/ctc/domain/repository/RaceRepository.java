package org.ctc.domain.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.Race;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface RaceRepository extends JpaRepository<Race, UUID>, RaceSelectionLockingRepository {

	@EntityGraph(attributePaths = {"matchday", "match", "track", "car"})
	List<Race> findByMatchdayId(UUID matchdayId);

	@EntityGraph(attributePaths = {"matchday", "match", "track", "car"})
	@Query("SELECT r FROM Race r WHERE r.matchday.phase.season.id = :seasonId")
	List<Race> findByMatchdaySeasonId(UUID seasonId);

	@EntityGraph(attributePaths = {"matchday", "match", "track", "car"})
	@Query("SELECT r FROM Race r WHERE r.matchday.phase.id = :phaseId AND r.playoffMatchup IS NULL")
	List<Race> findByMatchdayPhaseIdAndPlayoffMatchupIsNull(UUID phaseId);

	@EntityGraph(attributePaths = {"playoffMatchup", "track", "car"})
	List<Race> findByPlayoffMatchupId(UUID matchupId);

	@EntityGraph(attributePaths = {"playoffMatchup", "matchday", "track", "car"})
	List<Race> findByPlayoffMatchupRoundPlayoffId(UUID playoffId);

	@EntityGraph(attributePaths = {"matchday", "match", "track", "car"})
	List<Race> findByPlayoffMatchupIsNull();

	@EntityGraph(attributePaths = {"matchday.phase.season", "playoffMatchup.round.playoff.phase.season"})
	List<Race> findByCalendarEventIdIsNotNull();

	List<Race> findByMatchId(UUID matchId);

	@Query("SELECT r.matchday.id AS matchdayId, COUNT(r) AS races FROM Race r "
			+ "WHERE r.matchday.id IN :matchdayIds AND r.results IS NOT EMPTY GROUP BY r.matchday.id")
	List<ScoredRaces> countRacesWithResults(Collection<UUID> matchdayIds);

	interface ScoredRaces {
		UUID getMatchdayId();

		long getRaces();
	}

	@EntityGraph(attributePaths = {"match", "playoffMatchup"})
	List<Race> findByDateTimeBetween(Instant from, Instant to);

	boolean existsByCarId(UUID carId);

    boolean existsByCarPoolEntrySeasonId(UUID seasonId);

    boolean existsByMatchdayPhaseSeasonIdAndCarIsNotNull(UUID seasonId);

    boolean existsByMatchdayId(UUID matchdayId);

	boolean existsByTrackId(UUID trackId);

	/**
	 * Full-table finder used by {@code BackupExportService}.
	 *
	 * <p>Eager-fetches all seven {@code @ManyToOne} associations: {@code matchday},
	 * {@code match}, {@code track}, {@code car}, {@code playoffMatchup},
	 * {@code homeTeamOverride}, {@code awayTeamOverride}. {@code Race} is the deepest
	 * aggregate root in the export graph.
	 */
	@EntityGraph(attributePaths = {"matchday", "match", "track", "car", "playoffMatchup",
			"homeTeamOverride", "awayTeamOverride", "carPoolEntry"})
	@Query("SELECT e FROM Race e")
	List<Race> findAllForBackup();
}
