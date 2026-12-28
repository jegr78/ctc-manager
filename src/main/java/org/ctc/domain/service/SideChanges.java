package org.ctc.domain.service;

import java.util.List;

/** The matchups that turned after a change of seed numbers, and those that kept their sides with the reason. */
public record SideChanges(List<String> turned, List<String> kept) {

	public SideChanges {
		turned = List.copyOf(turned);
		kept = List.copyOf(kept);
	}

	/** Follows a success message; empty when no matchup was affected. */
	public String sentences() {
		return part(". Home and away turned: ", turned) + part(". Home and away kept: ", kept);
	}

	private static String part(String title, List<String> matchups) {
		return matchups.isEmpty() ? "" : title + String.join("; ", matchups);
	}
}
