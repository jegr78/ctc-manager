package org.ctc.discord.repository;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface DiscordGlobalConfigRepository extends JpaRepository<DiscordGlobalConfig, Long> {

	DiscordGlobalConfig findFirstByOrderByIdAsc();

	/** Serializes changes that link or bind a Discord channel. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("SELECT e FROM DiscordGlobalConfig e WHERE e.id = :id")
	Optional<DiscordGlobalConfig> findByIdForUpdate(Long id);

	/**
	 * Full-table finder used by {@code BackupExportService}.
	 *
	 * <p>{@code DiscordGlobalConfig} has no JPA associations; the empty
	 * {@code @EntityGraph} keeps the contract uniform across all backup finders.
	 */
	@EntityGraph(attributePaths = {})
	@Query("SELECT e FROM DiscordGlobalConfig e")
	List<DiscordGlobalConfig> findAllForBackup();
}
