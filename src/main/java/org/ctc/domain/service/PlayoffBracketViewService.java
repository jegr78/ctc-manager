package org.ctc.domain.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.PlayoffRepository;
import org.ctc.domain.repository.PlayoffSeedRepository;
import org.ctc.domain.repository.RaceRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Service for assembling the playoff bracket view (read-only).
 * Builds PlayoffBracketView from domain data, delegating to ScoringService for
 * point aggregation.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PlayoffBracketViewService {

	private final PlayoffRepository playoffRepository;
	private final RaceRepository raceRepository;
	private final PlayoffSeedRepository playoffSeedRepository;
	private final ScoringService scoringService;

	public PlayoffBracketView getBracketView(UUID playoffId) {
		Playoff playoff = playoffRepository.findById(playoffId)
				.orElseThrow(() -> new EntityNotFoundException("Playoff", playoffId));

		// Fetch all races for this playoff in one query, then group by matchup ID
		List<Race> allRaces = raceRepository.findByPlayoffMatchupRoundPlayoffId(playoffId);
		Map<UUID, List<Race>> racesByMatchup = allRaces.stream()
				.collect(Collectors.groupingBy(r -> r.getPlayoffMatchup().getId()));

		// Load seed numbers for bracket display
		Map<UUID, Integer> seedsByTeamId = playoffSeedRepository.findByPlayoffId(playoffId)
				.stream()
				.collect(Collectors.toMap(s -> s.getTeam().getId(), PlayoffSeed::getSeed));

		List<RoundView> roundViews = new ArrayList<>();
		for (PlayoffRound round : playoff.getRounds()) {
			List<MatchupView> matchupViews = new ArrayList<>();
			for (PlayoffMatchup matchup : round.getMatchups()) {
				List<Race> legs = TieBreakRule.ordered(racesByMatchup.getOrDefault(matchup.getId(), List.of()));
				matchupViews.add(buildMatchupView(matchup, legs, seedsByTeamId));
			}
			roundViews.add(new RoundView(round.getLabel(), round.getRoundIndex(), matchupViews, round.getBestPlace(), anchor(round)));
		}

		return new PlayoffBracketView(playoff.getId(), playoff.getName(), roundViews);
	}

	/** The ID of a round on the public playoff page, which shows every bracket of the season. */
	public static String anchor(PlayoffRound round) {
		boolean placement = round.getPlayoff().getPhase().getPhaseType() == PhaseType.PLACEMENT;
		return (placement ? "placement-round-" : "round-") + round.getRoundIndex();
	}

	private MatchupView buildMatchupView(PlayoffMatchup matchup, List<Race> legs,
	                                     Map<UUID, Integer> seedsByTeamId) {
		UUID team1Id = matchup.getTeam1() != null ? matchup.getTeam1().getId() : null;
		UUID team2Id = matchup.getTeam2() != null ? matchup.getTeam2().getId() : null;

		int team1Aggregate = 0;
		int team2Aggregate = 0;
		List<LegView> legViews = new ArrayList<>();

		for (int i = 0; i < legs.size(); i++) {
			Race leg = legs.get(i);
			int homeTotal = 0;
			int awayTotal = 0;

			if (matchup.getWalkoverTeam() == null && !leg.getResults().isEmpty() && team1Id != null) {
				int[] totals = scoringService.calculateTeamTotals(leg.getResults(), leg.getId(), team1Id);
				homeTotal = totals[0];
				awayTotal = totals[1];
				team1Aggregate += homeTotal;
				team2Aggregate += awayTotal;
			}

			legViews.add(new LegView(leg.getId(), RaceNumbering.isNumbered(matchup) ? String.valueOf(i + 1) : "Result", homeTotal, awayTotal, matchup.getWalkoverTeam() == null && !leg.getResults().isEmpty()));
		}

        if (matchup.getWalkoverTeam() != null) {
            team1Aggregate = matchup.getOfficialHomeScore(); team2Aggregate = matchup.getOfficialAwayScore();
        }

		// Boolean fields instead of string comparison in templates
		boolean team1IsWinner = matchup.getWinner() != null && matchup.getWinner().getId().equals(team1Id);
		boolean team2IsWinner = matchup.getWinner() != null && !team1IsWinner && matchup.isComplete();

		Integer team1Seed = team1Id != null ? seedsByTeamId.get(team1Id) : null;
		Integer team2Seed = team2Id != null ? seedsByTeamId.get(team2Id) : null;

		return new MatchupView(
				matchup.getId(),
				matchup.getBracketPosition(),
				team1Id,
				team2Id,
				matchup.getTeam1() != null ? matchup.getTeam1().getShortName() : null,
				matchup.getTeam2() != null ? matchup.getTeam2().getShortName() : null,
				matchup.getTeam1() != null ? matchup.getTeam1().getLogoUrl() : null,
				matchup.getTeam2() != null ? matchup.getTeam2().getLogoUrl() : null,
				team1Seed,
				team2Seed,
				team1Aggregate,
				team2Aggregate,
				team1IsWinner,
				team2IsWinner,
				matchup.isComplete(),
				legViews,
                matchup.getWalkoverTeam() == null ? null : matchup.getWalkoverTeam().getId(),
				matchup.isNotPlayed()
		);
	}

	public record PlayoffBracketView(UUID playoffId, String name, List<RoundView> rounds) {

		/** The rounds on the way to the best place, then one section for each group of beaten teams that plays on. */
		public List<SectionView> sections() {
			if (rounds.isEmpty()) return List.of();
			int bestPlace = rounds.getFirst().bestPlace();
			var main = rounds.stream().filter(round -> round.bestPlace() == bestPlace).toList();
			var sections = new ArrayList<SectionView>();
			sections.add(new SectionView(null, main));
			for (var round : main.reversed()) {
				int first = bestPlace + round.matchups().size();
				int last = first + round.matchups().size() - 1;
				var played = rounds.stream().filter(candidate -> round.matchups().size() > 1
						&& candidate.bestPlace() >= first && candidate.bestPlace() <= last).toList();
				if (!played.isEmpty()) sections.add(new SectionView("Places %d-%d".formatted(first, last), played));
			}
			return sections;
		}

		/** Whether the bracket plays for more than the title. */
		public boolean playsForPlaces() {
			return !rounds.isEmpty() && (rounds.getFirst().bestPlace() > 1 || sections().size() > 1);
		}

		/** The places settled so far; the teams of a match that was not played share its better place. */
		public List<PlaceView> places() {
			var places = new ArrayList<PlaceView>();
			for (var round : rounds) {
				if (round.matchups().size() != 1) continue;
				var match = round.matchups().getFirst();
				if (match.notPlayed()) {
					places.add(new PlaceView(round.bestPlace(), match.team1Id(), match.team1ShortName()));
					places.add(new PlaceView(round.bestPlace(), match.team2Id(), match.team2ShortName()));
				}
				if (!match.complete()) continue;
				var first = new PlaceView(round.bestPlace(), match.team1Id(), match.team1ShortName());
				var second = new PlaceView(round.bestPlace(), match.team2Id(), match.team2ShortName());
				var winner = match.team1IsWinner() ? first : second;
				var loser = match.team1IsWinner() ? second : first;
				places.add(winner);
				if (loser.teamId() != null) places.add(new PlaceView(round.bestPlace() + 1, loser.teamId(), loser.teamShortName()));
			}
			places.sort(Comparator.comparingInt(PlaceView::place));
			return places;
		}
	}

	/** Rounds shown side by side; the title is null for the way to the best place. */
	public record SectionView(String title, List<RoundView> rounds) {
	}

	public record PlaceView(int place, UUID teamId, String teamShortName) {
	}

	public record RoundView(String label, int roundIndex, List<MatchupView> matchups, int bestPlace, String anchor) {
		public RoundView(String label, int roundIndex, List<MatchupView> matchups) {
			this(label, roundIndex, matchups, 1, "round-" + roundIndex);
		}
	}

	public record MatchupView(UUID matchupId, int bracketPosition, UUID team1Id, UUID team2Id, String team1ShortName,
	                          String team2ShortName, String team1LogoUrl, String team2LogoUrl, Integer team1Seed,
	                          Integer team2Seed, int team1AggregatePoints, int team2AggregatePoints,
	                          boolean team1IsWinner, boolean team2IsWinner, boolean complete, List<LegView> legs, UUID forfeitingTeamId,
	                          boolean notPlayed) {
        public MatchupView(UUID matchupId, int bracketPosition, UUID team1Id, UUID team2Id, String team1ShortName,
                          String team2ShortName, String team1LogoUrl, String team2LogoUrl, Integer team1Seed,
                          Integer team2Seed, int team1AggregatePoints, int team2AggregatePoints,
                          boolean team1IsWinner, boolean team2IsWinner, boolean complete, List<LegView> legs) {
            this(matchupId, bracketPosition, team1Id, team2Id, team1ShortName, team2ShortName, team1LogoUrl, team2LogoUrl,
                    team1Seed, team2Seed, team1AggregatePoints, team2AggregatePoints, team1IsWinner, team2IsWinner, complete, legs, null, false);
        }
        /** The style class of a team's row: "winner", "beaten" or nothing. */
        public String team1Outcome() { return outcome(team1IsWinner, team2IsWinner); }
        public String team2Outcome() { return outcome(team2IsWinner, team1IsWinner); }
        private static String outcome(boolean won, boolean lost) { return won ? "winner" : lost ? "beaten" : ""; }
        public String status() { return notPlayed ? "Not played" : complete ? "Complete" : "Pending"; }
        public boolean isWalkover() { return forfeitingTeamId != null; }
        public boolean isScored() { return isWalkover() || legs.stream().anyMatch(LegView::hasResults); }
        public boolean isTeam1Forfeit() { return forfeitingTeamId != null && forfeitingTeamId.equals(team1Id); }
        public boolean isTeam2Forfeit() { return forfeitingTeamId != null && forfeitingTeamId.equals(team2Id); }
	}

	/** {@code label} is the race number, or "Result" for the only race of the matchup. */
	public record LegView(UUID raceId, String label, int team1Total, int team2Total, boolean hasResults) {
	}
}
