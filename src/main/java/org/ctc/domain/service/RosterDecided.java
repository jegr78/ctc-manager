package org.ctc.domain.service;

import java.util.List;
import java.util.UUID;

/**
 * Roster requests that one call approved or rejected. Published outside a transaction, after the last commit, so a
 * listener needs {@code @EventListener} or {@code @TransactionalEventListener(fallbackExecution = true)}.
 */
public record RosterDecided(List<UUID> requestIds) {
	public RosterDecided { requestIds = List.copyOf(requestIds); }
}
