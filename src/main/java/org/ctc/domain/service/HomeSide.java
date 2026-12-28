package org.ctc.domain.service;

import java.util.UUID;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Team;

/** The team at home in race 1, or in the only race of the pairing, and whether an admin decided it by hand. */
public record HomeSide(UUID teamId, String team, boolean severalRaces, boolean byHand) {

	public HomeSide(Team team, boolean severalRaces, boolean byHand) {
		this(team.getId(), team.getShortName(), severalRaces, byHand);
	}

	/** Rejects a request from a page that showed another team at home. */
	public static void requireUnchanged(Team home, UUID expected) {
		if (home == null || !home.getId().equals(expected)) {
			throw new BusinessRuleException("Nothing was changed, because the sides have changed since this page was opened."
					+ (home == null ? "" : " " + home.getShortName() + " is at home now"));
		}
	}

	/** Who is at home, as pages show it. */
	public String sentence() {
		return team + " is at home" + (severalRaces ? " in race 1" : "") + (byHand ? ", set by hand" : "") + ".";
	}
}
