package org.ctc.domain.service;

import static org.ctc.util.LogSanitizer.sanitize;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Service for playoff matchup lifecycle management: bracket creation, winner determination,
 * race-to-matchup linkage, and playoff CRUD.
 * Bracket view assembly is delegated to PlayoffBracketViewService.
 * Seeding logic is delegated to PlayoffSeedingService.
 */

@Slf4j
@Service
@RequiredArgsConstructor
public class PlayoffService {

	private static final Set<Integer> TEAM_COUNTS = Set.of(2, 4, 8);
	private static final int MAX_BEST_PLACE = 99;
	private final PlayoffRepository playoffRepository;
	private final MatchupBroadcasts broadcasts;
    private final PickWindowService pickWindows;
	private final PlayoffRoundRepository playoffRoundRepository;
	private final PlayoffMatchupRepository playoffMatchupRepository;
	private final RaceRepository raceRepository;
	private final SeasonRepository seasonRepository;
	private final TeamRepository teamRepository;
	private final MatchdayRepository matchdayRepository;
	private final ScoringService scoringService;
	private final PlayoffBracketViewService playoffBracketViewService;
	private final SeasonPhaseService seasonPhaseService;
	private final PlayoffTreeBuilder treeBuilder;
	private final IncidentMatchContextRepository incidentContexts;
	private final PlayoffSeedRepository playoffSeeds;
	private final PhaseTeamRepository phaseTeams;
	private final PowerRankingRepository powerRankings;
	private final RaceLineupRepository raceLineupRepository;
    private final PlayoffCarSelectionService carSelections;
    private final RacePenaltyLifecycleGuard penaltyGuard;
    private final RaceDisqualificationLifecycleGuard disqualificationGuard;

	static final int MAX_REASON_LENGTH = 500;
	private static final Pattern CONTROL_CHARACTERS = Pattern.compile("\\p{Cntrl}|[\\u2028\\u2029]");

	/**
	 * What a new bracket looks like. {@code bestPlace} is the place its winner takes, {@code legs} the number of legs
	 * of every round; a null {@code sortIndex} uses the default order of the phase type.
	 */
	public record BracketSetup(PhaseType phaseType, String name, int numberOfTeams, int bestPlace,
	                           PlacementMatches placementMatches, int legs, RaceScoring raceScoring,
	                           MatchScoring matchScoring, Integer sortIndex, LocalDate startDate, LocalDate endDate,
	                           Integer eventDurationMinutes, boolean tieBreakRaceWinner) {
	}

	/** Creates a playoff without placement matches; its phase takes the scoring of the REGULAR phase. */
	@Transactional
	public Playoff createPlayoff(UUID seasonId, String name, int numberOfTeams) {
		return createPlayoff(seasonId, name, numberOfTeams, null, null, null, false);
	}

	/**
	 * Creates the bracket of a PLAYOFF or PLACEMENT phase together with the phase. A PLAYOFF phase that has no bracket
	 * yet is reused and keeps its scoring.
	 *
	 * @throws BusinessRuleException when the season already has the phase or its bracket.
	 * @throws IllegalArgumentException when the setup names an unsupported size, place, leg count or phase type.
	 */
	@Transactional
	public Playoff createBracket(UUID seasonId, BracketSetup setup) {
		requireSupported(setup);
		boolean playoffPhase = setup.phaseType() == PhaseType.PLAYOFF;
		if (playoffPhase && playoffRepository.findBySeasonId(seasonId).isPresent()) {
			throw new BusinessRuleException("Season already has a playoff phase");
		}
		Season season = seasonRepository.findById(seasonId)
				.orElseThrow(() -> new EntityNotFoundException("Season", seasonId));

		int sortIndex = setup.sortIndex() != null ? setup.sortIndex() : playoffPhase ? 10 : 20;
		var phase = (playoffPhase ? seasonPhaseService.findByType(seasonId, PhaseType.PLAYOFF) : Optional.<SeasonPhase>empty())
				.orElseGet(() -> seasonPhaseService.create(seasonId, setup.phaseType(), PhaseLayout.BRACKET, sortIndex,
						setup.name(), setup.raceScoring(), setup.matchScoring(), SeasonFormat.LEAGUE,
						/*startDate*/ null, /*endDate*/ null, /*totalRounds*/ null, setup.legs(), /*eventDurationMinutes*/ null));
		seasonPhaseService.applyTieBreakRule(phase, setup.tieBreakRaceWinner());

		var playoff = new Playoff(phase, setup.name());
		playoff.setStartDate(setup.startDate());
		playoff.setEndDate(setup.endDate());
		playoff.setEventDurationMinutes(setup.eventDurationMinutes());
		playoff = playoffRepository.save(playoff);
		treeBuilder.build(playoff, setup.numberOfTeams(), setup.bestPlace(), setup.placementMatches(), setup.legs());

		log.info("Created bracket '{}' for season '{}' with {} teams from place {}, {} rounds, linked to {} phase {}",
				sanitize(setup.name()), sanitize(season.getName()), setup.numberOfTeams(), setup.bestPlace(),
				playoff.getRounds().size(), phase.getPhaseType(), phase.getId());
		return playoff;
	}

	private static void requireSupported(BracketSetup setup) {
		if (!TEAM_COUNTS.contains(setup.numberOfTeams())) {
			throw new IllegalArgumentException("Number of teams must be 2, 4 or 8, got: " + setup.numberOfTeams());
		}
		if (setup.legs() < 1 || setup.legs() > 2) {
			throw new IllegalArgumentException("A bracket is played with 1 or 2 races per match");
		}
		switch (setup.phaseType()) {
			case PLAYOFF -> {
				if (setup.bestPlace() != 1) throw new IllegalArgumentException("A playoff plays for place 1");
			}
			case PLACEMENT -> {
				if (setup.bestPlace() < 2 || setup.bestPlace() > MAX_BEST_PLACE) {
					throw new IllegalArgumentException("The best place of a placement bracket must be between 2 and " + MAX_BEST_PLACE);
				}
			}
			case REGULAR -> throw new IllegalArgumentException("A regular season has no bracket");
		}
	}

