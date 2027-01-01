package org.ctc.domain.service;

import java.util.UUID;

/**
 * A driver joined, left or changed a roster by a decision of management. Published inside the transaction. Imports
 * publish nothing.
 *
 * @param leftTeamId a team of the organisation the driver left, or null
 */
public record RosterMoved(UUID seasonId, UUID driverId, UUID leftTeamId) {}
