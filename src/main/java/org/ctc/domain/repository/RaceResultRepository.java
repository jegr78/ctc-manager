package org.ctc.domain.repository;

import java.util.Collection;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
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

	/** The regular starts with a result of these drivers; {@code fielded} is null without a lineup row, then the registration names the team. */
	@Query("SELECT driver.id AS driverId, season AS season, fielded AS fielded, registered AS registered FROM RaceResult rr JOIN rr.driver driver "
			+ "JOIN rr.race race JOIN race.matchday matchday JOIN matchday.phase phase JOIN phase.season season "
			+ "LEFT JOIN RaceLineup lineup ON lineup.race = race AND lineup.driver = driver LEFT JOIN lineup.team fielded "
			+ "LEFT JOIN SeasonDriver registration ON registration.season = season AND registration.driver = driver "
			+ "LEFT JOIN registration.team registered WHERE driver.id IN :driverIds "
			+ "AND rr.outcome <> org.ctc.domain.model.RaceOutcome.DNS AND (lineup.id IS NULL OR lineup.guest = false)")
	List<RacedFor> findRegularStarts(Collection<UUID> driverIds);

	interface RacedFor {
		UUID getDriverId();

		Season getSeason();

		Team getFielded();

		Team getRegistered();
	}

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