	/** The placement matches that can still be added to the bracket. */
	@Transactional(readOnly = true)
	public List<PlacementMatches> missingPlacementMatches(UUID playoffId) {
		return missingPlacementMatches(findPlayoff(playoffId));
	}

	private static List<PlacementMatches> missingPlacementMatches(Playoff playoff) {
		var open = playoff.getMainRounds().stream().filter(round -> round.getMatchups().size() > 1
				&& round.getMatchups().stream().allMatch(matchup -> matchup.getLoserNextMatchup() == null)).toList();
		if (open.isEmpty()) return List.of();
		boolean thirdPlace = open.stream().anyMatch(round -> round.getMatchups().size() == 2);
		return thirdPlace && open.size() > 1 ? List.of(PlacementMatches.ALL, PlacementMatches.THIRD_PLACE)
				: List.of(PlacementMatches.ALL);
	}

	/** Adds missing placement rounds to an existing bracket and seats the beaten teams of decided matchups there. */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public Playoff addPlacementMatches(UUID playoffId, PlacementMatches placementMatches) {
		var playoff = findPlayoff(playoffId);
		carSelections.lock(playoff);
		if (!missingPlacementMatches(playoff).contains(placementMatches)) {
			throw new BusinessRuleException("The bracket already has these placement matches");
		}
		int added = treeBuilder.addPlacementRounds(playoff, placementMatches);
		followNames(playoff);
		log.info("Added {} placement rounds to playoff {}", added, playoffId);
		return playoff;
	}

	/** The size of the bracket, 0 teams while it has no rounds; {@code locked} once a match has results, a decision or an incident report. */
	public record BracketSize(int numberOfTeams, PlacementMatches placementMatches, boolean locked) {
	}

	private BracketSize bracketSize(Playoff playoff) {
		boolean anyPlacement = playoff.getRounds().size() > playoff.getMainRounds().size();
		var placement = !anyPlacement ? PlacementMatches.NONE
				: missingPlacementMatches(playoff).isEmpty() ? PlacementMatches.ALL : PlacementMatches.THIRD_PLACE;
		int numberOfTeams = playoff.getMainRounds().stream().findFirst().map(round -> round.getMatchups().size() * 2).orElse(0);
		return new BracketSize(numberOfTeams, placement, isStarted(playoff));
	}

	private boolean isStarted(Playoff playoff) {
		var matchups = playoffMatchupRepository.findByRoundPlayoffId(playoff.getId());
		return matchups.stream().anyMatch(PlayoffMatchup::isSettled) || seasonPhaseService.hasScoredPairing(playoff.getPhase().getId())
				|| matchups.stream().anyMatch(matchup -> incidentContexts.findByPlayoffMatchupId(matchup.getId()).isPresent());
	}

	/**
	 * Changes the number of teams and the placement matches of a bracket in which nothing was played yet. Another number of
	 * teams builds all rounds again and clears the seeding and the teams of the phase; otherwise rounds that both sizes
	 * have stay. The final power ranking stays in both cases.
	 *
	 * @return false when the bracket already has this size.
	 * @throws BusinessRuleException when the bracket has started or a round to be removed has races.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public boolean resize(UUID playoffId, int numberOfTeams, PlacementMatches placementMatches) {
		var playoff = findPlayoff(playoffId);
		carSelections.lock(playoff);
		if (!TEAM_COUNTS.contains(numberOfTeams)) {
			throw new IllegalArgumentException("Number of teams must be 2, 4 or 8, got: " + numberOfTeams);
		}
		if (isStarted(playoff)) {
			throw new BusinessRuleException("The bracket can no longer change, a match has results, a decision or an incident report");
		}
		var size = bracketSize(playoff);
		boolean rebuild = size.numberOfTeams() != numberOfTeams;
		var placement = distinct(numberOfTeams, placementMatches);
		if (!rebuild && size.placementMatches() == placement) return false;

		int bestPlace = playoff.getBestPlace();
		int legs = playoff.getMainRounds().stream().findFirst().map(PlayoffRound::getBestOfLegs).orElse(1);
		var legsByRound = playoff.getRounds().stream().collect(Collectors.toMap(PlayoffService::roundKey, PlayoffRound::getBestOfLegs));
		var removed = playoff.getRounds().stream().filter(round -> rebuild || !isKept(round, bestPlace, placement)).toList();
		if (removed.stream().flatMap(round -> round.getMatchups().stream())
				.anyMatch(matchup -> !raceRepository.findByPlayoffMatchupId(matchup.getId()).isEmpty())) {
			throw new BusinessRuleException("Delete the races of the rounds that go away first");
		}
		var removedIds = removed.stream().map(PlayoffRound::getId).toList();
		var rankings = powerRankings.findBySeasonId(playoff.getSeason().getId()).stream()
				.filter(ranking -> ranking.getPlayoffRound() != null && removedIds.contains(ranking.getPlayoffRound().getId())).toList();
		rankings.forEach(ranking -> ranking.setPlayoffRound(null));
		powerRankings.saveAllAndFlush(rankings);
		removeRounds(playoff, removed);
		if (rebuild) {
			playoff.getSeeds().clear();
			playoffSeeds.deleteAll(playoffSeeds.findByPlayoffId(playoffId));
			phaseTeams.deleteAll(phaseTeams.findByPhaseId(playoff.getPhase().getId()));
			playoffRepository.saveAndFlush(playoff);
			treeBuilder.build(playoff, numberOfTeams, bestPlace, placement, legs);
			playoff.getRounds().forEach(round -> round.setBestOfLegs(legsByRound.getOrDefault(roundKey(round), legs)));
		} else {
			treeBuilder.addPlacementRounds(playoff, placement);
		}
		rankings.forEach(ranking -> ranking.setPlayoffRound(playoff.getMainRounds().getLast()));
		powerRankings.saveAll(rankings);
		log.info("Resized bracket {} from {} to {} teams with placement matches {}", playoffId, size.numberOfTeams(), numberOfTeams, placement);
		return true;
	}

	/** A final has no beaten teams to place, and the semifinal losers are the only ones among four teams. */
	private static PlacementMatches distinct(int numberOfTeams, PlacementMatches placement) {
		if (numberOfTeams == 2) return PlacementMatches.NONE;
		return numberOfTeams == 4 && placement == PlacementMatches.THIRD_PLACE ? PlacementMatches.ALL : placement;
	}

