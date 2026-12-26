package org.ctc.domain.service;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.domain.model.TieBreakRule;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.RaceRepository;

/** The automatic texts of a playoff matchup that name a race; only a round with several races numbers them. */
public final class PlayoffRaceNames {

	private static final String TIE_BREAK = "Tie-break: winner of ";
	private static final Pattern TIE_BREAK_REASON = Pattern.compile(TIE_BREAK + "(?:the race|race \\d{1,3})");

	private PlayoffRaceNames() {
	}

	/** The name of the matchday that holds the race. */
	static String matchdayLabel(PlayoffMatchup matchup, int number) {
		String pairing = pairingLabel(matchup);
		return RaceNumbering.isNumbered(matchup) ? pairing + " - " + RaceNumbering.name(number) : pairing;
	}

	static String tieBreakReason(PlayoffMatchup matchup, List<Race> races, Race deciding) {
		return TIE_BREAK + (RaceNumbering.isNumbered(matchup) ? "race " + TieBreakRule.legNumber(races, deciding) : "the race");
	}

	/** The sort order of a new matchday; it numbers the races of a matchup that have no start time. */
	static int sortIndex(PlayoffMatchup matchup, int number) {
		return 100 + matchup.getRound().getRoundIndex() * 10 + number;
	}

	/** The only race of a matchup gains or loses its number with the number of races in the round; texts given by hand stay. */
	static void renameOnlyRace(PlayoffMatchup matchup, List<Race> remaining, RaceRepository races, MatchdayRepository matchdays) {
		if (remaining.size() != 1) return;
		renameTieBreak(matchup, remaining);
		var matchday = remaining.getFirst().getMatchday();
		String previous = matchday.getLabel();
		String pairing = pairingLabel(matchup);
		boolean unnumbered = previous.equals(pairing);
		if (!unnumbered && !previous.matches(Pattern.quote(pairing) + " - Race \\d{1,3}")) return;
		if (unnumbered != RaceNumbering.isNumbered(matchup)) return;
		String label = matchdayLabel(matchup, 1);
		var holders = matchdays.findByPhaseIdOrderBySortIndexAsc(matchday.getPhase().getId()).stream()
				.filter(day -> day.getLabel().strip().equalsIgnoreCase(label)).toList();
		if (!holders.stream().allMatch(day -> day.getMatches().isEmpty() && !races.existsByMatchdayId(day.getId()))) return;
		holders.forEach(day -> day.setLabel(previous));
		matchday.setLabel(label);
		boolean automaticOrder = matchday.getSortIndex() > sortIndex(matchup, 1) && matchday.getSortIndex() < sortIndex(matchup, 10);
		if (automaticOrder) matchday.setSortIndex(sortIndex(matchup, 1));
	}

	/** Renames the race that remains in a playoff matchup after others were deleted or replaced. */
	public static void renameAfterDeletion(Collection<Race> deleted, RaceRepository races, MatchdayRepository matchdays) {
		deleted.stream().map(Race::getPlayoffMatchup).filter(Objects::nonNull).distinct().forEach(matchup -> {
			matchup.getRaces().removeAll(deleted);
			renameOnlyRace(matchup, races.findByPlayoffMatchupId(matchup.getId()), races, matchdays);
		});
	}

	/** Changes the stored reason and its entry in the last line of the history; earlier decisions stay as written. */
	private static void renameTieBreak(PlayoffMatchup matchup, List<Race> remaining) {
		String previous = matchup.getDecisionReason();
		if (!matchup.isDecidedByTieBreak() || previous == null || !TIE_BREAK_REASON.matcher(previous).matches()) return;
		String reason = tieBreakReason(matchup, remaining, remaining.getFirst());
		matchup.setDecisionReason(reason);
		String history = matchup.getDecisionHistory();
		if (history != null && history.endsWith(previous)) {
			matchup.setDecisionHistory(history.substring(0, history.length() - previous.length()) + reason);
		}
	}

	/** Names the bracket position when the round has several matchups, because each race is a matchday with its own page. */
	private static String pairingLabel(PlayoffMatchup matchup) {
		var round = matchup.getRound();
		String position = round.getMatchups().size() > 1 ? " " + (matchup.getBracketPosition() + 1) : "";
		return round.getLabel() + position;
	}
}
