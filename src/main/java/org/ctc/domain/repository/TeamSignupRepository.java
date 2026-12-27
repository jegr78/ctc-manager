package org.ctc.domain.repository;

import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.TeamSignup;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface TeamSignupRepository extends JpaRepository<TeamSignup, UUID> {

	List<TeamSignup> findBySeasonId(UUID seasonId);

	List<TeamSignup> findBySeasonIdAndStatus(UUID seasonId, SignupStatus status);

	@EntityGraph(attributePaths = {"season", "seasonTeam"})
	@Query("SELECT e FROM TeamSignup e")
	List<TeamSignup> findAllForBackup();
}
