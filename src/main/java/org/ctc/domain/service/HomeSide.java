package org.ctc.domain.service;

import java.util.UUID;
import org.ctc.domain.model.Team;

/** The team at home in race 1, or in the only race of the pairing, and whether an admin decided it by hand. */
public record HomeSide(UUID teamId, String team, boolean severalRaces, boolean byHand) {

	public HomeSide(Team team, boolean severalRaces, boolean byHand) {
		this(team.getId(), team.getShortName(), severalRaces, byHand);
	}

	/** Who is at home, as pages show it. */
	public String sentence() {
		return team + " is at home" + (severalRaces ? " in race 1" : "") + (byHand ? ", set by hand" : "") + ".";
	}
}
