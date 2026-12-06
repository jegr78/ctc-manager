package org.ctc.domain.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.PsnAlias;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PsnAliasRepository extends JpaRepository<PsnAlias, UUID> {

	Optional<PsnAlias> findByAliasIgnoreCase(String alias);

	boolean existsByAliasIgnoreCase(String alias);

	@Query("SELECT a FROM PsnAlias a JOIN FETCH a.driver WHERE LOWER(a.alias) IN :names")
	List<PsnAlias> findByLowerAliasIn(@Param("names") Collection<String> lowerCaseNames);

	List<PsnAlias> findByDriverId(UUID driverId);

	/**
	 * Full-table finder used by {@code BackupExportService}.
	 *
	 * <p>Eager-fetches the {@code driver} {@code @ManyToOne} association so the backup
	 * MixIn can render the driver-ID without triggering {@code LazyInitializationException}.
	 */
	@EntityGraph(attributePaths = {"driver"})
	@Query("SELECT e FROM PsnAlias e")
	List<PsnAlias> findAllForBackup();
}
