package org.ctc.domain.picks;

import java.util.List;
import java.util.UUID;
import org.ctc.domain.lineups.LineupChoice;
import org.ctc.domain.model.RosterRequest;
import org.ctc.domain.model.RosterRequestKind;

/** What a team manager sees of the roster, in plain values that outlive the transaction. */
public record RosterView(String team, String season, List<LineupChoice> active, List<LineupChoice> former,
                         List<Request> open, List<Request> rejected) {

	public RosterView {
		active = List.copyOf(active);
		former = List.copyOf(former);
		open = List.copyOf(open);
		rejected = List.copyOf(rejected);
	}

	/**
	 * A stored request.
	 *
	 * @param driver   the PSN ID of the driver, for a new one the proposed PSN ID
	 * @param newPsnId the wanted PSN ID of a renamed driver, otherwise null
	 * @param reason   why management rejected it, null for an open one
	 */
	public record Request(UUID id, RosterRequestKind kind, String driver, String newPsnId, String reason) {

		public static Request of(RosterRequest request) {
			return new Request(request.getId(), request.getKind(),
					request.getDriver() == null ? request.getPsnId() : request.getDriver().getPsnId(),
					request.getKind() == RosterRequestKind.RENAME ? request.getPsnId() : null, request.getReason());
		}

		/** The change in the words of the bot. */
		public String words() {
			return kind.getVerb() + " " + driver + (newPsnId == null ? "" : " to " + newPsnId);
		}
	}
}