	private static boolean isKept(PlayoffRound round, int bestPlace, PlacementMatches placement) {
		return round.getBestPlace() == bestPlace || placement == PlacementMatches.ALL
				|| placement == PlacementMatches.THIRD_PLACE && round.getBestPlace() == bestPlace + 2;
	}

	/** Names the same round in brackets of different size. */
	private static String roundKey(PlayoffRound round) {
		return round.getBestPlace() + "/" + round.getMatchups().size();
	}

	private void removeRounds(Playoff playoff, List<PlayoffRound> removed) {
		for (var matchup : playoffMatchupRepository.findByRoundPlayoffId(playoff.getId())) {
			if (matchup.getLoserNextMatchup() != null && removed.contains(matchup.getLoserNextMatchup().getRound())) matchup.setLoserNextMatchup(null);
			if (matchup.getNextMatchup() != null && removed.contains(matchup.getNextMatchup().getRound())) matchup.setNextMatchup(null);
		}
		playoffMatchupRepository.flush();
		playoff.getRounds().removeAll(removed);
		playoffRepository.saveAndFlush(playoff);
	}

	private Playoff findPlayoff(UUID playoffId) {
		return playoffRepository.findById(playoffId).orElseThrow(() -> new EntityNotFoundException("Playoff", playoffId));
	}

	/**
	 * Returns the teams eligible for the playoff, derived from the playoff's canonical
	 * season via {@code playoff.getSeason().getTeams()}.
	 */
	@Transactional(readOnly = true)
	public List<Team> getPlayoffTeams(UUID playoffId) {
		Playoff playoff = playoffRepository.findById(playoffId)
				.orElseThrow(() -> new EntityNotFoundException("Playoff", playoffId));
		Map<UUID, Team> teamMap = new LinkedHashMap<>();
		for (Team team : playoff.getSeason().getTeams()) {
			teamMap.putIfAbsent(team.getId(), team);
		}
		return new ArrayList<>(teamMap.values());
	}

	private Team findTeam(UUID teamId) {
		return teamRepository.findById(teamId)
				.orElseThrow(() -> new EntityNotFoundException("Team", teamId));
	}

	@Transactional
	public void determineWinner(UUID matchupId) {
		PlayoffMatchup matchup = findMatchup(matchupId);
		requireUndecided(matchup);
		if (!matchup.isReady()) {
			throw new IllegalStateException("Matchup is not ready - both teams must be set");
		}

		List<Race> legs = raceRepository.findByPlayoffMatchupId(matchupId);
		if (legs.isEmpty()) {
			throw new IllegalStateException("No races found for matchup");
		}
		if (!allLegsScored(legs)) {
			throw new IllegalStateException("Every scheduled race needs results before the winner is determined");
		}

		int[] totals = totals(matchup, legs);
        if (totals[0] != totals[1]) {
            validateAdvancement(matchup, totals[0] > totals[1] ? matchup.getTeam1() : matchup.getTeam2());
        }
		matchup.setHomeScore(totals[0]);
		matchup.setAwayScore(totals[1]);

		if (totals[0] == totals[1]) {
			var decision = tieBreakDecision(matchup, legs);
			if (decision.isEmpty()) {
				playoffMatchupRepository.save(matchup);
				throw new IllegalStateException(
						"Tie (%d:%d) — Winner must be set manually".formatted(totals[0], totals[1]));
			}
			Team tieBreakWinner = sideTeam(matchup, decision.get().side());
			validateAdvancement(matchup, tieBreakWinner);
			matchup.setDecidedByTieBreak(true);
			decide(matchup, tieBreakWinner, PlayoffRaceNames.tieBreakReason(matchup, legs, decision.get().race()));
			log.info("Matchup {} decided by tie-break for {}", matchupId, tieBreakWinner.getShortName());
			return;
		}

		Team winner = totals[0] > totals[1] ? matchup.getTeam1() : matchup.getTeam2();
		decide(matchup, winner, null);
		log.info("Matchup winner determined: {} ({}:{}) - advancing to next round",
				winner.getShortName(), totals[0], totals[1]);
	}

	/**
	 * Declares {@code winnerTeamId} the winner. A winner who is not the points leader of all scheduled
	 * legs (early completion, tie, adjudication) needs a reason, which is stored with the decision.
	 */
	@Transactional
	public void setWinnerManually(UUID matchupId, UUID winnerTeamId, String reason) {
		PlayoffMatchup matchup = findMatchup(matchupId);
		requireUndecided(matchup);
		Team winner = findTeam(winnerTeamId);

		boolean isTeam1 = matchup.getTeam1() != null && matchup.getTeam1().getId().equals(winnerTeamId);
		boolean isTeam2 = matchup.getTeam2() != null && matchup.getTeam2().getId().equals(winnerTeamId);
		if (!isTeam1 && !isTeam2) {
			throw new IllegalArgumentException("Winner must be one of the matchup participants");
		}

		List<Race> legs = raceRepository.findByPlayoffMatchupId(matchupId);
		int[] totals = totals(matchup, legs);
		boolean scored = !legs.isEmpty() && allLegsScored(legs);
		boolean tieBreakLeader = scored && totals[0] == totals[1] && tieBreakDecision(matchup, legs)
				.map(decision -> decision.side() == (isTeam1 ? TieBreakRule.Side.HOME : TieBreakRule.Side.AWAY)).orElse(false);
		boolean pointsLeader = scored && (isTeam1 ? totals[0] > totals[1] : totals[1] > totals[0]) || tieBreakLeader;
		String decisionReason = normalizedReason(reason);
		if (!pointsLeader && decisionReason == null) {
			throw new IllegalStateException("A winner that is not the points leader of all scheduled races needs a reason");
		}

        validateAdvancement(matchup, winner);
		matchup.setDecidedByTieBreak(tieBreakLeader);
		decide(matchup, winner, decisionReason);
		log.info("Matchup winner set manually: {}", winner.getShortName());
	}

