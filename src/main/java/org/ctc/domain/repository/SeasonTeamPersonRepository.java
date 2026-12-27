package org.ctc.domain.repository;

import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.SeasonTeamPerson;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface SeasonTeamPersonRepository extends JpaRepository<SeasonTeamPerson, UUID> {

	List<SeasonTeamPerson> findBySeasonTeamSeasonIdOrderBySortIndexAsc(UUID seasonId);

	@EntityGraph(attributePaths = {"seasonTeam"})
	@Query("SELECT e FROM SeasonTeamPerson e")
	List<SeasonTeamPerson> findAllForBackup();
}
