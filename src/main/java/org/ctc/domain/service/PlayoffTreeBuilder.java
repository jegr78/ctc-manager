package org.ctc.domain.service;

import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.MainTeamRule;
import org.ctc.domain.model.PlacementMatches;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.PlayoffRound;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.PlayoffRoundRepository;
import org.ctc.domain.stats.StatsFormat;
import org.springframework.stereotype.Component;

/**
 * Creates the rounds of a bracket. A round of m matchups starting at place p plays for the places p to p + 2m - 1:
 * its winners meet in a round for p, its losers in a round for p + m.
 */
@Component
@RequiredArgsConstructor
class PlayoffTreeBuilder {

	private final PlayoffRoundRepository rounds;
	private final PlayoffMatchupRepository matchups;

	void build(Playoff playoff, int numberOfTeams, int bestPlace, PlacementMatches placement, int legs) {
		winnerPath(createRound(playoff, bestPlace, numberOfTeams / 2, legs));
		addPlacementRounds(playoff, placement);
	}

	/** Adds the missing placement rounds and seats the losers of decided matchups; returns the number of new rounds. */
	int addPlacementRounds(Playoff playoff, PlacementMatches placement) {
		int before = playoff.getRounds().size();
		if (placement != PlacementMatches.NONE) {
			for (var round : playoff.getMainRounds().reversed()) {
				boolean wanted = placement == PlacementMatches.ALL || round.getMatchups().size() == 2;
				if (wanted && round.getMatchups().stream().allMatch(matchup -> matchup.getLoserNextMatchup() == null)) {
					addLoserTree(round);
				}
			}
		}
		return playoff.getRounds().size() - before;
	}

	static String label(int bestPlace, int matchupCount) {
		if (bestPlace == 1) {
			return switch (matchupCount) {
				case 1 -> "Final";
				case 2 -> "Semifinal";
				default -> "Quarterfinal";
			};
		}
		return matchupCount == 1 ? StatsFormat.ordinal(bestPlace) + " Place Match"
				: PlayoffRaceNames.range(bestPlace, Math.addExact(bestPlace, Math.multiplyExact(2, matchupCount)) - 1);
	}

	private void addLoserTree(PlayoffRound round) {
		int count = round.getMatchups().size();
		if (count < 2) {
			return;
		}
		var losers = createRound(round.getPlayoff(), round.getBestPlace() + count, count / 2, round.getBestOfLegs());
		for (var matchup : round.getMatchups()) {
			var next = losers.getMatchups().get(matchup.getBracketPosition() / 2);
			matchup.setLoserNextMatchup(next);
			if (matchup.getLoser() != null) {
				next.setSlot(matchup.feedsFirstSlot(), matchup.getLoser());
				var rejection = MainTeamRule.pairingRejection(round.getPlayoff().getSeason(), next.getTeam1(), next.getTeam2());
				if (rejection != null) throw new BusinessRuleException(rejection);
				matchups.save(next);
			}
			matchups.save(matchup);
		}
		winnerPath(losers).reversed().forEach(this::addLoserTree);
	}

	private List<PlayoffRound> winnerPath(PlayoffRound first) {
		var path = new ArrayList<PlayoffRound>();
		path.add(first);
		for (var round = first; round.getMatchups().size() > 1; round = path.getLast()) {
			var next = createRound(round.getPlayoff(), round.getBestPlace(), round.getMatchups().size() / 2, round.getBestOfLegs());
			for (var matchup : round.getMatchups()) {
				matchup.setNextMatchup(next.getMatchups().get(matchup.getBracketPosition() / 2));
				matchups.save(matchup);
			}
			path.add(next);
		}
		return path;
	}

	private PlayoffRound createRound(Playoff playoff, int bestPlace, int matchupCount, int legs) {
		int index = playoff.getRounds().stream().mapToInt(PlayoffRound::getRoundIndex).max().orElse(-1) + 1;
		var round = new PlayoffRound(playoff, label(bestPlace, matchupCount), index);
		round.setBestPlace(bestPlace);
		round.setBestOfLegs(legs);
		round = rounds.save(round);
		playoff.getRounds().add(round);
		for (int position = 0; position < matchupCount; position++) {
			round.getMatchups().add(matchups.save(new PlayoffMatchup(round, position)));
		}
		return round;
	}
}
