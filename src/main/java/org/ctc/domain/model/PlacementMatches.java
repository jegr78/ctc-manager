package org.ctc.domain.model;

/** Which places below the winner a bracket plays out. */
public enum PlacementMatches {
	NONE,
	/** Only the losers of the last round before the final play again. */
	THIRD_PLACE,
	ALL
}