	/**
	 * Reopens a decided matchup for a new decision. Rejected while a later matchup has results or a
	 * winner; otherwise both teams lose their slots in the following matchups and their lineups there are
	 * removed, while results, schedules and the decision history stay.
	 *
	 * @return the matches that lost a team and with it their stream link and streamer
	 */
	@Transactional
	public List<String> reopen(UUID matchupId, String reason) {
		PlayoffMatchup matchup = findMatchup(matchupId);
		String reopenReason = normalizedReason(reason);
		if (reopenReason == null) {
			throw new IllegalStateException("Reopening a matchup needs a reason");
		}
		Team previousWinner = matchup.getWinner();
		if (matchup.isNotPlayed()) {
			appendHistory(matchup, "REOPENED", null, reopenReason);
			matchup.setNotPlayed(false);
			matchup.setDecisionReason(null);
			playoffMatchupRepository.save(matchup);
			log.info("Matchup {} reopened, it was marked as not played", matchupId);
			return List.of();
		}
		if (previousWinner == null) {
			throw new IllegalStateException("The matchup is not decided");
		}
		var withoutBroadcast = new ArrayList<>(reopenUnusedByes(matchup, reopenReason));
		if (laterMatchups(matchup).stream().anyMatch(PlayoffMatchup::isNotPlayed)) {
			throw new IllegalStateException("A later match is marked as not played. Reopen it first");
		}
		if (laterMatchups(matchup).stream().anyMatch(later -> later.getWinner() != null
				|| !allLegsUnscored(raceRepository.findByPlayoffMatchupId(later.getId())))) {
			throw new IllegalStateException("A later matchup already has results or a winner. This needs a bracket correction");
		}

		var revoked = seated(advancements(matchup, previousWinner));
		validateAdvancement(matchup, revoked.stream().map(Advancement::vacated).toList());
		appendHistory(matchup, "REOPENED", previousWinner, reopenReason);
		matchup.setWinner(null);
		matchup.setDecisionReason(null);
		matchup.setDecidedByTieBreak(false);
		matchup.setBye(false);
		matchup.setWalkoverTeam(null);
		playoffMatchupRepository.save(matchup);
		revoked.forEach(advancement -> revoke(advancement).ifPresent(withoutBroadcast::add));
		followNames(matchup.getRound().getPlayoff());
		log.info("Matchup {} reopened, previous winner {}", matchupId, previousWinner.getShortName());
		return withoutBroadcast;
	}

	/** The bracket hides rounds without a match, so their byes open together with the matchup that sent the team, the last one first. */
	private List<String> reopenUnusedByes(PlayoffMatchup matchup, String reason) {
		var field = PlayoffField.of(matchup.getRound().getPlayoff());
		var byes = laterMatchups(matchup).stream().filter(later -> later.isBye() && later.isComplete() && !field.isUsed(later.getRound())).toList();
		return byes.reversed().stream().flatMap(bye -> reopen(bye.getId(), reason).stream()).toList();
	}

	/**
	 * Advances the only team of a matchup without legs on a bye. Rejected while the open slot still
	 * waits for the winner of an earlier matchup.
	 */
	@Transactional
	public void declareBye(UUID matchupId) {
		PlayoffMatchup matchup = findMatchup(matchupId);
		requireUndecided(matchup);
		String rejection = byeRejection(matchup, raceRepository.findByPlayoffMatchupId(matchupId));
		if (rejection != null) {
			throw new IllegalStateException(rejection);
		}
		Team team = matchup.getTeam1() != null ? matchup.getTeam1() : matchup.getTeam2();
        validateAdvancement(matchup, team);
		matchup.setBye(true);
		decide(matchup, team, null, "BYE");
		log.info("Matchup {} decided as a bye for {}", matchupId, team.getShortName());
	}

	/** Decides a matchup without results for the opponent of the team that forfeits it. */
	@Transactional
	public void declareWalkover(UUID matchupId, UUID forfeitingTeamId, String reason) {
		PlayoffMatchup matchup = findMatchup(matchupId);
		requireUndecided(matchup);
        var legs = raceRepository.findByPlayoffMatchupId(matchupId);
        penaltyGuard.requireNoHistory(legs);
        disqualificationGuard.requireNoHistory(legs);
        String rejection = walkoverRejection(matchup, legs);
		if (rejection != null) {
			throw new IllegalStateException(rejection);
		}
		boolean team1Forfeits = matchup.getTeam1().getId().equals(forfeitingTeamId);
		if (!team1Forfeits && !matchup.getTeam2().getId().equals(forfeitingTeamId)) {
			throw new IllegalArgumentException("The forfeiting team must be one of the matchup participants");
		}
		Team forfeiter = team1Forfeits ? matchup.getTeam1() : matchup.getTeam2();
		Team winner = team1Forfeits ? matchup.getTeam2() : matchup.getTeam1();
        validateAdvancement(matchup, winner);
		matchup.setWalkoverTeam(forfeiter);
		decide(matchup, winner, normalizedReason(reason), "WALKOVER");
		log.info("Matchup {} decided by walkover, {} forfeits", matchupId, forfeiter.getShortName());
	}

