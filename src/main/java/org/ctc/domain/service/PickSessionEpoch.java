package org.ctc.domain.service;

import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.concurrent.atomic.AtomicLong;
import org.ctc.backup.event.BackupImportSucceededEvent;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.picks.ManagementPickActor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class PickSessionEpoch implements LongSupplier {
    private final AtomicLong generation = new AtomicLong();
    private final UUID instanceId = UUID.randomUUID();
    @Override public long getAsLong() { return generation.get(); }
    public String managementGeneration() { return instanceId + ":" + generation.get(); }

    /** Refuses a management form that was rendered before a restore or an application restart. */
    public void requireCurrent(ManagementPickActor actor) {
        if (actor.generation() != null && !actor.generation().equals(managementGeneration())) {
            throw new BusinessRuleException("This management form was reset by a restore or application restart; reload its current version");
        }
    }

    @Order(Ordered.HIGHEST_PRECEDENCE)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void afterRestore(BackupImportSucceededEvent event) { generation.incrementAndGet(); }
}
