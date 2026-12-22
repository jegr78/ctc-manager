package org.ctc.domain.service;

import static org.ctc.util.LogSanitizer.sanitize;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.*;
import org.springframework.stereotype.Service;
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

	private static final Map<Integer, List<String>> DEFAULT_ROUND_LABELS = Map.of(
			2, List.of("Final"),
			4, List.of("Semifinal", "Final"),
			8, List.of("Quarterfinal", "Semifinal", "Final")
	);
	private static final Pattern LEG_NUMBER = Pattern.compile("- Leg (\\d{1,3})$");

	private final PlayoffRepository playoffRepository;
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
	private final RaceLineupRepository raceLineupRepository;
    private final PlayoffCarSelectionService carSelections;
    private final RacePenaltyLifecycleGuard penaltyGuard;
    private final RaceDisqualificationLifecycleGuard disqualificationGuard;

	static final int MAX_REASON_LENGTH = 500;
	private static final Pattern CONTROL_CHARACTERS = Pattern.compile("\\p{Cntrl}|[\\u2028\\u2029]");

	/**
	 * Creates a playoff for a season. Atomically auto-creates a PLAYOFF
	 * {@link org.ctc.domain.model.SeasonPhase} (BRACKET layout, sortIndex 10) if one does
	 * not exist, copies scoring from the REGULAR phase, and wires up rounds and matchups
	 * for {@code numberOfTeams} ∈ {2, 4, 8}.
	 *
	 * @throws BusinessRuleException when the season already has a playoff
	 *         (HTTP 409 via {@link org.ctc.admin.controller.GlobalExceptionHandler}).
	 * @throws IllegalArgumentException when {@code numberOfTeams} is not 2, 4, or 8.
	 */
	@Transactional
	public Playoff createPlayoff(UUID seasonId, String name, int numberOfTeams) {
		if (!DEFAULT_ROUND_LABELS.containsKey(numberOfTeams)) {
			throw new IllegalArgumentException("Number of teams must be 2, 4 or 8, got: " + numberOfTeams);
		}

		if (playoffRepository.findBySeasonId(seasonId).isPresent()) {
			throw new BusinessRuleException("Season already has a playoff phase");
		}

		Season season = seasonRepository.findById(seasonId)
				.orElseThrow(() -> new EntityNotFoundException("Season", seasonId));

		SeasonPhase regular = seasonPhaseService.findRegularPhase(seasonId);

		// Find-or-create PLAYOFF SeasonPhase: BRACKET layout, LEAGUE format,
		// sortIndex=10, scoring copied from REGULAR phase.
		SeasonPhase phase = seasonPhaseService.findByType(seasonId, PhaseType.PLAYOFF)
				.orElseGet(() -> seasonPhaseService.create(
						seasonId,
						PhaseType.PLAYOFF,
						PhaseLayout.BRACKET,
						/*sortIndex*/ 10,
						name,
						regular.getRaceScoring(),
						regular.getMatchScoring(),
						SeasonFormat.LEAGUE,
						/*startDate*/ null,
						/*endDate*/ null,
						/*totalRounds*/ null,
						/*legs*/ 1,
						/*eventDurationMinutes*/ null));

		Playoff playoff = new Playoff(phase, name);
		playoff = playoffRepository.save(playoff);

		List<String> labels = DEFAULT_ROUND_LABELS.get(numberOfTeams);
		int numRounds = labels.size();

		// Create rounds and matchups
		List<List<PlayoffMatchup>> allRoundMatchups = new ArrayList<>();
		for (int r = 0; r < numRounds; r++) {
			PlayoffRound round = new PlayoffRound(playoff, labels.get(r), r);
			round = playoffRoundRepository.save(round);
			playoff.getRounds().add(round);

			int matchupsInRound = numberOfTeams / (int) Math.pow(2, r + 1);
			List<PlayoffMatchup> matchups = new ArrayList<>();
			for (int m = 0; m < matchupsInRound; m++) {
				PlayoffMatchup matchup = new PlayoffMatchup(round, m);
				matchup = playoffMatchupRepository.save(matchup);
				round.getMatchups().add(matchup);
				matchups.add(matchup);
			}
			allRoundMatchups.add(matchups);
		}

		// Wire nextMatchup links: each pair of matchups in round N feeds into one matchup in round N+1
		for (int r = 0; r < numRounds - 1; r++) {
			List<PlayoffMatchup> currentRound = allRoundMatchups.get(r);
			List<PlayoffMatchup> nextRound = allRoundMatchups.get(r + 1);
			for (int m = 0; m < currentRound.size(); m++) {
				PlayoffMatchup matchup = currentRound.get(m);
				matchup.setNextMatchup(nextRound.get(m / 2));
				playoffMatchupRepository.save(matchup);
			}
		}

		log.info("Created playoff '{}' for season '{}' with {} teams, {} rounds, linked to PLAYOFF phase {}",
				sanitize(name), sanitize(season.getName()), numberOfTeams, numRounds, phase.getId());
		return playoff;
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
			throw new IllegalStateException("Every scheduled leg needs results before the winner is determined");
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
			decide(matchup, tieBreakWinner, "Tie-break: race winner of leg " + TieBreakRule.legNumber(legs, decision.get().race()));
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
			throw new IllegalStateException("A winner that is not the points leader of all scheduled legs needs a reason");
		}

        validateAdvancement(matchup, winner);
		matchup.setDecidedByTieBreak(tieBreakLeader);
		decide(matchup, winner, decisionReason);
		log.info("Matchup winner set manually: {}", winner.getShortName());
	}

	/**
	 * Reopens a decided matchup for a new decision. Rejected while a later matchup has results or a
	 * winner; otherwise the advancement into the successor and the revoked team's lineups there are
	 * removed, while results, schedules and the decision history stay.
	 */
	@Transactional
	public void reopen(UUID matchupId, String reason) {
		PlayoffMatchup matchup = findMatchup(matchupId);
		String reopenReason = normalizedReason(reason);
		if (reopenReason == null) {
			throw new IllegalStateException("Reopening a matchup needs a reason");
		}
		Team previousWinner = matchup.getWinner();
		if (previousWinner == null) {
			throw new IllegalStateException("The matchup is not decided");
		}
		for (var later = matchup.getNextMatchup(); later != null; later = later.getNextMatchup()) {
			if (later.getWinner() != null || !allLegsUnscored(raceRepository.findByPlayoffMatchupId(later.getId()))) {
				throw new IllegalStateException("A later matchup already has results or a winner. This needs a bracket correction");
			}
		}

        var next = matchup.getNextMatchup();
        if (next != null) {
            Team advanced = feedsFirstSlot(matchup) ? next.getTeam1() : next.getTeam2();
            if (advanced != null && advanced.getId().equals(previousWinner.getId())) {
                validateAdvancement(matchup, null);
            }
        }
		appendHistory(matchup, "REOPENED", previousWinner, reopenReason);
		matchup.setWinner(null);
		matchup.setDecisionReason(null);
		matchup.setDecidedByTieBreak(false);
		matchup.setBye(false);
		matchup.setWalkoverTeam(null);
		playoffMatchupRepository.save(matchup);
		revokeAdvancement(matchup, previousWinner);
		log.info("Matchup {} reopened, previous winner {}", matchupId, previousWinner.getShortName());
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

	private String byeRejection(PlayoffMatchup matchup, List<Race> legs) {
		if ((matchup.getTeam1() == null) == (matchup.getTeam2() == null)) {
			return "A bye needs exactly one team in the matchup";
		}
		if (!legs.isEmpty()) {
			return "A matchup with legs cannot be a bye";
		}
		boolean firstSlotOpen = matchup.getTeam1() == null;
		boolean awaitsFeeder = playoffMatchupRepository.findByRoundPlayoffId(matchup.getRound().getPlayoff().getId()).stream()
				.anyMatch(feeder -> feeder.getNextMatchup() != null
						&& feeder.getNextMatchup().getId().equals(matchup.getId())
						&& feedsFirstSlot(feeder) == firstSlotOpen);
		return awaitsFeeder ? "The open slot waits for the winner of an earlier matchup" : null;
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
		if (matchup.isComplete()) {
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

    private void validateAdvancement(PlayoffMatchup matchup, Team winner) {
        var next = matchup.getNextMatchup();
        if (next == null) return;
        carSelections.requireValid(matchup.getRound().getPlayoff(), List.of(
                new PlayoffCarSelectionService.Participants(next,
                        feedsFirstSlot(matchup) ? winner : next.getTeam1(),
                        feedsFirstSlot(matchup) ? next.getTeam2() : winner)));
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

		PlayoffMatchup next = matchup.getNextMatchup();
		if (next != null) {
			if (feedsFirstSlot(matchup)) {
				next.setTeam1(winner);
			} else {
				next.setTeam2(winner);
			}
			playoffMatchupRepository.save(next);
		}
	}

	private void revokeAdvancement(PlayoffMatchup matchup, Team previousWinner) {
		PlayoffMatchup next = matchup.getNextMatchup();
		if (next == null) {
			return;
		}
		Team advanced = feedsFirstSlot(matchup) ? next.getTeam1() : next.getTeam2();
		if (advanced == null || !advanced.getId().equals(previousWinner.getId())) {
			return;
		}
		if (feedsFirstSlot(matchup)) {
			next.setTeam1(null);
		} else {
			next.setTeam2(null);
		}
		playoffMatchupRepository.save(next);
		UUID revokedClub = previousWinner.getParentOrSelf().getId();
		for (Race race : raceRepository.findByPlayoffMatchupId(next.getId())) {
			raceLineupRepository.findByRaceId(race.getId()).stream()
					.filter(lineup -> lineup.getTeam().getParentOrSelf().getId().equals(revokedClub))
					.forEach(raceLineupRepository::delete);
		}
	}

	private static boolean feedsFirstSlot(PlayoffMatchup matchup) {
		return matchup.getBracketPosition() % 2 == 0;
	}

	private static void appendHistory(PlayoffMatchup matchup, String action, Team winner, String reason) {
		String score = matchup.getHomeScore() == null || matchup.getAwayScore() == null
				? "" : " (%d:%d)".formatted(matchup.getHomeScore(), matchup.getAwayScore());
		String entry = "%s %s %s%s%s".formatted(
				Instant.now().truncatedTo(ChronoUnit.SECONDS), action,
				winner.getShortName(), score, reason == null ? "" : ", reason: " + reason);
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
		var playoff = createPlayoff(seasonId, name, numberOfTeams);
		seasonPhaseService.applyTieBreakRule(playoff.getPhase(), tieBreakRaceWinner);
		playoff.setStartDate(startDate);
		playoff.setEndDate(endDate);
		playoff.setEventDurationMinutes(eventDurationMinutes);
		return playoffRepository.save(playoff);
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

		Playoff playoff = null;
		PlayoffBracketViewService.PlayoffBracketView bracketView = null;
		if (effectiveSeasonId != null) {
			var optPlayoff = playoffRepository.findBySeasonId(effectiveSeasonId);
			if (optPlayoff.isPresent()) {
				playoff = optPlayoff.get();
				bracketView = playoffBracketViewService.getBracketView(playoff.getId());
			}
		}

		return new PlayoffListData(playoff, bracketView, allSeasons, effectiveSeasonId);
	}

	@Transactional(readOnly = true)
	public PlayoffListData getPlayoffDetailData(UUID playoffId) {
		var playoff = playoffRepository.findById(playoffId)
				.orElseThrow(() -> new EntityNotFoundException("Playoff", playoffId));
		var allSeasons = seasonRepository.findAll();
		var bracketView = playoffBracketViewService.getBracketView(playoffId);
		UUID effectiveSeasonId = playoff.getSeason() != null ? playoff.getSeason().getId() : null;
		return new PlayoffListData(playoff, bracketView, allSeasons, effectiveSeasonId);
	}

	@Transactional
	public PlayoffRound setRoundLegs(UUID roundId, int bestOfLegs) {
		var round = playoffRoundRepository.findById(roundId)
				.orElseThrow(() -> new EntityNotFoundException("PlayoffRound", roundId));
		round.setBestOfLegs(bestOfLegs);
		return playoffRoundRepository.save(round);
	}

	@Transactional(readOnly = true)
	public MatchupDetailData getMatchupDetail(UUID matchupId) {
		var matchup = playoffMatchupRepository.findById(matchupId)
				.orElseThrow(() -> new EntityNotFoundException("PlayoffMatchup", matchupId));
		var legs = TieBreakRule.ordered(raceRepository.findByPlayoffMatchupId(matchupId));
		var playoff = matchup.getRound().getPlayoff();
		boolean undecided = !matchup.isComplete();
		return new MatchupDetailData(matchup, legs, playoff,
				undecided && byeRejection(matchup, legs) == null,
				undecided && walkoverRejection(matchup, legs) == null);
	}

	@Transactional
	public Race addRaceToMatchup(UUID matchupId, String track, String car, Instant dateTime) {
		var matchup = findMatchup(matchupId);
		requireUndecided(matchup);

		if (!matchup.isReady()) {
			throw new IllegalStateException("Both teams must be set");
		}

		var legs = raceRepository.findByPlayoffMatchupId(matchupId);
		int maxLegs = matchup.getRound().getBestOfLegs();
		if (legs.size() >= maxLegs) {
			throw new IllegalStateException("Maximum number of legs reached (" + maxLegs + ")");
		}

		int legNumber = nextLegNumber(legs);
		var matchday = legMatchday(matchup, legNumber);

		var race = new Race();
		race.setMatchday(matchday);
		race.setDateTime(dateTime);
		race.setPlayoffMatchup(matchup);
		race = raceRepository.save(race);

		log.info("Added leg {} to matchup {} (round: {})", legNumber, matchupId,
				sanitize(matchup.getRound().getLabel()));
		return race;
	}

	/** The first number no leg names; a leg whose label names none takes the first free one. */
	private static int nextLegNumber(List<Race> legs) {
		var named = new HashSet<Integer>();
		int unnamed = 0;
		for (var leg : legs) {
			var number = LEG_NUMBER.matcher(leg.getMatchday().getLabel());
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

	/** Names the bracket position when the round has several matchups, because each leg is a matchday with its own page. */
	private static String legLabel(PlayoffMatchup matchup, int legNumber) {
		var round = matchup.getRound();
		String position = round.getMatchups().size() > 1 ? " " + (matchup.getBracketPosition() + 1) : "";
		return round.getLabel() + position + " - Leg " + legNumber;
	}

	/** Reuses the matchday that a deleted leg left empty, otherwise creates one in the PLAYOFF phase. */
	private Matchday legMatchday(PlayoffMatchup matchup, int legNumber) {
		var round = matchup.getRound();
		var phase = round.getPlayoff().getPhase();
		String label = legLabel(matchup, legNumber);
		return matchdayRepository.findByPhaseIdOrderBySortIndexAsc(phase.getId()).stream()
				.filter(day -> day.getLabel().equals(label) && !raceRepository.existsByMatchdayId(day.getId()))
				.findFirst()
				.map(PlayoffService::withoutPickWindow)
				.orElseGet(() -> matchdayRepository.save(
						new Matchday(phase, label, 100 + round.getRoundIndex() * 10 + legNumber)));
	}

	private static Matchday withoutPickWindow(Matchday matchday) {
		matchday.setPicksOpen(false);
		matchday.setPickDeadline(null);
		matchday.setScheduledWeekend(null);
		matchday.setPickWindowVersion(matchday.getPickWindowVersion() + 1);
		return matchday;
	}

	public UUID getSeasonIdForPlayoff(UUID playoffId) {
		return playoffRepository.findById(playoffId)
				.orElseThrow(() -> new EntityNotFoundException("Playoff", playoffId))
				.getSeason().getId();
	}

	public UUID getSeasonIdForMatchup(UUID matchupId) {
		return playoffMatchupRepository.findById(matchupId)
				.orElseThrow(() -> new EntityNotFoundException("PlayoffMatchup", matchupId))
				.getRound().getPlayoff().getSeason().getId();
	}

	public UUID getSeasonIdForRound(UUID roundId) {
		return playoffRoundRepository.findById(roundId)
				.orElseThrow(() -> new EntityNotFoundException("PlayoffRound", roundId))
				.getPlayoff().getSeason().getId();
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
	                              List<Season> allSeasons, UUID selectedSeasonId) {
	}

	public record MatchupDetailData(PlayoffMatchup matchup, List<Race> legs, Playoff playoff,
	                                boolean byeAllowed, boolean walkoverAllowed) {
	}
}