	/** Settles a placement match that was never held: without winner or points, both teams share its better place. */
	@Transactional
	public void declareNotPlayed(UUID matchupId, String reason) {
		PlayoffMatchup matchup = findMatchup(matchupId);
		requireUndecided(matchup);
		String rejection = notPlayedRejection(matchup, raceRepository.findByPlayoffMatchupId(matchupId));
		if (rejection != null) {
			throw new IllegalStateException(rejection);
		}
		matchup.setNotPlayed(true);
		matchup.setDecisionReason(normalizedReason(reason));
		appendHistory(matchup, "NOT PLAYED", null, matchup.getDecisionReason());
		playoffMatchupRepository.save(matchup);
		log.info("Matchup {} marked as not played", matchupId);
	}

	private static String notPlayedRejection(PlayoffMatchup matchup, List<Race> legs) {
		if (matchup.getRound().getBestPlace() == 1 || matchup.getRound().getMatchups().size() != 1) {
			return "Only a match for a single place below the title can be marked as not played";
		}
		if (!matchup.isReady()) {
			return "Both teams must be set to share the place";
		}
		return legs.isEmpty() ? null : "Delete the races of the match first";
	}

	private String byeRejection(PlayoffMatchup matchup, List<Race> legs) {
		if ((matchup.getTeam1() == null) == (matchup.getTeam2() == null)) {
			return "A bye needs exactly one team in the matchup";
		}
		if (!legs.isEmpty()) {
			return "A matchup with races cannot be a bye";
		}
		return PlayoffField.of(matchup.getRound().getPlayoff()).slotExpected(matchup, matchup.getTeam1() == null) ? "The open slot waits for a team of an earlier matchup" : null;
	}

	private static String walkoverRejection(PlayoffMatchup matchup, List<Race> legs) {
		if (!matchup.isReady()) {
			return "A walkover needs both teams in the matchup";
		}
		if (legs.stream().anyMatch(leg -> !leg.getPenaltyRevisions().isEmpty())) {
            return "A walkover cannot discard permanent team penalty history";
        }
        return allLegsUnscored(legs) ? null : "A walkover needs a matchup without results";
	}

	private PlayoffMatchup findMatchup(UUID matchupId) {
        var matchup = playoffMatchupRepository.findById(matchupId)
                .orElseThrow(() -> new EntityNotFoundException("PlayoffMatchup", matchupId));
        carSelections.lock(matchup.getRound().getPlayoff());
        return matchup;
    }

	private static void requireUndecided(PlayoffMatchup matchup) {
		if (matchup.isSettled()) {
			throw new IllegalStateException("The matchup is already decided. Reopen it first");
		}
	}

	private static boolean allLegsScored(List<Race> legs) {
		return legs.stream().noneMatch(leg -> leg.getResults().isEmpty());
	}

	private static boolean allLegsUnscored(List<Race> legs) {
		return legs.stream().allMatch(leg -> leg.getResults().isEmpty());
	}

	private Optional<TieBreakRule.Decision> tieBreakDecision(PlayoffMatchup matchup, List<Race> legs) {
		if (!matchup.getRound().getPlayoff().getPhase().isTieBreakRaceWinner()) return Optional.empty();
		return scoringService.tieBreakDecision(legs, matchup.getTeam1().getId());
	}

	private static Team sideTeam(PlayoffMatchup matchup, TieBreakRule.Side side) {
		return side == TieBreakRule.Side.HOME ? matchup.getTeam1() : matchup.getTeam2();
	}

	private int[] totals(PlayoffMatchup matchup, List<Race> legs) {
		int[] totals = {0, 0};
		if (matchup.getTeam1() == null) {
			return totals;
		}
		for (Race leg : legs) {
			if (!leg.getResults().isEmpty()) {
				int[] legTotals = scoringService.calculateTeamTotals(leg.getResults(), leg.getId(), matchup.getTeam1().getId());
				totals[0] += legTotals[0];
				totals[1] += legTotals[1];
			}
		}
		return totals;
	}

	private static String normalizedReason(String reason) {
		if (reason == null || reason.isBlank()) {
			return null;
		}
		String stripped = CONTROL_CHARACTERS.matcher(reason).replaceAll(" ").strip();
		if (stripped.length() > MAX_REASON_LENGTH) {
			throw new IllegalStateException("The reason may have at most " + MAX_REASON_LENGTH + " characters");
		}
		return stripped;
	}

	/** The slot of a following matchup that a team of a decided matchup takes. */
	private record Advancement(PlayoffMatchup target, boolean firstSlot, Team team) {
		Advancement vacated() {
			return new Advancement(target, firstSlot, null);
		}

		PlayoffCarSelectionService.Participants participants() {
			return new PlayoffCarSelectionService.Participants(target, firstSlot ? team : target.getTeam1(), firstSlot ? target.getTeam2() : team);
		}
	}

	/** The winner's slot and, where beaten teams play on, the loser's slot. */
	private static List<Advancement> advancements(PlayoffMatchup matchup, Team winner) {
		var taken = new ArrayList<Advancement>();
		boolean firstSlot = matchup.feedsFirstSlot();
		if (matchup.getNextMatchup() != null) {
			taken.add(new Advancement(matchup.getNextMatchup(), firstSlot, winner));
		}
		boolean winnerIsTeam1 = matchup.getTeam1() != null && matchup.getTeam1().getId().equals(winner.getId());
		var loser = winnerIsTeam1 ? matchup.getTeam2() : matchup.getTeam1();
		if (matchup.getLoserNextMatchup() != null && loser != null) {
			taken.add(new Advancement(matchup.getLoserNextMatchup(), firstSlot, loser));
		}
		return taken;
	}

	private static List<Advancement> seated(List<Advancement> advancements) {
		return advancements.stream().filter(advancement -> {
			var holder = advancement.target().getSlot(advancement.firstSlot());
			return holder != null && holder.getId().equals(advancement.team().getId());
		}).toList();
	}

