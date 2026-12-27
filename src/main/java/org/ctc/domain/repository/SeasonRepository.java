package org.ctc.domain.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.Season;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface SeasonRepository extends JpaRepository<Season, UUID>, SeasonLockingRepository {

	/**
	 * Returns the unique active season, if any.
	 *
	 * <p>Note: scoring, format, and dates live on {@link org.ctc.domain.model.SeasonPhase},
	 * not on {@code Season} directly. Use {@code seasonPhaseService.findRegularPhase(...)}
	 * or {@code season.getPhases()} to access them.
	 */
	Optional<Season> findByActiveTrue();

	/** Seasons with signups switched on, including those whose closing time has passed. */
	List<Season> findBySignupOpenTrue();

	/**
	 * Returns seasons containing the given team via the {@code seasonTeams} association.
	 */
	List<Season> findBySeasonTeamsTeamId(UUID teamId);

	/**
	 * Canonical season identity lookup. The result list contains 0, 1, or &gt;1 entries —
	 * no DB UNIQUE constraint enforces uniqueness on (year, number); callers must apply
	 * the contract (typically via {@code SeasonManagementService.findUnique}).
	 */
	List<Season> findByYearAndNumber(int year, int number);

	/**
	 * Legacy single-year lookup. Same 0/1/&gt;1 contract as
	 * {@link #findByYearAndNumber(int, int)}; used by the driver-sheet importer when a
	 * tab matches the legacy {@code ^\d{4}$} pattern.
	 */
	List<Season> findByYear(int year);

	/**
	 * Full-table finder used by {@code BackupExportService}.
	 *
	 * <p><strong>Note:</strong> eager-joining both {@code List<>} {@code @ManyToMany}
	 * collections ({@code cars} and {@code tracks}) in a single JPQL query triggers
	 * Hibernate's {@code MultipleBagFetchException}. The {@code @EntityGraph} therefore
	 * lists only {@code "cars"}; {@code BackupExportService} is
	 * {@code @Transactional(readOnly=true)}, so it can dereference {@code season.getTracks()}
	 * inside its own session — the collection materialises lazily without
	 * {@code LazyInitializationException}.
	 */
	@EntityGraph(attributePaths = {"cars"})
	@Query("SELECT e FROM Season e")
	List<Season> findAllForBackup();
}
