package org.ctc.domain.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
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
		var field = PlayoffField.of(playoff);
		for (var round : playoff.getRounds()) {
			if (round.getMatchups().size() != 1) continue;
			var match = round.getMatchups().getFirst();
			int best = field.bestPlace(round);
			if (match.isNotPlayed()) {
				add(places, best, match.getTeam1());
				add(places, best, match.getTeam2());
			}
			if (!match.isComplete()) continue;
			boolean firstWon = match.getTeam1() != null && match.getTeam1().getId().equals(match.getWinner().getId());
			add(places, best, firstWon ? match.getTeam1() : match.getTeam2());
			add(places, best + 1, firstWon ? match.getTeam2() : match.getTeam1());
		}
		places.sort(Comparator.comparingInt(Place::place));
		return places;
	}

	/** The teams that nobody is left to play against take the best place of their round, without a declared bye. */
	static List<Place> withoutMatch(List<PlayoffRound> rounds) {
		var field = PlayoffField.of(rounds);
		return field.settledWithoutMatch().stream()
				.map(matchup -> new Place(field.bestPlace(matchup.getRound()), matchup.getTeam1() != null ? matchup.getTeam1() : matchup.getTeam2())).toList();
	}

	/**
	 * The place that counts for each team in its season, by the ID of the active team. Once the title is decided, a
	 * team of the title bracket without a decided place gets the best one left after the last round it lost. Then the
	 * other bracket teams without a decided place take the free ones, and the teams outside every bracket follow, both by
	 * {@code regularRanks}, the rank in the group or in the only table. Teams with the same rank share a place.
	 */
	public static Map<UUID, Integer> counted(Season season, Collection<Playoff> playoffs, Map<UUID, Integer> regularRanks) {
		var counted = new HashMap<UUID, Integer>();
		playoffs.forEach(playoff -> decided(playoff)
				.forEach(place -> counted.merge(season.activeTeam(place.team()).getId(), place.place(), Math::min)));
		if (!titleDecided(playoffs)) return counted;
		var contenders = new HashSet<UUID>();
		var beaten = new HashMap<UUID, Integer>();
		for (var playoff : playoffs) {
			var field = PlayoffField.of(playoff);
			for (var round : playoff.getRounds()) {
				for (var match : round.getMatchups()) {
					var loser = match.getLoser();
					if (loser == null) continue;
					UUID team = season.activeTeam(loser).getId();
					if (round.getBestPlace() == 1) contenders.add(team);
					beaten.merge(team, field.placeAfterLosing(round), Math::max);
				}
			}
		}
		beaten.keySet().retainAll(contenders);
		beaten.forEach(counted::putIfAbsent);
		addBehindTitle(counted, season, playoffs, regularRanks);
		return counted;
	}

	static boolean titleDecided(Collection<Playoff> playoffs) {
		return playoffs.stream().anyMatch(playoff -> champion(playoff.getRounds()).isPresent());
	}

	private static void addBehindTitle(Map<UUID, Integer> counted, Season season, Collection<Playoff> playoffs, Map<UUID, Integer> regularRanks) {
		var title = teams(season, playoffs.stream().filter(playoff -> champion(playoff.getRounds()).isPresent()));
		var inBracket = teams(season, playoffs.stream());
		var taken = new HashSet<Integer>();
		IntStream.rangeClosed(1, title.size()).forEach(taken::add);
		counted.entrySet().stream().filter(entry -> !title.contains(entry.getKey())).map(Map.Entry::getValue).sorted()
				.forEach(place -> take(taken, place));
		var open = new HashMap<>(regularRanks);
		open.keySet().retainAll(inBracket);
		open.keySet().removeAll(title);
		open.keySet().removeAll(counted.keySet());
		counted.putAll(byRank(open, taken));
		var outside = new HashMap<>(regularRanks);
		outside.keySet().removeAll(inBracket);
		counted.putAll(byRank(outside, IntStream.rangeClosed(1, inBracket.size()).boxed().collect(Collectors.toSet())));
	}

	private static Set<UUID> teams(Season season, Stream<Playoff> playoffs) {
		return playoffs.flatMap(playoff -> playoff.getRounds().stream()).flatMap(round -> round.getMatchups().stream())
				.flatMap(match -> Stream.of(match.getTeam1(), match.getTeam2()).filter(Objects::nonNull))
				.map(team -> season.activeTeam(team).getId()).collect(Collectors.toSet());
	}

	/** Takes the place, or the next free one below it, because two teams can share a place. */
	private static void take(Set<Integer> taken, int place) {
		while (!taken.add(place)) place++;
	}

	/** Gives the teams the free places in the order of their ranks. */
	private static Map<UUID, Integer> byRank(Map<UUID, Integer> ranks, Set<Integer> taken) {
		var free = IntStream.iterate(1, place -> place + 1).filter(place -> !taken.contains(place)).limit(ranks.size()).toArray();
		var places = new HashMap<UUID, Integer>();
		ranks.forEach((team, rank) -> places.put(team, free[(int) ranks.values().stream().filter(other -> other < rank).count()]));
		return places;
	}

	/** The winner of the final; empty while it is open and in a bracket that does not play for the title. */
	static Optional<Team> champion(List<PlayoffRound> rounds) {
		return rounds.stream().filter(round -> round.getBestPlace() == 1).max(Comparator.comparingInt(PlayoffRound::getRoundIndex))
				.filter(last -> last.getMatchups().size() == 1).map(last -> last.getMatchups().getFirst().getWinner());
	}

	private static void add(List<Place> places, int place, Team team) {
		if (team != null) places.add(new Place(place, team));
	}
}