	private static Collection<PlayoffMatchup> laterMatchups(PlayoffMatchup matchup) {
		var found = new LinkedHashMap<UUID, PlayoffMatchup>();
		var open = new ArrayDeque<PlayoffMatchup>(List.of(matchup));
		while (!open.isEmpty()) {
			var current = open.poll();
			for (var next : Arrays.asList(current.getNextMatchup(), current.getLoserNextMatchup())) {
				if (next != null && found.putIfAbsent(next.getId(), next) == null) open.add(next);
			}
		}
		return found.values();
	}

	private void validateAdvancement(PlayoffMatchup matchup, Team winner) {
		var changes = advancements(matchup, winner);
		if (!restores(matchup, winner)) changes.stream().map(Advancement::participants).filter(PlayoffCarSelectionService.Participants::isNewPair)
				.map(change -> MainTeamRule.pairingRejection(matchup.getRound().getPlayoff().getSeason(), change.team1(), change.team2()))
				.filter(Objects::nonNull).findFirst().ifPresent(rejection -> {
					throw new BusinessRuleException(rejection);
				});
		validateAdvancement(matchup, changes);
	}

	/** Whether the decision for the same winner was reopened last, so that repeating it must stay possible in a historic bracket. */
	private static boolean restores(PlayoffMatchup matchup, Team winner) {
		var history = matchup.getDecisionHistory();
		if (history == null) return false;
		var last = history.substring(history.lastIndexOf('\n') + 1);
		var entry = last.substring(last.indexOf(' ') + 1);
		return Stream.of(" (", ", reason: ").anyMatch(end -> entry.startsWith("REOPENED " + winner.getShortName() + end));
	}

	private void validateAdvancement(PlayoffMatchup matchup, List<Advancement> changes) {
		if (changes.isEmpty()) return;
		carSelections.requireValid(matchup.getRound().getPlayoff(), changes.stream().map(Advancement::participants).toList());
	}

	private void decide(PlayoffMatchup matchup, Team winner, String reason) {
		decide(matchup, winner, reason, "DECIDED");
	}

	private void decide(PlayoffMatchup matchup, Team winner, String reason, String action) {
		matchup.setWinner(winner);
		matchup.setDecisionReason(reason);
		appendHistory(matchup, action, winner, reason);
		playoffMatchupRepository.save(matchup);
        pickWindows.closeCompletedForSeason(matchup.getRound().getPlayoff().getSeason().getId());

		for (var advancement : advancements(matchup, winner)) {
			carSelections.seat(advancement.participants());
			playoffMatchupRepository.save(advancement.target());
		}
		followNames(matchup.getRound().getPlayoff());
	}

	private void followNames(Playoff playoff) {
		PlayoffRaceNames.follow(playoff, raceRepository, matchdayRepository);
	}

	private Optional<String> revoke(Advancement advancement) {
		var target = advancement.target();
		var withoutBroadcast = carSelections.seat(advancement.vacated().participants());
		playoffMatchupRepository.save(target);
		UUID revokedClub = advancement.team().getParentOrSelf().getId();
		for (Race race : raceRepository.findByPlayoffMatchupId(target.getId())) {
			raceLineupRepository.findByRaceId(race.getId()).stream()
					.filter(lineup -> lineup.getTeam().getParentOrSelf().getId().equals(revokedClub))
					.forEach(raceLineupRepository::delete);
		}
		return withoutBroadcast;
	}

	private static void appendHistory(PlayoffMatchup matchup, String action, Team winner, String reason) {
		String score = matchup.getHomeScore() == null || matchup.getAwayScore() == null
				? "" : " (%d:%d)".formatted(matchup.getHomeScore(), matchup.getAwayScore());
		String entry = "%s %s%s%s%s".formatted(
				Instant.now().truncatedTo(ChronoUnit.SECONDS), action,
				winner == null ? "" : " " + winner.getShortName(), score, reason == null ? "" : ", reason: " + reason);
		String history = matchup.getDecisionHistory();
		matchup.setDecisionHistory(history == null ? entry : history + "\n" + entry);
	}

	@Transactional(readOnly = true)
	public PlayoffRound findRoundById(UUID id) {
		return playoffRoundRepository.findById(id)
				.orElseThrow(() -> new EntityNotFoundException("PlayoffRound", id));
	}

	@Transactional
	public Playoff createPlayoff(UUID seasonId, String name, int numberOfTeams,
	                             LocalDate startDate, LocalDate endDate,
	                             Integer eventDurationMinutes) {
		return createPlayoff(seasonId, name, numberOfTeams, startDate, endDate, eventDurationMinutes, false);
	}

	/** Like the other overload, with the playoff phase's tie-break rule set in the same transaction. */
	@Transactional
	public Playoff createPlayoff(UUID seasonId, String name, int numberOfTeams,
	                             LocalDate startDate, LocalDate endDate,
	                             Integer eventDurationMinutes, boolean tieBreakRaceWinner) {
		return createPlayoff(seasonId, name, numberOfTeams, PlacementMatches.NONE, startDate, endDate, eventDurationMinutes,
				tieBreakRaceWinner);
	}

	@Transactional
	public Playoff createPlayoff(UUID seasonId, String name, int numberOfTeams, PlacementMatches placementMatches,
	                             LocalDate startDate, LocalDate endDate,
	                             Integer eventDurationMinutes, boolean tieBreakRaceWinner) {
		var regular = seasonPhaseService.findRegularPhase(seasonId);
		return createBracket(seasonId, new BracketSetup(PhaseType.PLAYOFF, name, numberOfTeams, 1, placementMatches, 1,
				regular.getRaceScoring(), regular.getMatchScoring(), null, startDate, endDate, eventDurationMinutes,
				tieBreakRaceWinner));
	}

