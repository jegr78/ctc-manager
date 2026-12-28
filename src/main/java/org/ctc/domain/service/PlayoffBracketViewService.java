package org.ctc.domain.service;

import java.util.ArrayList;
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

	/** Names the only race of a matchup in the bracket. */
	public static final String ONLY_RACE = "Result";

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
		var seedsByTeamId = BracketSeeds.numbers(playoff.getSeason(), playoffSeedRepository.findByPlayoffId(playoffId));

		var field = PlayoffField.of(playoff);
		List<RoundView> roundViews = new ArrayList<>();
		for (PlayoffRound round : playoff.getRounds()) {
			if (!field.isUsed(round)) continue;
			List<MatchupView> matchupViews = new ArrayList<>();
			for (PlayoffMatchup matchup : round.getMatchups()) {
				List<Race> legs = TieBreakRule.ordered(racesByMatchup.getOrDefault(matchup.getId(), List.of()));
				matchupViews.add(buildMatchupView(matchup, legs, seedsByTeamId));
			}
			roundViews.add(new RoundView(round.getLabel(), round.getRoundIndex(), matchupViews, round.getBestPlace(), anchor(round),
					field.lastPlace(round), field.holdsMatch(round)));
		}

		return new PlayoffBracketView(playoff.getId(), playoff.getName(), roundViews, PlayoffPlaces.decided(playoff).stream()
				.map(place -> new PlaceView(place.place(), place.team().getId(), place.team().getShortName())).toList());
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

			legViews.add(new LegView(leg.getId(), RaceNumbering.isNumbered(matchup) ? RaceNumbering.name(i + 1) : ONLY_RACE, homeTotal, awayTotal, matchup.getWalkoverTeam() == null && !leg.getResults().isEmpty()));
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
				matchup.isNotPlayed(),
				matchup.isBye()
		);
	}

	/** {@code rounds} are those that have a match or lead to one; {@code places} are the settled ones of {@link PlayoffPlaces#decided}. */
	public record PlayoffBracketView(UUID playoffId, String name, List<RoundView> rounds, List<PlaceView> places) {

		/** The bracket without the rounds in which every team has a bye. */
		public PlayoffBracketView withMatchesOnly() {
			return new PlayoffBracketView(playoffId, name, rounds.stream().filter(RoundView::holdsMatch).toList(), places);
		}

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
				if (!played.isEmpty()) {
					int lastPlayed = played.stream().mapToInt(RoundView::lastPlace).max().orElseThrow();
					sections.add(new SectionView(PlayoffRaceNames.range(first, lastPlayed), played));
				}
			}
			return sections;
		}

		/** Whether the bracket plays for more than the title. */
		public boolean playsForPlaces() {
			return !rounds.isEmpty() && (rounds.getFirst().bestPlace() > 1 || sections().size() > 1 || places.stream().anyMatch(place -> place.place() > 2));
		}
	}

	/** Rounds shown side by side; the title is null for the way to the best place. */
	public record SectionView(String title, List<RoundView> rounds) {
	}

	public record PlaceView(int place, UUID teamId, String teamShortName) {
	}

	/** {@code holdsMatch} is false for a round in which every team has a bye. */
	public record RoundView(String label, int roundIndex, List<MatchupView> matchups, int bestPlace, String anchor, int lastPlace,
	                        boolean holdsMatch) {
		public RoundView(String label, int roundIndex, List<MatchupView> matchups) {
			this(label, roundIndex, matchups, 1, "round-" + roundIndex, matchups.size() * 2, true);
		}

		/** Tells a round of byes from the next one, which can play for the same places. */
		public String adminLabel() {
			return holdsMatch ? label : label + " (byes only)";
		}
	}

	public record MatchupView(UUID matchupId, int bracketPosition, UUID team1Id, UUID team2Id, String team1ShortName,
	                          String team2ShortName, String team1LogoUrl, String team2LogoUrl, Integer team1Seed,
	                          Integer team2Seed, int team1AggregatePoints, int team2AggregatePoints,
	                          boolean team1IsWinner, boolean team2IsWinner, boolean complete, List<LegView> legs, UUID forfeitingTeamId,
	                          boolean notPlayed, boolean bye) {
        public MatchupView(UUID matchupId, int bracketPosition, UUID team1Id, UUID team2Id, String team1ShortName,
                          String team2ShortName, String team1LogoUrl, String team2LogoUrl, Integer team1Seed,
                          Integer team2Seed, int team1AggregatePoints, int team2AggregatePoints,
                          boolean team1IsWinner, boolean team2IsWinner, boolean complete, List<LegView> legs) {
            this(matchupId, bracketPosition, team1Id, team2Id, team1ShortName, team2ShortName, team1LogoUrl, team2LogoUrl,
                    team1Seed, team2Seed, team1AggregatePoints, team2AggregatePoints, team1IsWinner, team2IsWinner, complete, legs, null, false, false);
        }
        /** The style class of a team's row: "winner", "beaten" or nothing. */
        public String team1Outcome() { return outcome(team1IsWinner, team2IsWinner); }
        public String team2Outcome() { return outcome(team2IsWinner, team1IsWinner); }
        private static String outcome(boolean won, boolean lost) { return won ? "winner" : lost ? "beaten" : ""; }
        public String status() { return notPlayed ? "Not played" : bye ? "Bye" : isWalkover() ? "Walkover" : complete ? "Complete" : "Pending"; }
        public String team1Name() { return name(team1ShortName); }
        public String team2Name() { return name(team2ShortName); }
        public String pairing() { return team1Name() + " vs " + team2Name(); }
        private String name(String team) { return team != null ? team : bye ? "Bye" : "TBD"; }
        public boolean isWalkover() { return forfeitingTeamId != null; }
        public boolean isScored() { return isWalkover() || legs.stream().anyMatch(LegView::hasResults); }
        public boolean isTeam1Forfeit() { return forfeitingTeamId != null && forfeitingTeamId.equals(team1Id); }
        public boolean isTeam2Forfeit() { return forfeitingTeamId != null && forfeitingTeamId.equals(team2Id); }
	}

	/** {@code label} is "Race 2", or "Result" for the only race of the matchup. */
	public record LegView(UUID raceId, String label, int team1Total, int team2Total, boolean hasResults) {
	}
}
