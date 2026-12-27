package org.ctc.domain.service;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Season;

/** The matchups that lead to others along the links of the bracket, whatever their dates are. */
final class BracketPath {

	private BracketPath() {
	}

	/** Every matchup before {@code targets}; the targets themselves only when {@code including}. */
	static Collection<PlayoffMatchup> to(Collection<PlayoffMatchup> targets, boolean including) {
		Map<UUID, PlayoffMatchup> found = new LinkedHashMap<>();
		var open = new ArrayDeque<>(targets);
		while (!open.isEmpty()) {
			var target = open.poll();
			target.getRound().getPlayoff().getRounds().stream().flatMap(round -> round.getMatchups().stream())
					.filter(matchup -> leadsTo(matchup.getNextMatchup(), target) || leadsTo(matchup.getLoserNextMatchup(), target))
					.filter(matchup -> found.putIfAbsent(matchup.getId(), matchup) == null).forEach(open::add);
		}
		targets.forEach(target -> {
			if (including) found.put(target.getId(), target);
			else found.remove(target.getId());
		});
		return found.values();
	}

	static boolean playsIn(PlayoffMatchup matchup, Season season, UUID activeTeamId) {
		return Stream.of(true, false).map(matchup::getSlot).anyMatch(team -> team != null && season.activeTeam(team).getId().equals(activeTeamId));
	}

	private static boolean leadsTo(PlayoffMatchup next, PlayoffMatchup target) {
		return next != null && next.getId().equals(target.getId());
	}
}
