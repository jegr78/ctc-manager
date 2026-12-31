package org.ctc.domain.picks;

/**
 * A roster change a team manager has not sent yet.
 *
 * @param driver the PSN ID of the driver, for a new one with his display name
 * @param note   what the change would do now
 */
public record PlannedRosterChange(RosterChange change, String driver, String note) {}
