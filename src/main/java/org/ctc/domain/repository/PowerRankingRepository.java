package org.ctc.domain.repository;

import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.PowerRanking;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface PowerRankingRepository extends JpaRepository<PowerRanking, UUID> {

	List<PowerRanking> findBySeasonId(UUID seasonId);

	@EntityGraph(attributePaths = {"season", "matchday", "playoffRound"})
	@Query("SELECT e FROM PowerRanking e")
	List<PowerRanking> findAllForBackup();
}
