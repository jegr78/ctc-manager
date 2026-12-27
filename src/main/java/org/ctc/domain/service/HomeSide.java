package org.ctc.domain.service;

/** The team at home in race 1, or in the only race of the pairing, and whether an admin decided it by hand. */
public record HomeSide(String team, boolean severalRaces, boolean byHand) {

	/** Who is at home, as pages show it. */
	public String sentence() {
		return team + " is at home" + (severalRaces ? " in race 1" : "") + (byHand ? ", set by hand" : "") + ".";
	}
}
