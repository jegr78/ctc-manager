package org.ctc.domain.service;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.PlayoffRound;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.domain.model.TieBreakRule;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.RaceRepository;

/** The automatic texts of a bracket: its ranges of places, the matchday of each race and the reason of a tie-break. */
public final class PlayoffRaceNames {

	private static final String TIE_BREAK = "Tie-break: winner of ";
	private static final Pattern TIE_BREAK_REASON = Pattern.compile(TIE_BREAK + "(?:the race|race \\d{1,3})");

	private static final Pattern RANGE = Pattern.compile("Places (\\d{1,3})-(\\d{1,3})");
	private static final Pattern RANGE_MATCHDAY = Pattern.compile("(" + RANGE.pattern() + ")(?: - Match \\d{1,3})?( - Race \\d{1,3})?");

	static final Pattern NUMBERED = Pattern.compile("- (?:Race|Leg) (\\d{1,3})$");

	private PlayoffRaceNames() {
	}

	/** "Places 9-13" */
	static String range(int first, int last) {
		return "Places %d-%d".formatted(first, last);
	}

	/**
	 * Brings the ranges of a bracket and the matchdays named after them in line with the teams that play. A matchday with a name given
	 * by hand or with races of several matchups stays, and so does one whose new name another matchday with races has.
	 */
	static void follow(Playoff playoff, RaceRepository races, MatchdayRepository matchdays) {
		var field = PlayoffField.of(playoff);
		playoff.getRounds().stream().filter(round -> isRange(round, round.getLabel()))
				.forEach(round -> round.setLabel(range(round.getBestPlace(), field.lastPlace(round))));
		var renamed = new LinkedHashMap<Matchday, String>();
		var byMatchday = races.findByPlayoffMatchupRoundPlayoffId(playoff.getId()).stream()
				.filter(race -> race.getMatchday() != null).collect(Collectors.groupingBy(Race::getMatchday, LinkedHashMap::new, Collectors.toList()));
		byMatchday.forEach((matchday, held) -> {
			var matchup = held.getFirst().getPlayoffMatchup();
			var name = RANGE_MATCHDAY.matcher(matchday.getLabel());
			boolean shared = held.stream().map(race -> race.getPlayoffMatchup().getId()).distinct().count() > 1;
			if (shared || !field.holdsMatch(matchup) || !isRange(matchup.getRound(), matchup.getRound().getLabel())
					|| !name.matches() || !isRange(matchup.getRound(), name.group(1))) return;
			String label = pairingLabel(matchup) + (name.group(4) == null ? "" : name.group(4));
			if (!label.equals(matchday.getLabel())) renamed.put(matchday, label);
		});
		if (!renamed.isEmpty()) rename(renamed, matchdays.findByPhaseIdOrderBySortIndexAsc(playoff.getPhase().getId()), races);
	}

	/** An empty matchday that holds a wanted name takes one that becomes free. */
	private static void rename(Map<Matchday, String> renamed, List<Matchday> all, RaceRepository races) {
		var empty = all.stream().filter(day -> !renamed.containsKey(day) && day.getMatches().isEmpty() && !races.existsByMatchdayId(day.getId())).toList();
		var taken = all.stream().filter(day -> !renamed.containsKey(day) && !empty.contains(day)).map(day -> key(day.getLabel()))
				.collect(Collectors.toCollection(HashSet::new));
		boolean changed = true;
		while (changed) {
			var kept = renamed.entrySet().stream().filter(entry -> taken.contains(key(entry.getValue()))).map(Map.Entry::getKey).toList();
			kept.forEach(day -> taken.add(key(day.getLabel())));
			changed = renamed.keySet().removeAll(kept);
		}
		var wanted = renamed.values().stream().map(PlayoffRaceNames::key).collect(Collectors.toSet());
		var free = new ArrayDeque<>(renamed.keySet().stream().map(Matchday::getLabel).filter(label -> !wanted.contains(key(label))).toList());
		empty.stream().filter(day -> wanted.contains(key(day.getLabel())) && !free.isEmpty()).forEach(day -> day.setLabel(free.poll()));
		renamed.forEach(Matchday::setLabel);
	}

	private static String key(String label) {
		return label.strip().toLowerCase(Locale.ROOT);
	}

