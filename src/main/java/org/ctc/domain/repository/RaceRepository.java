package org.ctc.domain.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.ctc.domain.model.Race;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface RaceRepository extends JpaRepository<Race, UUID>, RaceSelectionLockingRepository {

	@Override
	@EntityGraph(attributePaths = {"matchday.phase.season", "match", "playoffMatchup", "track", "car", "carPoolEntry", "settings"})
	List<Race> findAll();

	@EntityGraph(attributePaths = {"matchday", "match", "playoffMatchup", "track", "car", "carPoolEntry", "settings"})
	List<Race> findByMatchdayId(UUID matchdayId);

	/** Also fills the result collections of races that are already in the persistence context. */
	@EntityGraph(attributePaths = {"results", "settings"})
	List<Race> findWithResultsByIdIn(Collection<UUID> raceIds);

	/** Also fills the penalty collections of races that are already in the persistence context. */
	@EntityGraph(attributePaths = {"penaltyRevisions", "settings"})
	List<Race> findWithPenaltyRevisionsByIdIn(Collection<UUID> raceIds);

	/** The races of the seasons that have a result, with the results and everything a statistic reads of them. */
	@EntityGraph(attributePaths = {"matchday.phase.season", "matchday.group", "match.homeTeam.parentTeam", "match.awayTeam.parentTeam",
			"playoffMatchup.team1.parentTeam", "playoffMatchup.team2.parentTeam", "homeTeamOverride.parentTeam", "awayTeamOverride.parentTeam",
			"track", "car", "settings", "results.driver"})
	@Query("SELECT r FROM Race r WHERE r.matchday.phase.season.id IN :seasonIds AND r.results IS NOT EMPTY")
	List<Race> findWithResultsBySeasonIdIn(Collection<UUID> seasonIds);

	/** The given races whose match, or else playoff matchup, has a leg with results. */
	@Query("SELECT r.id FROM Race r WHERE r.id IN :raceIds AND EXISTS (SELECT leg.id FROM Race leg "
			+ "WHERE leg.results IS NOT EMPTY AND (leg.match = r.match OR r.match IS NULL AND leg.playoffMatchup = r.playoffMatchup))")
	Set<UUID> findIdsWithRecordedLegs(Collection<UUID> raceIds);

	/**
	 * The given races whose home and away team a record names. Unlike {@code PickLifecycleGuard.protects} it leaves out lineup
	 * submissions, which name no side, and adds publications, incident reports, penalties and DSQs.
	 */
	@Query("SELECT r.id FROM Race r WHERE r.id IN :raceIds AND (EXISTS (SELECT pick.id FROM MatchdayPick pick WHERE pick.race = r) "
			+ "OR EXISTS (SELECT attempt.id FROM PickPublicationAttempt attempt WHERE attempt.race = r) "
			+ "OR EXISTS (SELECT report.id FROM IncidentReport report WHERE report.race = r) "
			+ "OR EXISTS (SELECT penalty.id FROM RacePenaltyRevision penalty WHERE penalty.race = r) "
			+ "OR EXISTS (SELECT dsq.id FROM RaceDisqualificationRevision dsq WHERE dsq.race = r))")
	Set<UUID> findIdsWithRecordedTeams(Collection<UUID> raceIds);

	@EntityGraph(attributePaths = {"matchday", "match", "playoffMatchup", "track", "car", "carPoolEntry", "settings"})
	@Query("SELECT r FROM Race r WHERE r.matchday.phase.season.id = :seasonId")
	List<Race> findByMatchdaySeasonId(UUID seasonId);

	@EntityGraph(attributePaths = {"playoffMatchup", "track", "car"})
	List<Race> findByPlayoffMatchupId(UUID matchupId);

	@EntityGraph(attributePaths = {"playoffMatchup", "matchday", "track", "car"})
	List<Race> findByPlayoffMatchupRoundPlayoffId(UUID playoffId);

	@EntityGraph(attributePaths = {"matchday", "match", "track", "car"})
	List<Race> findByPlayoffMatchupIsNull();

	@EntityGraph(attributePaths = {"matchday.phase.season", "playoffMatchup.round.playoff.phase.season"})
	List<Race> findByCalendarEventIdIsNotNull();

	List<Race> findByMatchId(UUID matchId);

	/**
	 * The races of the parent team, or of its pairings, with a driver of the team: by a lineup row, by a result without
	 * one and a registration for the team, or because the race names the team in place of its parent.
	 */
	@EntityGraph(attributePaths = {"matchday"})
	@Query("SELECT r FROM Race r LEFT JOIN r.match m LEFT JOIN r.playoffMatchup p "
			+ "WHERE (r.homeTeamOverride.id = :parentId OR r.awayTeamOverride.id = :parentId OR m.homeTeam.id = :parentId "
			+ "OR m.awayTeam.id = :parentId OR p.team1.id = :parentId OR p.team2.id = :parentId) "
			+ "AND (EXISTS (SELECT l.id FROM RaceLineup l WHERE l.race = r AND l.team.id = :teamId) "
			+ "OR EXISTS (SELECT result.id FROM RaceResult result, SeasonDriver registration WHERE result.race = r "
			+ "AND registration.driver = result.driver AND registration.team.id = :teamId AND registration.season = r.matchday.phase.season "
			+ "AND NOT EXISTS (SELECT row.id FROM RaceLineup row WHERE row.race = r AND row.driver = result.driver)) "
			+ "OR (r.homeTeamOverride.id = :teamId OR r.awayTeamOverride.id = :teamId) "
			+ "AND NOT EXISTS (SELECT m2.id FROM Match m2 WHERE m2 = r.match AND (m2.homeTeam.id = :teamId OR m2.awayTeam.id = :teamId)) "
			+ "AND NOT EXISTS (SELECT p2.id FROM PlayoffMatchup p2 WHERE p2 = r.playoffMatchup AND (p2.team1.id = :teamId OR p2.team2.id = :teamId)))")
	List<Race> findWhereTeamStartsForParent(UUID teamId, UUID parentId);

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