	@Transactional(readOnly = true)
	public PlayoffListData getPlayoffListData(UUID seasonId) {
		var allSeasons = seasonRepository.findAll();

		UUID effectiveSeasonId = seasonId;
		if (effectiveSeasonId == null) {
			effectiveSeasonId = allSeasons.stream()
					.filter(Season::isActive)
					.map(Season::getId)
					.findFirst().orElse(null);
		}

		var brackets = effectiveSeasonId == null ? List.<Playoff>of() : playoffRepository.findAllBySeasonId(effectiveSeasonId);
		return listData(brackets.isEmpty() ? null : brackets.getFirst(), brackets, effectiveSeasonId, allSeasons);
	}

	@Transactional(readOnly = true)
	public PlayoffListData getPlayoffDetailData(UUID playoffId) {
		var playoff = findPlayoff(playoffId);
		UUID seasonId = playoff.getSeason().getId();
		return listData(playoff, playoffRepository.findAllBySeasonId(seasonId), seasonId, seasonRepository.findAll());
	}

	private PlayoffListData listData(Playoff playoff, List<Playoff> brackets, UUID seasonId, List<Season> allSeasons) {
		return new PlayoffListData(playoff, playoff == null ? null : playoffBracketViewService.getBracketView(playoff.getId()),
				allSeasons, seasonId, brackets, playoff == null ? List.of() : missingPlacementMatches(playoff),
				brackets.stream().anyMatch(bracket -> bracket.getPhase().getPhaseType() == PhaseType.PLAYOFF),
				playoff == null ? null : bracketSize(playoff), playoff == null ? List.of() : roundsWithMatch(playoff));
	}

	private static List<PlayoffRound> roundsWithMatch(Playoff playoff) {
		var field = PlayoffField.of(playoff);
		return playoff.getRounds().stream().filter(field::holdsMatch).toList();
	}

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public PlayoffRound setRoundLegs(UUID roundId, int bestOfLegs) {
		var round = playoffRoundRepository.findById(roundId)
				.orElseThrow(() -> new EntityNotFoundException("PlayoffRound", roundId));
		carSelections.lock(round.getPlayoff());
		round.setBestOfLegs(bestOfLegs);
		round.getMatchups().forEach(matchup -> PlayoffRaceNames.renameOnlyRace(matchup,
				raceRepository.findByPlayoffMatchupId(matchup.getId()), raceRepository, matchdayRepository));
		return playoffRoundRepository.save(round);
	}

	/** Whether the link may be saved for the matchup, see {@link Broadcast#accepts}. */
	@Transactional(readOnly = true)
	public boolean acceptsStreamLink(UUID matchupId, String streamLink) {
		// No findMatchup here: MariaDB refuses its locks in a read-only transaction.
		return Broadcast.accepts(streamLink, playoffMatchupRepository.findById(matchupId)
				.orElseThrow(() -> new EntityNotFoundException("PlayoffMatchup", matchupId)).getStreamLink());
	}

	/** Saves stream link and streamer, also of a settled matchup; blank values clear them. */
	@Transactional
	public void updateBroadcast(UUID matchupId, String streamLink, String streamer) {
		var matchup = findMatchup(matchupId);
		if (!Broadcast.accepts(streamLink, matchup.getStreamLink())) throw new BusinessRuleException(Broadcast.rejection(streamLink));
		broadcasts.change(matchup, streamLink, streamer);
		log.info("Saved the broadcast of playoff matchup {}", matchupId);
	}

	@Transactional(readOnly = true)
	public MatchupDetailData getMatchupDetail(UUID matchupId) {
		var matchup = playoffMatchupRepository.findById(matchupId)
				.orElseThrow(() -> new EntityNotFoundException("PlayoffMatchup", matchupId));
		var legs = TieBreakRule.ordered(raceRepository.findByPlayoffMatchupId(matchupId));
		var playoff = matchup.getRound().getPlayoff();
		boolean undecided = !matchup.isSettled();
		return new MatchupDetailData(matchup, legs, RaceNumbering.labels(legs), playoff,
				undecided && byeRejection(matchup, legs) == null,
				undecided && walkoverRejection(matchup, legs) == null,
				undecided && notPlayedRejection(matchup, legs) == null, homeSide(matchup, legs));
	}

	private HomeSide homeSide(PlayoffMatchup matchup, List<Race> legs) {
		if (!matchup.isReady() || matchup.isBye()) return null;
		return new HomeSide(PlayoffHomeSides.homeOfRace1(matchup, legs, seedNumbers(matchup)), RaceNumbering.isNumbered(matchup),
				matchup.getManualTeam2Home() != null);
	}

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public Race addRaceToMatchup(UUID matchupId, String track, String car, Instant dateTime) {
		var matchup = findMatchup(matchupId);
		requireUndecided(matchup);

		if (!matchup.isReady()) {
			throw new IllegalStateException("Both teams must be set");
		}

		var legs = raceRepository.findByPlayoffMatchupId(matchupId);
		int maxLegs = matchup.getRound().getBestOfLegs();
		if (legs.size() >= maxLegs) {
			throw new IllegalStateException("Maximum number of races reached (" + maxLegs + ")");
		}

		PlayoffRaceNames.renameOnlyRace(matchup, legs, raceRepository, matchdayRepository);
		int legNumber = nextLegNumber(legs);
		var matchday = legMatchday(matchup, legNumber, legs);

		var race = new Race();
		race.setMatchday(matchday);
		race.setDateTime(dateTime);
		race.setPlayoffMatchup(matchup);
		PlayoffHomeSides.seatNew(race, legs, seedNumbers(matchup));
		race = raceRepository.save(race);

		log.info("Added leg {} to matchup {} (round: {})", legNumber, matchupId,
				sanitize(matchup.getRound().getLabel()));
		return race;
	}

