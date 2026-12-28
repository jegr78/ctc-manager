package org.ctc.dataimport;

import java.util.List;

/**
 * What an import would do, for its preview.
 *
 * @param replacements  one line per stored result the import replaces in any case
 * @param choices       the scorecards whose race the admin has to choose
 * @param planned       whether results go into stored races that need no choice
 * @param lineupStored  whether one of those races has a lineup
 * @param state         identifies the scorecards and the stored data; sent back with the decisions
 */
public record ImportTarget(List<String> replacements, List<RaceChoice> choices, boolean planned, boolean lineupStored, String state) {

	public ImportTarget {
		replacements = List.copyOf(replacements);
		choices = List.copyOf(choices);
	}

	/** Whether the import replaces results whatever race the admin chooses. */
	public boolean replacesResults() {
		return !replacements.isEmpty() || choices.stream().anyMatch(choice -> choice.options().stream()
				.allMatch(option -> option.blocked() || option.replacement() != null));
	}

	/** Whether the page needs the confirmation, at least for one of the races to choose from. */
	public boolean mayReplaceResults() {
		return !replacements.isEmpty() || choices.stream().flatMap(choice -> choice.options().stream()).anyMatch(option -> option.replacement() != null);
	}

	/** @param scorecard the index of the scorecard in the import */
	public record RaceChoice(int scorecard, List<RaceOption> options) {
		public RaceChoice {
			options = List.copyOf(options);
		}
	}

	/** @param replacement the results this race loses, null without any */
	public record RaceOption(String value, String label, String replacement, boolean selected, boolean blocked) {
	}
}
