package org.ctc.domain.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface RaceLineupRepository extends JpaRepository<RaceLineup, UUID> {
    boolean existsByRaceId(UUID raceId);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_READ)
    @EntityGraph(attributePaths = {"driver", "team"})
    @Query("select lineup from RaceLineup lineup where lineup.race.id=:raceId order by lineup.id")
    List<RaceLineup> findByRaceIdForIncidentUpdate(UUID raceId);


	@EntityGraph(attributePaths = {"driver", "team"})
	List<RaceLineup> findByRaceId(UUID raceId);

	@EntityGraph(attributePaths = {"driver", "team"})
	List<RaceLineup> findByRaceIdAndTeamId(UUID raceId, UUID teamId);

	List<RaceLineup> findByRaceIdIn(Collection<UUID> raceIds);

	Optional<RaceLineup> findByRaceIdAndDriverId(UUID raceId, UUID driverId);

	List<RaceLineup> findByDriverId(UUID driverId);

	@EntityGraph(attributePaths = {"driver", "team", "race"})
	List<RaceLineup> findByRaceMatchdayId(UUID matchdayId);

	/** One row per start of a driver for one of the teams, without loading the race. */
	@Query("SELECT season AS season, team AS team, driver AS driver FROM RaceLineup lineup JOIN lineup.team team "
			+ "JOIN lineup.driver driver JOIN lineup.race race JOIN race.matchday matchday JOIN matchday.phase phase "
			+ "JOIN phase.season season WHERE team.id IN :teamIds")
	List<FieldedDriver> findFieldedDrivers(Collection<UUID> teamIds);

	interface FieldedDriver {
		Season getSeason();

		Team getTeam();

		Driver getDriver();
	}

	@EntityGraph(attributePaths = {"driver", "team"})
	@Query("SELECT rl FROM RaceLineup rl WHERE rl.race.matchday.phase.season.id = :seasonId")
	List<RaceLineup> findByRaceMatchdaySeasonId(UUID seasonId);

	/** Starts for one of {@code otherTeamIds} by drivers who also started for the team on the same matchday. */
	@EntityGraph(attributePaths = {"driver", "team", "race.matchday"})
	@Query("SELECT other FROM RaceLineup other WHERE other.team.id IN :otherTeamIds AND other.team.id <> :teamId "
			+ "AND EXISTS (SELECT own.id FROM RaceLineup own WHERE own.team.id = :teamId AND own.driver = other.driver "
			+ "AND own.race.matchday = other.race.matchday)")
	List<RaceLineup> findStartsOnSameMatchday(UUID teamId, Collection<UUID> otherTeamIds);

	boolean existsByRaceMatchdayPhaseSeasonIdAndTeamId(UUID seasonId, UUID teamId);

	/**
	 * Returns RaceLineup entries for a specific driver in a specific season.
	 * Used to attribute stand-in drivers who have no REGULAR-phase PhaseTeam row.
	 */
	@EntityGraph(attributePaths = {"driver", "team"})
	@Query("SELECT rl FROM RaceLineup rl WHERE rl.driver.id = :driverId AND rl.race.matchday.phase.season.id = :seasonId")
	List<RaceLineup> findByDriverIdAndRaceMatchdaySeasonId(UUID driverId, UUID seasonId);

	/**
	 * Full-table finder used by {@code BackupExportService}.
	 *
	 * <p>Eager-fetches the three {@code @ManyToOne} associations: {@code race},
	 * {@code driver}, {@code team}.
	 */
	@EntityGraph(attributePaths = {"race", "driver", "team"})
	@Query("SELECT e FROM RaceLineup e")
	List<RaceLineup> findAllForBackup();

	interface DriverTeam {
		UUID getDriverId();

		Team getTeam();
	}

	/** Every team a driver raced for, without guest starts. */
	@Query("SELECT DISTINCT l.driver.id AS driverId, t AS team FROM RaceLineup l JOIN l.team t WHERE l.guest = false")
	List<DriverTeam> findRegularTeamsByDriver();

	/** The starts that show an alternative PSN ID. */
	@Query("SELECT DISTINCT l FROM RaceLineup l JOIN FETCH l.driver d LEFT JOIN FETCH d.aliases WHERE l.psnId IS NOT NULL")
	List<RaceLineup> findWithPsnId();
}