	/** The races the round plans and {@link #addRaceToMatchup} would add next, unsaved and without IDs. */
	@Transactional(readOnly = true)
	public List<Race> plannedRaces(UUID matchupId) {
		var matchup = playoffMatchupRepository.findById(matchupId)
				.orElseThrow(() -> new EntityNotFoundException("PlayoffMatchup", matchupId));
		var legs = new ArrayList<>(raceRepository.findByPlayoffMatchupId(matchupId));
		var planned = new ArrayList<Race>();
		var seeds = seedNumbers(matchup);
		var ofPhase = new ArrayList<>(matchdayRepository.findByPhaseIdOrderBySortIndexAsc(matchup.getRound().getPlayoff().getPhase().getId()));
		while (matchup.isReady() && legs.size() < matchup.getRound().getBestOfLegs()) {
			int number = nextLegNumber(legs);
			var race = new Race();
			race.setId(UUID.randomUUID());
			String label = PlayoffRaceNames.matchdayLabel(matchup, number);
			ofPhase.remove(emptyMatchday(ofPhase, label));
			race.setMatchday(new Matchday(matchup.getRound().getPlayoff().getPhase(), label,
					PlayoffRaceNames.freeSortIndex(matchup, number, null, ofPhase, legs)));
			ofPhase.add(race.getMatchday());
			race.setPlayoffMatchup(matchup);
			PlayoffHomeSides.seatNew(race, legs, seeds);
			legs.add(race);
			planned.add(race);
		}
		planned.forEach(race -> race.setId(null));
		return planned;
	}

	private Map<UUID, Integer> seedNumbers(PlayoffMatchup matchup) {
		var playoff = matchup.getRound().getPlayoff();
		return BracketSeeds.numbers(playoff.getSeason(), playoffSeeds.findByPlayoffId(playoff.getId()));
	}

	/** The first number no leg names; a leg whose label names none takes the first free one. */
	private static int nextLegNumber(List<Race> legs) {
		var named = new HashSet<Integer>();
		int unnamed = 0;
		for (var leg : legs) {
			var number = PlayoffRaceNames.NUMBERED.matcher(leg.getMatchday().getLabel());
			if (number.find()) {
				named.add(Integer.parseInt(number.group(1)));
			} else {
				unnamed++;
			}
		}
		int next = 1;
		while (named.contains(next) || unnamed-- > 0) {
			next++;
		}
		return next;
	}

	/** Reuses the matchday that a deleted leg left empty, otherwise creates one in the PLAYOFF phase. */
	private Matchday legMatchday(PlayoffMatchup matchup, int legNumber, List<Race> legs) {
		var phase = matchup.getRound().getPlayoff().getPhase();
		String label = PlayoffRaceNames.matchdayLabel(matchup, legNumber);
		var ofPhase = matchdayRepository.findByPhaseIdOrderBySortIndexAsc(phase.getId());
		var empty = emptyMatchday(ofPhase, label);
		int sortIndex = PlayoffRaceNames.freeSortIndex(matchup, legNumber, empty, ofPhase, legs);
		return empty != null ? withoutPickWindow(empty, sortIndex) : matchdayRepository.save(new Matchday(phase, label, sortIndex));
	}

	private Matchday emptyMatchday(List<Matchday> ofPhase, String label) {
		return ofPhase.stream().filter(day -> day.getId() != null && day.getLabel().equals(label) && !raceRepository.existsByMatchdayId(day.getId()))
				.findFirst().orElse(null);
	}

	private static Matchday withoutPickWindow(Matchday matchday, int sortIndex) {
		matchday.setSortIndex(sortIndex);
		matchday.setPicksOpen(false);
		matchday.setPickDeadline(null);
		matchday.setScheduledWeekend(null);
		matchday.setPickWindowVersion(matchday.getPickWindowVersion() + 1);
		return matchday;
	}

	/** The admin page of the bracket: the season's playoff page, or its own page for a placement bracket. */
	@Transactional(readOnly = true)
	public String bracketPath(UUID playoffId) {
		return bracketPath(findPlayoff(playoffId));
	}

	@Transactional(readOnly = true)
	public String bracketPathForMatchup(UUID matchupId) {
		return bracketPath(playoffMatchupRepository.findById(matchupId)
				.orElseThrow(() -> new EntityNotFoundException("PlayoffMatchup", matchupId)).getRound().getPlayoff());
	}

	@Transactional(readOnly = true)
	public String bracketPathForRound(UUID roundId) {
		return bracketPath(findRoundById(roundId).getPlayoff());
	}

	private static String bracketPath(Playoff playoff) {
		return playoff.getPhase().getPhaseType() == PhaseType.PLAYOFF
				? "/admin/playoffs?seasonId=" + playoff.getSeason().getId() : "/admin/playoffs/" + playoff.getId();
	}

	/**
	 * Returns the playoff linked to the given SeasonPhase, or empty if none.
	 * Used by SeasonPhaseController to populate the Bracket card on the phase-detail tab.
	 */
	@Transactional(readOnly = true)
	public java.util.Optional<Playoff> findByPhaseId(UUID phaseId) {
		return playoffRepository.findByPhaseId(phaseId);
	}

	public record PlayoffListData(Playoff playoff, PlayoffBracketViewService.PlayoffBracketView bracketView,
	                              List<Season> allSeasons, UUID selectedSeasonId, List<Playoff> brackets,
	                              List<PlacementMatches> missingPlacementMatches, boolean hasPlayoff,
	                              BracketSize bracketSize, List<PlayoffRound> roundsWithMatch) {
		/** The label of the match between the two semifinal losers of the shown bracket. */
		public String semifinalLosersMatch() {
			return PlayoffTreeBuilder.label(playoff.getBestPlace() + 2, 1);
		}
	}

	/** {@code homeSide} is null while a team is missing and for a bye. */
	public record MatchupDetailData(PlayoffMatchup matchup, List<Race> legs, Map<UUID, String> raceLabels, Playoff playoff,
	                                boolean byeAllowed, boolean walkoverAllowed, boolean notPlayedAllowed, HomeSide homeSide) {
		public String status() {
			if (matchup.isNotPlayed()) return "Not played";
			return matchup.isComplete() ? "Decided" : matchup.isReady() ? "Ready to play" : "Awaiting teams";
		}
	}
}
