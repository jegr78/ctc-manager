package org.ctc.domain.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.TeamSignup;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface TeamSignupRepository extends JpaRepository<TeamSignup, UUID>, TeamSignupLockingRepository {

	List<TeamSignup> findBySeasonId(UUID seasonId);

	List<TeamSignup> findBySeasonIdAndStatus(UUID seasonId, SignupStatus status);

	@EntityGraph(attributePaths = {"season"})
	List<TeamSignup> findAllByOrderBySubmittedAtAscIdAsc();

	@EntityGraph(attributePaths = {"season"})
	List<TeamSignup> findBySeasonIdOrderBySubmittedAtAscIdAsc(UUID seasonId);

	@Query("SELECT e.season.id FROM TeamSignup e WHERE e.id = :id")
	Optional<UUID> findSeasonId(UUID id);

	long countByStatus(SignupStatus status);

	long countBySeasonIdAndStatus(UUID seasonId, SignupStatus status);

	@EntityGraph(attributePaths = {"season", "seasonTeam"})
	@Query("SELECT e FROM TeamSignup e")
	List<TeamSignup> findAllForBackup();
}
