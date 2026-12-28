package org.ctc.domain.repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.RecordedIncident;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface RecordedIncidentRepository extends JpaRepository<RecordedIncident, UUID> {

	boolean existsByRaceId(UUID raceId);

	@EntityGraph(attributePaths = {"reportingTeam"})
	List<RecordedIncident> findByRaceIdInOrderByCaseNumberAscIdAsc(Collection<UUID> raceIds);

	@Query("SELECT COALESCE(MAX(e.caseNumber), 0) FROM RecordedIncident e WHERE e.race.id IN :raceIds")
	int findHighestNumber(Collection<UUID> raceIds);

	@EntityGraph(attributePaths = {"reportingTeam", "race.matchday", "race.match", "race.playoffMatchup"})
	@Query("SELECT e FROM RecordedIncident e WHERE e.decision IS NOT NULL AND e.race.matchday.phase.season.id = :seasonId")
	List<RecordedIncident> findDecidedBySeasonId(UUID seasonId);

	List<RecordedIncident> findByRaceMatchdayPhaseSeasonId(UUID seasonId);

	@EntityGraph(attributePaths = {"race", "reportingTeam"})
	@Query("SELECT e FROM RecordedIncident e")
	List<RecordedIncident> findAllForBackup();
}
