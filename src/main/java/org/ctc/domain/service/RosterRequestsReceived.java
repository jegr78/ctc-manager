package org.ctc.domain.service;

import java.util.UUID;

/** Published inside the transaction that stores the roster requests of one sending. */
public record RosterRequestsReceived(UUID batchId) {
}
