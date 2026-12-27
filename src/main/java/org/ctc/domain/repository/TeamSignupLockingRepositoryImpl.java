package org.ctc.domain.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.TeamSignup;
import org.springframework.stereotype.Repository;

@Repository
public class TeamSignupLockingRepositoryImpl implements TeamSignupLockingRepository {
    @PersistenceContext
    private EntityManager entityManager;

    @Override
    public Optional<TeamSignup> findByIdForUpdate(UUID id) {
        entityManager.flush();
        var rows = entityManager.createQuery("select s from TeamSignup s where s.id = :id", TeamSignup.class)
                .setParameter("id", id).setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList();
        // The query returns an already loaded signup with its old status.
        for (var signup : rows) entityManager.refresh(signup, LockModeType.PESSIMISTIC_WRITE);
        return rows.stream().findFirst();
    }
}
