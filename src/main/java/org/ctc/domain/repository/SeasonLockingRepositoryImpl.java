package org.ctc.domain.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.Season;
import org.springframework.stereotype.Repository;

@Repository
public class SeasonLockingRepositoryImpl implements SeasonLockingRepository {
    @PersistenceContext
    private EntityManager entityManager;

    @Override
    public Optional<Season> findByIdForUpdate(UUID id) {
        entityManager.flush();
        var rows = entityManager.createQuery("select s from Season s where s.id = :id", Season.class)
                .setParameter("id", id).setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList();
        // Refresh stale request state after acquiring the database lock.
        for (var season : rows) entityManager.refresh(season, LockModeType.PESSIMISTIC_WRITE);
        return rows.stream().findFirst();
    }

    @Override
    public List<Season> findSignupOpenForUpdate() {
        entityManager.flush();
        // Every writer that locks several seasons sorts the IDs in Java; SQL sorts them differently.
        entityManager.createQuery("select s.id from Season s", UUID.class).getResultStream().sorted().toList()
                .forEach(this::findByIdForUpdate);
        // A second query sees seasons that were added while this transaction waited for the locks.
        var rows = entityManager.createQuery("select s from Season s where s.signupOpen = true", Season.class)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList();
        for (var season : rows) entityManager.refresh(season, LockModeType.PESSIMISTIC_WRITE);
        return rows;
    }
}
