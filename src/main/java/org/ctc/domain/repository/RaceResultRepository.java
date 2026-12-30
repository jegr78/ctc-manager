package org.ctc.domain.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.RaceResult;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface RaceResultRepository extends JpaRepository<RaceResult, UUID> {
    @Query(value = "select rr.* from race_results rr join races r on r.id = rr.race_id where r.playoff_matchup_id = :matchupId and rr.disqualified = true order by rr.id for update", nativeQuery = true)
    List<RaceResult> findDisqualifiedPlayoffResultsForUpdate(UUID matchupId);
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    Optional<RaceResult> findFirstByRaceMatchdayPhaseRaceScoringId(UUID scoringId);
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    Optional<RaceResult> findFirstByRaceMatchdayPhaseId(UUID phaseId);
    boolean existsByRaceMatchdayPhaseId(UUID phaseId);

	@EntityGraph(attributePaths = {"driver"})
	List<RaceResult> findByRaceId(UUID raceId);

	@EntityGraph(attributePaths = {"driver", "race", "race.results"})
	List<RaceResult> findByDriverId(UUID driverId);

	Optional<RaceResult> findByRaceIdAndDriverId(UUID raceId, UUID driverId);

	@EntityGraph(attributePaths = {"driver", "race", "race.results"})
	@Query("SELECT rr FROM RaceResult rr WHERE rr.race.matchday.phase.season.id = :seasonId")
	List<RaceResult> findByRaceMatchdaySeasonId(UUID seasonId);

	@EntityGraph(attributePaths = {"driver", "race"})
	@Query("SELECT rr FROM RaceResult rr WHERE rr.driver.id = :driverId AND rr.race.matchday.phase.season.id = :seasonId")
	List<RaceResult> findByDriverIdAndRaceMatchdaySeasonId(UUID driverId, UUID seasonId);

	@EntityGraph(attributePaths = {"driver", "race", "race.results"})
	List<RaceResult> findByRacePlayoffMatchupIsNull();

	@EntityGraph(attributePaths = {"driver", "race", "race.results"})
	@Query("SELECT rr FROM RaceResult rr WHERE rr.race.playoffMatchup IS NULL AND rr.race.matchday.phase.season.id IN :seasonIds")
	List<RaceResult> findByRacePlayoffMatchupIsNullAndRaceMatchdaySeasonIdIn(List<UUID> seasonIds);

	/**
	 * Returns all race results for the given season IDs, including results from PLAYOFF-matchup-linked
	 * races. This is the D-19 replacement for
	 * {@link #findByRacePlayoffMatchupIsNullAndRaceMatchdaySeasonIdIn} in the alltime-ranking path.
	 *
	 * <p><strong>Tracked Behavior Change (v1.9 / D-19):</strong> Used by
	 * {@code DriverRankingService.calculateAlltimeRanking} to include PLAYOFF results in alltime totals.
	 */
	@EntityGraph(attributePaths = {"driver", "race", "race.match", "race.playoffMatchup", "race.settings"})
	@Query("SELECT rr FROM RaceResult rr WHERE rr.race.matchday.phase.season.id IN :seasonIds")
	List<RaceResult> findByRaceMatchdaySeasonIdIn(List<UUID> seasonIds);

	@EntityGraph(attributePaths = {"driver", "race", "race.match", "race.playoffMatchup", "race.settings"})
	List<RaceResult> findByRaceMatchdayPhaseId(UUID phaseId);

	@EntityGraph(attributePaths = {"driver", "race", "race.match", "race.playoffMatchup", "race.settings"})
	List<RaceResult> findByRacePlayoffMatchupRoundPlayoffPhaseId(UUID phaseId);

	@Override
	@EntityGraph(attributePaths = {"driver", "race", "race.match", "race.playoffMatchup", "race.settings"})
	List<RaceResult> findAll();

	/**
	 * Full-table finder used by {@code BackupExportService}.
	 *
	 * <p>Eager-fetches the two {@code @ManyToOne} associations: {@code race} and {@code driver}.
	 */
	@EntityGraph(attributePaths = {"race", "driver"})
	@Query("SELECT e FROM RaceResult e")
	List<RaceResult> findAllForBackup();
}
