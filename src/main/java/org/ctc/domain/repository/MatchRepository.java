package org.ctc.domain.repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Season;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface MatchRepository extends JpaRepository<Match, UUID> {

    boolean existsByDiscordChannelId(String channelId);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from Match m where m.discordChannelId = :channelId order by m.id")
    List<Match> findByDiscordChannelId(String channelId);
    List<Match> findAllByDiscordChannelIdOrderByIdAsc(String channelId);

	@EntityGraph(attributePaths = {"homeTeam", "awayTeam"})
	List<Match> findByMatchdayId(UUID matchdayId);

	@EntityGraph(attributePaths = {"homeTeam", "awayTeam"})
	List<Match> findByMatchdayIdInAndDiscordChannelIdIsNotNull(Collection<UUID> matchdayIds);

	/** Also fills the leg collections of matches that are already in the persistence context. */
	@EntityGraph(attributePaths = {"races", "races.settings"})
	List<Match> findWithRacesByIdIn(Collection<UUID> matchIds);

	/** The matchday ID of every match with a walkover, or with a score that no driver results back. */
	@Query("SELECT m.matchday.id FROM Match m WHERE m.matchday.id IN :matchdayIds AND (m.walkoverTeam IS NOT NULL "
			+ "OR (m.homeScore IS NOT NULL OR m.awayScore IS NOT NULL) "
			+ "AND NOT EXISTS (SELECT r.id FROM Race r WHERE r.match = m AND r.results IS NOT EMPTY))")
	List<UUID> findMatchdayIdsOfMatchesDecidedWithoutResults(Collection<UUID> matchdayIds);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from Match m where m.matchday.id = :matchdayId order by m.id")
    List<Match> findByMatchdayIdForUpdate(UUID matchdayId);

	@EntityGraph(attributePaths = {"homeTeam", "awayTeam", "matchday"})
	@Query("SELECT m FROM Match m WHERE m.matchday.phase.season.id = :seasonId")
	List<Match> findByMatchdaySeasonId(UUID seasonId);

	@Query("SELECT COUNT(m) > 0 FROM Match m LEFT JOIN m.awayTeam away "
			+ "WHERE m.matchday.phase.season.id = :seasonId AND (m.homeTeam.id = :teamId OR away.id = :teamId)")
	boolean existsInSeasonForTeam(UUID seasonId, UUID teamId);

	@Query("SELECT COUNT(m) > 0 FROM Match m LEFT JOIN m.awayTeam away "
			+ "WHERE m.matchday.phase.season.id = :seasonId AND (m.homeTeam.id IN :teamIds OR away.id IN :teamIds) "
			+ "AND (m.homeScore IS NOT NULL OR m.awayScore IS NOT NULL OR m.walkoverTeam IS NOT NULL)")
	boolean existsDecided(UUID seasonId, Collection<UUID> teamIds);

	/** The seasons in which the two teams have a match against each other. */
	@Query("SELECT DISTINCT season FROM Match m JOIN m.matchday matchday JOIN matchday.phase phase JOIN phase.season season "
			+ "WHERE m.homeTeam.id = :teamId AND m.awayTeam.id = :otherId OR m.homeTeam.id = :otherId AND m.awayTeam.id = :teamId")
	List<Season> findSeasonsBetween(UUID teamId, UUID otherId);

	@EntityGraph(attributePaths = {"homeTeam", "awayTeam", "matchday"})
	List<Match> findByMatchdayPhaseId(UUID phaseId);

	boolean existsByMatchdayIdAndHomeTeamIdAndAwayTeamId(UUID matchdayId, UUID homeTeamId, UUID awayTeamId);

	boolean existsByMatchdayIdAndHomeTeamIdAndByeTrue(UUID matchdayId, UUID homeTeamId);

	boolean existsByMatchdayIdAndHomeTeamIdAndAwayTeamIsNullAndByeFalse(UUID matchdayId, UUID homeTeamId);

	java.util.Optional<Match> findFirstByMatchdayIdAndHomeTeamIdAndAwayTeamId(UUID matchdayId, UUID homeTeamId, UUID awayTeamId);

	@Query("SELECT COUNT(m) > 0 FROM Match m WHERE m.matchday.phase.id = :phaseId AND m.bye = false "
			+ "AND (m.homeScore IS NOT NULL OR m.awayScore IS NOT NULL OR m.walkoverTeam IS NOT NULL)")
	boolean existsScoredInPhase(UUID phaseId);

	/**
	 * Full-table finder used by {@code BackupExportService}.
	 *
	 * <p>Eager-fetches the three {@code @ManyToOne} associations: {@code matchday},
	 * {@code homeTeam}, {@code awayTeam}.
	 */
	@EntityGraph(attributePaths = {"matchday", "homeTeam", "awayTeam", "walkoverTeam", "tieBreakWinner"})
	@Query("SELECT e FROM Match e")
	List<Match> findAllForBackup();
}