	/** Whether the text is an automatic name of the round, for any number of teams in it. */
	private static boolean isRange(PlayoffRound round, String text) {
		var range = RANGE.matcher(text);
		if (round.getBestPlace() == 1 || round.getMatchups().size() < 2 || !range.matches()) return false;
		int last = Integer.parseInt(range.group(2));
		return Integer.parseInt(range.group(1)) == round.getBestPlace() && last > round.getBestPlace()
				&& last < round.getBestPlace() + 2 * round.getMatchups().size();
	}

	/** The name of the matchday that holds the race. */
	static String matchdayLabel(PlayoffMatchup matchup, int number) {
		String pairing = pairingLabel(matchup);
		return RaceNumbering.isNumbered(matchup) ? pairing + " - " + RaceNumbering.name(number) : pairing;
	}

	static String tieBreakReason(PlayoffMatchup matchup, List<Race> races, Race deciding) {
		return TIE_BREAK + (RaceNumbering.isNumbered(matchup) ? "race " + TieBreakRule.legNumber(races, deciding) : "the race");
	}

	/** The sort order of a new matchday, by round, bracket position and race; it numbers the races of a matchup that have no start time. */
	static int sortIndex(PlayoffMatchup matchup, int number) {
		return 100 + matchup.getRound().getRoundIndex() * 100 + matchup.getBracketPosition() * 10 + number;
	}

	/**
	 * A free sort order for the matchday of race {@code number}, after the earlier and before the later races of the matchup.
	 *
	 * @param own the matchday that gets the number, or null for a new one
	 */
	static int freeSortIndex(PlayoffMatchup matchup, int number, Matchday own, List<Matchday> ofPhase, List<Race> races) {
		var taken = ofPhase.stream().filter(day -> day != own).map(Matchday::getSortIndex).collect(Collectors.toSet());
		var others = races.stream().map(Race::getMatchday).filter(day -> day != own).toList();
		int after = others.stream().filter(day -> raceNumber(day) < number).mapToInt(Matchday::getSortIndex).max().orElse(Integer.MIN_VALUE);
		int before = others.stream().filter(day -> raceNumber(day) > number).mapToInt(Matchday::getSortIndex).min().orElse(Integer.MAX_VALUE);
		int index = Math.max(sortIndex(matchup, number), after == Integer.MIN_VALUE ? after : after + 1);
		while (taken.contains(index)) index++;
		if (index < before) return index;
		for (int lower = before - 1; lower > Math.max(after, 0); lower--) if (!taken.contains(lower)) return lower;
		return index;
	}

	/** The number in the name of the matchday; one without a number holds the first race. */
	private static int raceNumber(Matchday matchday) {
		var number = NUMBERED.matcher(matchday.getLabel());
		return number.find() ? Integer.parseInt(number.group(1)) : 1;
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
		var ofPhase = matchdays.findByPhaseIdOrderBySortIndexAsc(matchday.getPhase().getId());
		var holders = ofPhase.stream()
				.filter(day -> day.getLabel().strip().equalsIgnoreCase(label)).toList();
		if (!holders.stream().allMatch(day -> day.getMatches().isEmpty() && !races.existsByMatchdayId(day.getId()))) return;
		holders.forEach(day -> day.setLabel(previous));
		matchday.setLabel(label);
		boolean automaticOrder = matchday.getSortIndex() > sortIndex(matchup, 1) && matchday.getSortIndex() < sortIndex(matchup, 10);
		if (automaticOrder) matchday.setSortIndex(freeSortIndex(matchup, 1, matchday, ofPhase, remaining));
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

	/**
	 * Names the bracket position when the round has several matchups, because each race is a matchday with its own page. A range of
	 * places counts its matches instead, without byes and empty matchups, and has no number for a single match.
	 */
	private static String pairingLabel(PlayoffMatchup matchup) {
		var round = matchup.getRound();
		if (isRange(round, round.getLabel())) {
			var field = PlayoffField.of(round.getPlayoff());
			var matches = round.getMatchups().stream().filter(field::holdsMatch).map(PlayoffMatchup::getId).toList();
			return round.getLabel() + (matches.size() > 1 && matches.contains(matchup.getId()) ? " - Match " + (matches.indexOf(matchup.getId()) + 1) : "");
		}
		String position = round.getMatchups().size() > 1 ? " " + (matchup.getBracketPosition() + 1) : "";
		return round.getLabel() + position;
	}
}
