package org.ctc.domain.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Team;

/** Who is at home in each race of a playoff matchup: team 1 in the odd races, team 2 in the even ones. */
public final class PlayoffHomeSides {

	private static final Comparator<Leg> PLANNED = Comparator.comparingInt(Leg::sortIndex)
			.thenComparing(leg -> leg.race().getId(), Comparator.nullsLast(Comparator.<UUID>naturalOrder()));
	private static final Comparator<Leg> BY_START = Comparator
			.comparing(Leg::start, Comparator.nullsLast(Comparator.<Instant>naturalOrder())).thenComparing(PLANNED);

	private PlayoffHomeSides() {
	}

	/** A race with its start and matchday order; a {@code fixed} one keeps the teams it has. */
	public record Leg(Race race, Instant start, int sortIndex, boolean fixed) {
		public static Leg of(Race race, boolean fixed) {
			return new Leg(race, race.getDateTime(), race.getMatchday().getSortIndex(), fixed);
		}
	}

	public record Side(Race race, Team home, Team away, boolean fixed) {
		public boolean movesHome() {
			return !same(race.getHomeTeam(), home);
		}

		/** A fixed race stays with its own teams, whatever the order asks for. */
		private Side kept() {
			return fixed ? new Side(race, race.getHomeTeam(), race.getAwayTeam(), true) : this;
		}

		public void apply() {
			if (!fixed) race.seatPlayoffTeams(home != null && same(home, race.getPlayoffMatchup().getTeam2()));
		}
	}

	/** The order of the race numbers; while only some races have a start time, the planned order counts. */
	public static List<Leg> ordered(List<Leg> legs) {
		boolean partlyDated = legs.stream().anyMatch(leg -> leg.start() == null) && legs.stream().anyMatch(leg -> leg.start() != null);
		return legs.stream().sorted(partlyDated ? PLANNED : BY_START).toList();
	}

	/**
	 * Starts with team 2 only where fixed races ask for it, so that both teams are still at home in turn. While a team is
	 * unknown, every race names the teams in the order of the matchup.
	 */
	public static List<Side> plan(Team team1, Team team2, List<Leg> legs) {
		var ordered = ordered(legs);
		boolean ready = team1 != null && team2 != null;
		var sides = alternate(team1, team2, ordered, ready, false);
		if (ready && !keepsFixed(sides)) {
			var turned = alternate(team1, team2, ordered, true, true);
			if (keepsFixed(turned)) sides = turned;
		}
		return sides.stream().map(Side::kept).toList();
	}

	private static List<Side> alternate(Team team1, Team team2, List<Leg> ordered, boolean ready, boolean team2First) {
		var sides = new ArrayList<Side>();
		for (int i = 0; i < ordered.size(); i++) {
			boolean reversed = ready && (i % 2 != 0) != team2First;
			sides.add(new Side(ordered.get(i).race(), reversed ? team2 : team1, reversed ? team1 : team2, ordered.get(i).fixed()));
		}
		return sides;
	}

	private static boolean keepsFixed(List<Side> sides) {
		return sides.stream().noneMatch(side -> side.fixed() && side.movesHome());
	}

	private static boolean same(Team first, Team second) {
		return Objects.equals(first == null ? null : first.getId(), second == null ? null : second.getId());
	}
}
