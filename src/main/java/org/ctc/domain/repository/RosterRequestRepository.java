package org.ctc.domain.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.RosterRequest;
import org.ctc.domain.model.RosterRequestStatus;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface RosterRequestRepository extends JpaRepository<RosterRequest, UUID> {

	List<RosterRequest> findBySeasonIdAndStatus(UUID seasonId, RosterRequestStatus status);

	@EntityGraph(attributePaths = {"team", "driver"})
	List<RosterRequest> findBySeasonId(UUID seasonId);

	@EntityGraph(attributePaths = {"season", "team", "driver"})
	List<RosterRequest> findAllByOrderBySubmittedAtAscPositionAsc();

	@EntityGraph(attributePaths = {"season", "team", "driver"})
	List<RosterRequest> findBySeasonIdOrderBySubmittedAtAscPositionAsc(UUID seasonId);

	@EntityGraph(attributePaths = "driver")
	Optional<RosterRequest> findWithDriverById(UUID id);

	List<RosterRequest> findByBatchIdOrderByPosition(UUID batchId);

	List<RosterRequest> findByDriverId(UUID driverId);

	long countByStatus(RosterRequestStatus status);

	long countBySeasonIdAndStatus(UUID seasonId, RosterRequestStatus status);

	@EntityGraph(attributePaths = {"season", "team", "driver"})
	@Query("SELECT e FROM RosterRequest e")
	List<RosterRequest> findAllForBackup();
}
