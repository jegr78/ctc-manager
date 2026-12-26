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
final class PlayoffRaceNames {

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

	/** The only race of a matchup gains or loses its number with the number of races in the round; texts given by hand stay. */
	static void renameOnlyRace(PlayoffMatchup matchup, List<Race> races, MatchdayRepository matchdays) {
		if (races.size() != 1) return;
		var race = races.getFirst();
		if (matchup.isDecidedByTieBreak() && matchup.getDecisionReason() != null
				&& TIE_BREAK_REASON.matcher(matchup.getDecisionReason()).matches()) {
			matchup.setDecisionReason(tieBreakReason(matchup, races, race));
		}
		var matchday = race.getMatchday();
		String pairing = pairingLabel(matchup);
		boolean unnumbered = matchday.getLabel().equals(pairing);
		if (!unnumbered && !matchday.getLabel().matches(Pattern.quote(pairing) + " - Race \\d{1,3}")) return;
		if (unnumbered != RaceNumbering.isNumbered(matchup)) return;
		String label = matchdayLabel(matchup, 1);
		boolean taken = matchdays.findByPhaseIdOrderBySortIndexAsc(matchday.getPhase().getId()).stream()
				.anyMatch(day -> day.getLabel().strip().equalsIgnoreCase(label));
		if (!taken) matchday.setLabel(label);
	}

	/** Renames the race that remains in a playoff matchup after others were deleted. */
	static void renameAfterDeletion(Collection<Race> deleted, RaceRepository races, MatchdayRepository matchdays) {
		deleted.stream().map(Race::getPlayoffMatchup).filter(Objects::nonNull).distinct().forEach(matchup -> {
			matchup.getRaces().removeAll(deleted);
			renameOnlyRace(matchup, races.findByPlayoffMatchupId(matchup.getId()), matchdays);
		});
	}

	/** Names the bracket position when the round has several matchups, because each race is a matchday with its own page. */
	private static String pairingLabel(PlayoffMatchup matchup) {
		var round = matchup.getRound();
		String position = round.getMatchups().size() > 1 ? " " + (matchup.getBracketPosition() + 1) : "";
		return round.getLabel() + position;
	}
}
