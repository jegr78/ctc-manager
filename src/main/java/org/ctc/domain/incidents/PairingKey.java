package org.ctc.domain.incidents;

import java.util.UUID;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Team;

/** The match, or playoff matchup, that a race belongs to, with a name that does not depend on the sides of one race. */
public record PairingKey(UUID id, String name) {

	public static PairingKey of(Race race) {
		var matchup = race.getPlayoffMatchup();
		if (matchup != null) return new PairingKey(matchup.getId(), name(matchup.getTeam1()) + " vs " + name(matchup.getTeam2()));
		var match = race.getMatch();
		if (match != null) return new PairingKey(match.getId(), name(match.getHomeTeam()) + " vs " + name(match.getAwayTeam()));
		return new PairingKey(race.getId(), name(race.getHomeTeam()) + " vs " + name(race.getAwayTeam()));
	}

	private static String name(Team team) {
		return team == null ? "TBD" : team.getShortName();
	}
}
