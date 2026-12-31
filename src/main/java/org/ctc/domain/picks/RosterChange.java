package org.ctc.domain.picks;

import java.util.UUID;
import org.ctc.domain.model.RosterRequest;
import org.ctc.domain.model.RosterRequestKind;

/** One wanted change to a roster; {@code psnId} names a new driver or the new PSN ID of a renamed one. */
public record RosterChange(RosterRequestKind kind, UUID driverId, String psnId, String displayName) {

	/** Whether both concern one driver, a known one or a new one with the same PSN ID. */
	public boolean sameDriver(RosterChange other) {
		return driverId != null ? driverId.equals(other.driverId) : other.driverId == null && psnId != null && psnId.equalsIgnoreCase(other.psnId);
	}

	public static RosterChange of(RosterRequest request) {
		return new RosterChange(request.getKind(), request.getDriver() == null ? null : request.getDriver().getId(),
				request.getPsnId(), request.getDisplayName());
	}
}
