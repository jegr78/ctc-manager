package org.ctc.domain.service;

import java.util.List;

/**
 * The matchups that turned after a change of seed numbers, those that kept their sides with the reason, and those that lost
 * the stream link and streamer of their former teams.
 */
public record SideChanges(List<String> turned, List<String> kept, List<String> withoutBroadcast) {

	public SideChanges {
		turned = List.copyOf(turned);
		kept = List.copyOf(kept);
		withoutBroadcast = List.copyOf(withoutBroadcast);
	}

	/** Follows a success message; empty when no matchup was affected. */
	public String sentences() {
		return part(". Home and away turned: ", turned) + part(". Home and away kept: ", kept)
				+ withoutBroadcast(withoutBroadcast);
	}

	/** Follows a success message; empty when no matchup lost its stream link and streamer. */
	public static String withoutBroadcast(List<String> matchups) {
		return part(". Stream link and streamer of the former teams removed: ", matchups);
	}

	private static String part(String title, List<String> matchups) {
		return matchups.isEmpty() ? "" : title + String.join("; ", matchups);
	}
}
