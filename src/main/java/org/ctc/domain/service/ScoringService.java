package org.ctc.domain.service;

import static org.ctc.util.LogSanitizer.sanitize;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class ScoringService {

	private final MatchRepository matchRepository;
    private final PickWindowService pickWindows;
	private final PlayoffMatchupRepository playoffMatchupRepository;
	private final RaceLineupRepository raceLineupRepository;
	private final RaceRepository raceRepository;

	public void calculatePoints(RaceResult result, RaceScoring scoring) {
        calculatePoints(result, scoring, RaceClassification.position(result));
    }

    private void calculatePoints(RaceResult result, RaceScoring scoring, int position) {
		int[] racePoints = scoring.getRacePointsArray();
		int[] qualiPoints = scoring.getQualiPointsArray();

		int rp = result.scoresRacePoints() && position >= 1 && position <= racePoints.length ? racePoints[position - 1] : 0;
		int qp = result.getQualiPosition() >= 1 && result.getQualiPosition() <= qualiPoints.length
				? qualiPoints[result.getQualiPosition() - 1] : 0;
		int fp = result.isFastestLap() ? scoring.getFastestLapPoints() : 0;

		result.setPointsRace(rp);
		result.setPointsQuali(qp);
		result.setPointsFl(fp);
		result.setPointsTotal(rp + qp + fp);

		log.debug("Calculated points for driver {}: race={}, quali={}, fl={}, total={}",
				sanitize(result.getDriver() != null ? result.getDriver().getPsnId() : "unknown"),
				rp, qp, fp, result.getPointsTotal());
	}

	public void calculatePoints(List<RaceResult> results, RaceScoring scoring) {
		results.forEach(r -> calculatePoints(r, scoring, RaceClassification.position(r, results)));
	}

	public int calculateTeamTotal(List<RaceResult> teamResults) {
		return teamResults.stream()
				.mapToInt(RaceResult::getPointsTotal)
				.sum();
	}

	/**
	 * Re-derives the scores of {@code race}'s match or playoff matchup from its persisted legs,
	 * even when {@code race} itself has no results. Call it after removing result rows.
	 */
	@Transactional
	public void recomputeMatchScoresFromAllLegs(Race race) {
		if (race.getMatch() != null) {
			recomputeMatchScores(race.getMatch());
		}
		if (race.getPlayoffMatchup() != null) {
			recomputePlayoffMatchupScores(race.getPlayoffMatchup());
		}
	}

	/**
	 * Re-sums the match from the results of its current legs; without any scored leg the match is
	 * unplayed again ({@code null} scores) rather than a 0:0 draw.
	 */
	@Transactional
	public void recomputeMatchScores(Match match) {
		if (match.isBye() || match.getWalkoverTeam() != null) {
			return;
		}
		if (match.getHomeTeam() == null) {
			log.warn("Skipping match-score recompute for match {} — homeTeam is null", match.getId());
			return;
		}
		var legs = raceRepository.findByMatchId(match.getId());
		int[] totals = sumLegs(legs, match.getHomeTeam().getId(), this::lineupsOf);
		match.setHomeScore(totals == null ? null : totals[0]);
		match.setAwayScore(totals == null ? null : totals[1]);
		match.setTieBreakWinner(tieBreakWinner(match, legs, totals));
		matchRepository.save(match);
		log.info("Recomputed match scores for match {}: {} : {}", match.getId(), match.getHomeScore(), match.getAwayScore());
	}

	/** Playoff counterpart of {@link #recomputeMatchScores(Match)}; rejects any change to a decided matchup's totals. */
	@Transactional
	public void recomputePlayoffMatchupScores(PlayoffMatchup matchup) {
		if (matchup.getTeam1() == null) {
			log.warn("Skipping playoff-matchup score recompute for matchup {} — team1 is null", matchup.getId());
			return;
		}
		int[] totals = legTotals(matchup);
		Integer home = totals == null ? null : totals[0];
		Integer away = totals == null ? null : totals[1];
		if (!Objects.equals(home, matchup.getHomeScore()) || !Objects.equals(away, matchup.getAwayScore())) {
			PlayoffDecisionGuard.requireOpen(matchup);
		}
		matchup.setHomeScore(home);
		matchup.setAwayScore(away);
		playoffMatchupRepository.save(matchup);
	}

	/** The matchups that lose a scored leg with {@code races}; recompute them once the races are deleted. */
	static List<PlayoffMatchup> scoredMatchups(Collection<Race> races) {
		return races.stream()
				.filter(race -> race.getPlayoffMatchup() != null && !race.getResults().isEmpty())
				.map(Race::getPlayoffMatchup).distinct().toList();
	}

	private Team tieBreakWinner(Match match, List<Race> legs, int[] totals) {
		var phase = match.getMatchday() == null ? null : match.getMatchday().getPhase();
		if (phase == null || !phase.isTieBreakRaceWinner() || totals == null || totals[0] != totals[1]) return null;
		return tieBreakDecision(legs, match.getHomeTeam().getId())
				.map(decision -> decision.side() == TieBreakRule.Side.HOME ? match.getHomeTeam() : match.getAwayTeam())
				.orElse(null);
	}

	/** The pairing's tie-break winner when {@code race} is its only leg; with several legs only the match level shows it. */
	@Transactional(readOnly = true)
	public Optional<Team> singleLegTieBreakWinner(Race race) {
		var match = race.getMatch();
		if (match != null) {
			if (match.getTieBreakWinner() == null) return Optional.empty();
			return decides(raceRepository.findByMatchId(match.getId()), match.getHomeTeam().getId(), race)
					? Optional.of(match.getTieBreakWinner()) : Optional.empty();
		}
		var matchup = race.getPlayoffMatchup();
		if (matchup == null || !matchup.isDecidedByTieBreak() || matchup.getWinner() == null) return Optional.empty();
		return decides(raceRepository.findByPlayoffMatchupId(matchup.getId()), matchup.getTeam1().getId(), race)
				? Optional.of(matchup.getWinner()) : Optional.empty();
	}

	private boolean decides(List<Race> legs, UUID homeTeamId, Race race) {
		if (legs.size() != 1) return false;
		return tieBreakDecision(legs, homeTeamId).map(decision -> decision.race().getId().equals(race.getId())).orElse(false);
	}

	/** Applies {@link TieBreakRule} to the legs of a pairing, attributing drivers like the team totals do. */
	public Optional<TieBreakRule.Decision> tieBreakDecision(List<Race> legs, UUID homeTeamId) {
		Map<UUID, Map<UUID, RaceLineup>> lineups = new HashMap<>();
		return TieBreakRule.decide(legs, result -> isDriverInTeam(result, result.getRace(), homeTeamId,
				lineups.computeIfAbsent(result.getRace().getId(), this::lineupsOf).get(result.getDriver().getId())));
	}

	private int[] legTotals(PlayoffMatchup matchup) {
		return sumLegs(raceRepository.findByPlayoffMatchupId(matchup.getId()), matchup.getTeam1().getId(), this::lineupsOf);
	}

	/**
	 * Returns the [home, away] totals of the given legs without saving, or {@code null} when no leg has
	 * results; {@code lineupsByRace} holds every lineup of those legs, keyed by race id, then driver id.
	 */
	public int[] legTotals(List<Race> legs, UUID homeTeamId, Map<UUID, Map<UUID, RaceLineup>> lineupsByRace) {
		return sumLegs(legs, homeTeamId, raceId -> lineupsByRace.getOrDefault(raceId, Map.of()));
	}

	private Map<UUID, RaceLineup> lineupsOf(UUID raceId) {
		return raceLineupRepository.findByRaceId(raceId).stream()
				.collect(Collectors.toMap(lineup -> lineup.getDriver().getId(), Function.identity()));
	}

	private int[] sumLegs(List<Race> legs, UUID homeTeamId, Function<UUID, Map<UUID, RaceLineup>> lineupsOfRace) {
		int home = 0;
		int away = 0;
		boolean scored = false;
		for (Race leg : legs) {
			if (leg.getResults().isEmpty()) {
				continue;
			}
			scored = true;
			Map<UUID, RaceLineup> lineups = lineupsOfRace.apply(leg.getId());
			int legHome = 0;
			int legAway = 0;
			for (RaceResult result : leg.getResults()) {
				if (isDriverInTeam(result, leg, homeTeamId, lineups.get(result.getDriver().getId()))) {
					legHome = addPoints(legHome, result.getPointsTotal());
				} else {
					legAway = addPoints(legAway, result.getPointsTotal());
				}
			}
            var official = RacePenaltyHistory.totals(leg, homeTeamId, legHome, legAway);
            home = addPoints(home, official.home().official());
            away = addPoints(away, official.away().official());
		}
		return scored ? new int[]{home, away} : null;
	}

	/**
	 * Aggregates race result scores onto the parent Match or PlayoffMatchup.
	 * Call this after saving race results to keep match scores in sync.
	 * Uses database query to ensure all legs are included, even when lazy-loaded collections are incomplete.
	 */
	@Transactional
	public void aggregateMatchScores(Race race) {
        if (!race.getResults().isEmpty()) recomputeMatchScoresFromAllLegs(race);
        pickWindows.closeCompletedForSeason(race.getMatchday().getSeason().getId());
	}

	/**
	 * Calculates [team1Points, team2Points] from race results.
	 * Used by PlayoffService.determineWinner and PlayoffBracketViewService.buildMatchupView.
	 */
    @Transactional(readOnly = true)
	public int[] calculateTeamTotals(List<RaceResult> results, UUID raceId, UUID team1Id) {
		int team1Total = 0;
		int team2Total = 0;
		for (RaceResult result : results) {
			if (isDriverInTeam(result, raceId, team1Id)) {
				team1Total = addPoints(team1Total, result.getPointsTotal());
			} else {
				team2Total = addPoints(team2Total, result.getPointsTotal());
			}
		}
        var race = raceRepository.findById(raceId).orElse(null);
        if (race == null) return new int[]{team1Total, team2Total};
        var official = RacePenaltyHistory.totals(race, team1Id, team1Total, team2Total);
		return new int[]{official.home().official(), official.away().official()};
	}

    @Transactional(readOnly = true)
    public RacePenaltyTotals calculateRaceTotals(Race race, UUID firstTeamId) {
        return calculateRaceScoreSnapshot(race, firstTeamId).totals();
    }

    /** The same totals from lineups the caller loaded once for several races, keyed by race id, then driver id. */
    @Transactional(readOnly = true)
    public RacePenaltyTotals calculateRaceTotals(Race race, UUID firstTeamId, Map<UUID, Map<UUID, RaceLineup>> lineupsByRace) {
        return scoreSnapshot(race, firstTeamId, raceId -> lineupsByRace.getOrDefault(raceId, Map.of())).totals();
    }

    /** Every lineup of the given races, keyed by race id, then driver id. */
    @Transactional(readOnly = true)
    public Map<UUID, Map<UUID, RaceLineup>> lineupsByRace(Collection<UUID> raceIds) {
        return raceLineupRepository.findByRaceIdIn(raceIds).stream().collect(Collectors.groupingBy(lineup -> lineup.getRace().getId(),
                Collectors.toMap(lineup -> lineup.getDriver().getId(), Function.identity())));
    }

    public record ScoredDriver(UUID resultId, UUID driverId, int position, int qualifyingPosition,
                               boolean fastestLap, int racePoints, int qualifyingPoints, int fastestLapPoints,
                               int totalPoints, boolean firstTeam, boolean disqualified,
                               RaceOutcome outcome, boolean scoresRacePoints) {
        public ScoredDriver(UUID resultId, UUID driverId, int position, int qualifyingPosition, boolean fastestLap, int racePoints,
                            int qualifyingPoints, int fastestLapPoints, int totalPoints, boolean firstTeam, boolean disqualified) {
            this(resultId, driverId, position, qualifyingPosition, fastestLap, racePoints, qualifyingPoints, fastestLapPoints,
                    totalPoints, firstTeam, disqualified, RaceOutcome.FINISHED, !disqualified);
        }
    }
    public record RaceScoreSnapshot(RacePenaltyTotals totals, List<ScoredDriver> drivers) {
        public RaceScoreSnapshot { drivers = List.copyOf(drivers); }
    }

    @Transactional(readOnly = true)
    public RaceScoreSnapshot calculateRaceScoreSnapshot(Race race, UUID firstTeamId) {
        return scoreSnapshot(race, firstTeamId, this::lineupsOf);
    }

    private RaceScoreSnapshot scoreSnapshot(Race race, UUID firstTeamId, Function<UUID, Map<UUID, RaceLineup>> lineupsOfRace) {
        var current = raceRepository.findById(race.getId()).orElseThrow(
                () -> new org.ctc.domain.exception.EntityNotFoundException("Race", race.getId()));
        if (WalkoverScoring.isWalkover(current)) {
            var score = WalkoverScoring.score(current, firstTeamId);
            return new RaceScoreSnapshot(RacePenaltyTotals.calculate(score.home(), score.away(), 0, 0), List.of());
        }
        var lineups = lineupsOfRace.apply(current.getId());
        var drivers = new ArrayList<ScoredDriver>();
        int first = 0;
        int second = 0;
        for (var result : current.getResults()) {
            var driver = new ScoredDriver(result.getId(), result.getDriver().getId(), result.getPosition(),
                    result.getQualiPosition(), result.isFastestLap(), result.getPointsRace(), result.getPointsQuali(),
                    result.getPointsFl(), result.getPointsTotal(),
                    isDriverInTeam(result, current, firstTeamId, lineups.get(result.getDriver().getId())), result.isDisqualified(),
                    result.getOutcome(), result.scoresRacePoints());
            drivers.add(driver);
            if (driver.firstTeam()) first = addPoints(first, driver.totalPoints());
            else second = addPoints(second, driver.totalPoints());
        }
        return new RaceScoreSnapshot(RacePenaltyHistory.totals(current, firstTeamId, first, second), drivers);
    }

    /**
     * Scores results of {@code leg} that are never saved, such as a live classification, and returns the
     * [first, second] totals in the pairing's team order. Without a lineup row a successor's driver counts for the team it replaced.
     * Results of drivers of neither team are left out.
     */
    @Transactional(readOnly = true)
    public int[] provisionalLegTotals(Race leg, UUID first, UUID second, List<RaceResult> provisional) {
        var scoring = leg.getMatchday().getPhase().getRaceScoring();
        if (scoring == null) return new int[]{0, 0};
        var lineups = lineupsOf(leg.getId());
        var firstResults = new ArrayList<RaceResult>();
        var secondResults = new ArrayList<RaceResult>();
        for (var result : provisional) {
            var lineup = lineups.containsKey(result.getDriver().getId()) ? lineups.get(result.getDriver().getId()) : registeredStart(leg, result.getDriver());
            if (isDriverInTeam(result, leg, first, lineup)) firstResults.add(result);
            else if (isDriverInTeam(result, leg, second, lineup)) secondResults.add(result);
        }
        var counted = new ArrayList<>(firstResults);
        counted.addAll(secondResults);
        calculatePoints(counted, scoring);
        return new int[]{firstResults.stream().mapToInt(RaceResult::getPointsTotal).reduce(0, ScoringService::addPoints),
                secondResults.stream().mapToInt(RaceResult::getPointsTotal).reduce(0, ScoringService::addPoints)};
    }

    private static int addPoints(int first, int second) {
        try { return Math.addExact(first, second); }
        catch (ArithmeticException failure) {
            throw new org.ctc.domain.exception.BusinessRuleException("Team race points exceed the supported integer range");
        }
    }

	/** The row a driver without one would get in this race by his registration, or null. */
	private static RaceLineup registeredStart(Race leg, Driver driver) {
		return driver.getSeasonDrivers().stream()
				.filter(registration -> registration.getSeason().getId().equals(leg.getMatchday().getSeason().getId())).findFirst()
				.flatMap(registration -> LineupTargetRules.fieldedAs(leg, registration.getTeam()))
				.map(team -> new RaceLineup(leg, driver, team)).orElse(null);
	}

	/**
	 * Checks if a driver belongs to the given team for a specific race.
	 * Uses RaceLineup (Source of Truth) with fallback to SeasonDriver for legacy data.
	 */
	public boolean isDriverInTeam(RaceResult result, UUID raceId, UUID teamId) {
		var lineup = raceLineupRepository.findByRaceIdAndDriverId(raceId, result.getDriver().getId());
		if (lineup.isPresent()) {
			return isDriverInTeam(result, null, teamId, lineup.get());
		}
		return isDriverInTeam(result, raceRepository.findById(raceId).orElse(null), teamId, null);
	}

	/** Like the lookup by race ID, for callers that hold the driver's lineup row of {@code race}, null when he has none. */
	public static boolean isDriverInTeam(RaceResult result, Race race, UUID teamId, RaceLineup lineup) {
		if (lineup != null) {
			UUID lineupTeamId = lineup.getTeam().getId();
			return lineupTeamId.equals(teamId)
					|| (lineup.getTeam().getParentTeam() != null
					&& lineup.getTeam().getParentTeam().getId().equals(teamId));
		}
		// Fallback for legacy data without RaceLineup — filter by current season.
		if (race == null || race.getMatchday() == null) {
			return false;
		}
		var seasonId = race.getMatchday().getSeason().getId();
		return result.getDriver().getSeasonDrivers().stream()
				.filter(sd -> sd.getSeason().getId().equals(seasonId))
				.anyMatch(sd -> sd.getTeam().getId().equals(teamId)
                        || sd.getTeam().getParentTeam() != null && sd.getTeam().getParentTeam().getId().equals(teamId));
	}
}
