package org.ctc.domain.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.PlayoffRound;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;

/** The places teams took in the brackets of a season, read from winners and open slots, without race scores. */
public final class PlayoffPlaces {

	private PlayoffPlaces() {
	}

	public record Place(int place, Team team) {
	}

	/** The places settled so far, best first; the teams of a match that was not played share its better place. */
	public static List<Place> decided(Playoff playoff) {
		var places = new ArrayList<Place>(withoutMatch(playoff.getRounds()));
		for (var round : playoff.getRounds()) {
			if (round.getMatchups().size() != 1) continue;
			var match = round.getMatchups().getFirst();
			if (match.isNotPlayed()) {
				add(places, round.getBestPlace(), match.getTeam1());
				add(places, round.getBestPlace(), match.getTeam2());
			}
			if (!match.isComplete()) continue;
			boolean firstWon = match.getTeam1() != null && match.getTeam1().getId().equals(match.getWinner().getId());
			add(places, round.getBestPlace(), firstWon ? match.getTeam1() : match.getTeam2());
			add(places, round.getBestPlace() + 1, firstWon ? match.getTeam2() : match.getTeam1());
		}
		places.sort(Comparator.comparingInt(Place::place));
		return places;
	}

	/** The teams that nobody is left to play against take the best place of their round, without a declared bye. */
	static List<Place> withoutMatch(List<PlayoffRound> rounds) {
		return PlayoffField.of(rounds).settledWithoutMatch().stream()
				.map(matchup -> new Place(matchup.getRound().getBestPlace(), matchup.getTeam1() != null ? matchup.getTeam1() : matchup.getTeam2())).toList();
	}

	/**
	 * The place that counts for each team in its season, by the ID of the active team. Once the title is decided, a
	 * team of the title bracket without a decided place gets the best one left after the last round it lost.
	 */
	public static Map<UUID, Integer> counted(Season season, Collection<Playoff> playoffs) {
		var counted = new HashMap<UUID, Integer>();
		playoffs.forEach(playoff -> decided(playoff)
				.forEach(place -> counted.merge(season.activeTeam(place.team()).getId(), place.place(), Math::min)));
		if (playoffs.stream().noneMatch(PlayoffPlaces::titleDecided)) return counted;
		var contenders = new HashSet<UUID>();
		var beaten = new HashMap<UUID, Integer>();
		for (var playoff : playoffs) {
			for (var round : playoff.getRounds()) {
				for (var match : round.getMatchups()) {
					var loser = match.getLoser();
					if (loser == null) continue;
					UUID team = season.activeTeam(loser).getId();
					if (round.getBestPlace() == 1) contenders.add(team);
					beaten.merge(team, bestPlaceAfterLosing(round), Math::max);
				}
			}
		}
		beaten.keySet().retainAll(contenders);
		beaten.forEach(counted::putIfAbsent);
		return counted;
	}

	private static boolean titleDecided(Playoff playoff) {
		if (playoff.getBestPlace() != 1 || playoff.getRounds().isEmpty()) return false;
		var last = playoff.getMainRounds().getLast();
		return last.getMatchups().size() == 1 && last.getMatchups().getFirst().isComplete();
	}

	/** Every winner of the round ends ahead of its losers. */
	private static int bestPlaceAfterLosing(PlayoffRound round) {
		return round.getBestPlace() + round.getMatchups().size();
	}

	private static void add(List<Place> places, int place, Team team) {
		if (team != null) places.add(new Place(place, team));
	}
}
