package org.ctc.domain.service;

import java.util.Comparator;
import java.util.List;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.PlayoffRound;

/**
 * Which matchups of a bracket teams can still reach. The field is known once every matchup of the first round has both teams or is
 * decided, a bye included; until then every round counts as full, because an open slot may still get its team.
 */
public final class PlayoffField {

	private final List<PlayoffRound> rounds;
	private final List<PlayoffMatchup> matchups;
	private final int firstIndex;
	private final int bestPlace;
	private final boolean known;

	private PlayoffField(List<PlayoffRound> rounds) {
		this.rounds = rounds;
		matchups = rounds.stream().flatMap(round -> round.getMatchups().stream()).toList();
		var first = rounds.stream().min(Comparator.comparingInt(PlayoffRound::getRoundIndex));
		firstIndex = first.map(PlayoffRound::getRoundIndex).orElse(0);
		bestPlace = first.map(PlayoffRound::getBestPlace).orElse(1);
		known = first.isPresent() && first.get().getMatchups().stream().allMatch(matchup -> matchup.isReady() || matchup.isSettled());
	}

	public static PlayoffField of(Playoff playoff) {
		return of(playoff.getRounds());
	}

	static PlayoffField of(List<PlayoffRound> rounds) {
		return new PlayoffField(rounds);
	}

	/**
	 * Whether the round has a match or leads to one. A round that only passes teams on stays, because its byes are declared by hand,
	 * and so does every round on the way to the best place.
	 */
	boolean isUsed(PlayoffRound round) {
		return round.getBestPlace() == bestPlace || round.getMatchups().stream().anyMatch(this::leadsToMatch) || hasRaces(round);
	}

	/** Whether the round has a match; races added before the teams changed count as one. */
	public boolean holdsMatch(PlayoffRound round) {
		return round.getMatchups().stream().anyMatch(this::holdsMatch) || hasRaces(round);
	}

	private static boolean hasRaces(PlayoffRound round) {
		return round.getMatchups().stream().anyMatch(matchup -> !matchup.getRaces().isEmpty());
	}

	/** Whether two teams meet here or still can. */
	boolean holdsMatch(PlayoffMatchup matchup) {
		return !known || teamExpected(matchup, true) && teamExpected(matchup, false);
	}

	/** The lowest place the round plays for. */
	int lastPlace(PlayoffRound round) {
		int slots = round.getMatchups().size() * 2;
		int teams = known ? (int) round.getMatchups().stream()
				.mapToLong(matchup -> (teamExpected(matchup, true) ? 1 : 0) + (teamExpected(matchup, false) ? 1 : 0)).sum() : slots;
		return round.getBestPlace() + (teams < 2 ? slots : teams) - 1;
	}

	/** The best place left for the teams of the round: beaten teams follow those that can win, and an empty matchup has no winner. */
	int bestPlace(PlayoffRound round) {
		if (!known) return round.getBestPlace();
		for (var earlier : rounds) {
			for (var feeder : earlier.getMatchups()) {
				if (belongsTo(feeder.getNextMatchup(), round)) return bestPlace(earlier);
				if (belongsTo(feeder.getLoserNextMatchup(), round)) return placeAfterLosing(earlier);
			}
		}
		return round.getBestPlace();
	}

	/** The best place left for a team beaten in the round. */
	int placeAfterLosing(PlayoffRound round) {
		long winners = round.getMatchups().stream().filter(matchup -> !known || teamExpected(matchup, true) || teamExpected(matchup, false)).count();
		return bestPlace(round) + (int) winners;
	}

	/** Matchups in unused rounds whose only team has its place, although the byes there were never declared. */
	List<PlayoffMatchup> settledWithoutMatch() {
		return rounds.stream().filter(round -> !isUsed(round)).flatMap(round -> round.getMatchups().stream())
				.filter(matchup -> !matchup.isSettled() && (matchup.getTeam1() == null) != (matchup.getTeam2() == null)).toList();
	}

	/** Whether the slot holds a team or an earlier matchup can still send one; a bye beats nobody. */
	boolean slotExpected(PlayoffMatchup matchup, boolean firstSlot) {
		if (matchup.getSlot(firstSlot) != null) {
			return true;
		}
		for (var feeder : matchups) {
			boolean sendsLoser = same(feeder.getLoserNextMatchup(), matchup);
			if (feeder.feedsFirstSlot() != firstSlot || feeder.isComplete()
					|| !sendsLoser && !same(feeder.getNextMatchup(), matchup)) continue;
			boolean first = teamExpected(feeder, true);
			boolean second = teamExpected(feeder, false);
			if (sendsLoser ? first && second : first || second) return true;
		}
		return false;
	}

	private boolean teamExpected(PlayoffMatchup matchup, boolean firstSlot) {
		return matchup.getRound().getRoundIndex() == firstIndex && !matchup.isSettled() || slotExpected(matchup, firstSlot);
	}

	private boolean leadsToMatch(PlayoffMatchup matchup) {
		return matchup != null && (holdsMatch(matchup) || leadsToMatch(matchup.getNextMatchup()) || leadsToMatch(matchup.getLoserNextMatchup()));
	}

	private static boolean belongsTo(PlayoffMatchup matchup, PlayoffRound round) {
		return matchup != null && round.getMatchups().stream().anyMatch(own -> same(own, matchup));
	}

	private static boolean same(PlayoffMatchup first, PlayoffMatchup second) {
		return first != null && first.getId().equals(second.getId());
	}
}
