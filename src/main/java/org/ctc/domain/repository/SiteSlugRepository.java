package org.ctc.domain.repository;

import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.SiteSlug;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface SiteSlugRepository extends JpaRepository<SiteSlug, UUID> {

	@EntityGraph(attributePaths = {})
	@Query("SELECT e FROM SiteSlug e")
	List<SiteSlug> findAllForBackup();
}
