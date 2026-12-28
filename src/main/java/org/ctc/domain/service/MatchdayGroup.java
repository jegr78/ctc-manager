package org.ctc.domain.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.Matchday;

/** The matchdays of one phase under its name, for a select that offers those of several phases. */
public record MatchdayGroup(String label, List<Choice> choices) {

	public MatchdayGroup {
		choices = List.copyOf(choices);
	}

	public record Choice(Matchday matchday, String label) {
	}

	/** One group per phase, those with a table before the brackets. All names carry the season when there are several. */
	public static List<MatchdayGroup> of(List<Matchday> matchdays) {
		var byPhase = new LinkedHashMap<UUID, List<Matchday>>();
		matchdays.stream().sorted(Comparator.comparing((Matchday day) -> day.getSeason().getDisplayLabel())
						.thenComparing(day -> day.getPhase().isBracket()).thenComparing(day -> day.getPhase().getSortIndex())
						.thenComparing(Matchday::getSortIndex)
						.thenComparing(day -> day.getGroup() == null ? -1 : day.getGroup().getSortIndex())
						.thenComparing(Matchday::getLabel))
				.forEach(day -> byPhase.computeIfAbsent(day.getPhase().getId(), phase -> new ArrayList<>()).add(day));
		boolean severalSeasons = matchdays.stream().map(day -> day.getSeason().getId()).distinct().count() > 1;
		return byPhase.values().stream().map(days -> {
			var phase = days.getFirst().getPhase();
			String season = severalSeasons ? phase.getSeason().getDisplayLabel() + " — " : "";
			return new MatchdayGroup(season + phase.title(),
					days.stream().map(day -> new Choice(day, season + day.getLabelWithGroup())).toList());
		}).toList();
	}
}
