package org.ctc.domain.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.RosterRequest;
import org.ctc.domain.model.RosterRequestStatus;
import org.ctc.domain.model.Team;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;

public interface RosterRequestRepository extends JpaRepository<RosterRequest, UUID>, JpaSpecificationExecutor<RosterRequest> {

	List<RosterRequest> findBySeasonIdAndStatus(UUID seasonId, RosterRequestStatus status);

	@EntityGraph(attributePaths = {"team", "driver"})
	List<RosterRequest> findBySeasonId(UUID seasonId);

	@EntityGraph(attributePaths = {"season", "team", "driver"})
	List<RosterRequest> findByStatusOrderBySubmittedAtAscPositionAsc(RosterRequestStatus status);

	@EntityGraph(attributePaths = {"season", "team", "driver"})
	List<RosterRequest> findBySeasonIdAndStatusOrderBySubmittedAtAscPositionAsc(UUID seasonId, RosterRequestStatus status);

	@Override
	@EntityGraph(attributePaths = {"season", "team", "driver"})
	Page<RosterRequest> findAll(Specification<RosterRequest> filter, Pageable page);

	@Query("SELECT DISTINCT t FROM RosterRequest e JOIN e.team t WHERE e.status <> org.ctc.domain.model.RosterRequestStatus.OPEN")
	List<Team> findTeamsWithDecidedRequests();

	@EntityGraph(attributePaths = "driver")
	Optional<RosterRequest> findWithDriverById(UUID id);

	List<RosterRequest> findByBatchIdOrderByPosition(UUID batchId);

	@EntityGraph(attributePaths = {"season", "team", "driver"})
	List<RosterRequest> findByIdInOrderBySubmittedAtAscPositionAsc(Collection<UUID> ids);

	List<RosterRequest> findByDriverId(UUID driverId);

	long countByStatus(RosterRequestStatus status);

	long countBySeasonIdAndStatus(UUID seasonId, RosterRequestStatus status);

	@EntityGraph(attributePaths = {"season", "team", "driver"})
	@Query("SELECT e FROM RosterRequest e")
	List<RosterRequest> findAllForBackup();
}
