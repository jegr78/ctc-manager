package org.ctc.domain.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.Driver;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DriverRepository extends JpaRepository<Driver, UUID> {

	Optional<Driver> findByPsnId(String psnId);

	Optional<Driver> findByPsnIdIgnoreCase(String psnId);

	Optional<Driver> findByDiscordUserId(String discordUserId);

	/** The stored account, also if the driver was loaded before it changed. */
	@Query("SELECT d.discordUserId FROM Driver d WHERE d.id = :id")
	String findDiscordUserIdById(@Param("id") UUID id);

	@Query("SELECT d.discordUserId FROM Driver d WHERE d.discordUserId IS NOT NULL")
	java.util.Set<String> findLinkedDiscordUserIds();

	List<Driver> findByPsnIdIn(java.util.Collection<String> psnIds);

	@Query("SELECT d FROM Driver d WHERE LOWER(d.psnId) IN :names")
	List<Driver> findByLowerPsnIdIn(@Param("names") java.util.Collection<String> lowerCaseNames);

	List<Driver> findByActiveTrue();

	@EntityGraph(attributePaths = "aliases")
	@Query("""
			SELECT DISTINCT d FROM RaceResult rr JOIN rr.driver d JOIN rr.race r
			LEFT JOIN r.match m LEFT JOIN m.walkoverTeam mw LEFT JOIN r.playoffMatchup pm LEFT JOIN pm.walkoverTeam pw
			WHERE r.matchday.phase.season.id IN :seasonIds AND mw IS NULL AND pw IS NULL
			AND rr.outcome <> org.ctc.domain.model.RaceOutcome.DNS""")
	List<Driver> findWithResultsInSeasons(@Param("seasonIds") java.util.Collection<UUID> seasonIds);

	@Query("SELECT a.driver FROM PsnAlias a WHERE LOWER(a.alias) = LOWER(:alias)")
	Optional<Driver> findByAliasIgnoreCase(@Param("alias") String alias);

	@Query("""
			SELECT DISTINCT d FROM Driver d
			LEFT JOIN FETCH d.seasonDrivers sd
			LEFT JOIN FETCH sd.season s
			LEFT JOIN FETCH sd.team
			WHERE d.id = :id
			ORDER BY s.year ASC, s.number ASC
			""")
	Optional<Driver> findDetailById(@Param("id") UUID id);

	/**
	 * Full-table finder used by {@code BackupExportService}.
	 *
	 * <p>{@code Driver} only owns {@code @OneToMany} collections (psnAliases, ...) which the
	 * backup MixIn ignores; no {@code @ManyToOne} associations need eager-fetching.
	 */
	@EntityGraph(attributePaths = {})
	@Query("SELECT e FROM Driver e")
	List<Driver> findAllForBackup();

	@EntityGraph(attributePaths = "aliases")
	@Query("SELECT DISTINCT d FROM Driver d")
	List<Driver> findAllWithAliases();
}
