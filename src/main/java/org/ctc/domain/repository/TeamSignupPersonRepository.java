package org.ctc.domain.repository;

import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.TeamSignupPerson;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface TeamSignupPersonRepository extends JpaRepository<TeamSignupPerson, UUID> {

	@EntityGraph(attributePaths = {"signup"})
	@Query("SELECT e FROM TeamSignupPerson e")
	List<TeamSignupPerson> findAllForBackup();
}
