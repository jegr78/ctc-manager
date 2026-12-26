package org.ctc.domain.service;

import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class DriverRankingService {

	private final RaceResultRepository raceResultRepository;
	private final SeasonDriverRepository seasonDriverRepository;
	private final SeasonPhaseService seasonPhaseService;
	private final RaceLineupRepository raceLineupRepository;
	private final RaceRepository raceRepository;

	/**
	 * Primary per-phase entry point.
	 *
	 * <p>Union-merges race results from both finders, each result once, to ensure PLAYOFF phases
	 * produce non-empty rankings:
	 * <ul>
	 *   <li>{@code findByRaceMatchdayPhaseId} — REGULAR matchday-linked races</li>
	 *   <li>{@code findByRacePlayoffMatchupRoundPlayoffPhaseId} — PLAYOFF matchup-linked races</li>
	 * </ul>
	 *
	 * <p>Team attribution for the per-phase ranking uses RaceLineup (Source of Truth per CLAUDE.md).
	 */
	@Transactional(readOnly = true)
	public List<DriverRanking> calculateRankingForPhase(UUID phaseId) {
		return calculateRankingForPhase(phaseId, matchday -> true);
	}

	/** The ranking of the matchday's phase including the matchday, without later ones. */
	@Transactional(readOnly = true)
	public List<DriverRanking> calculateRankingThrough(Matchday matchday) {
		return calculateRankingForPhase(matchday.getPhase().getId(), StandingsService.upTo(matchday));
	}

	private List<DriverRanking> calculateRankingForPhase(UUID phaseId, Predicate<Matchday> counted) {
		var phase = seasonPhaseService.findById(phaseId);
		UUID seasonId = phase.getSeason().getId();

		// A playoff race hangs off a PLAYOFF matchday and its matchup, so both finders return it.
		List<RaceResult> all = new ArrayList<>(raceResultRepository.findByRaceMatchdayPhaseId(phaseId));
		Set<UUID> seen = all.stream().map(RaceResult::getId).filter(Objects::nonNull).collect(Collectors.toSet());
		for (RaceResult result : raceResultRepository.findByRacePlayoffMatchupRoundPlayoffPhaseId(phaseId)) {
			if (result.getId() == null || seen.add(result.getId())) {
				all.add(result);
			}
		}
		all.removeIf(result -> result.getRace().getMatchday() != null && !counted.test(result.getRace().getMatchday()));

		var playedRaces = playedRaces(all.stream());
		raceRepository.findWithResultsByIdIn(playedRaces);
		var attribution = attribution(seasonId, playedRaces);
		// Accumulate per driver
		Map<UUID, DriverRanking> rankingMap = new LinkedHashMap<>();
		for (RaceResult result : all) {
            if (!WalkoverScoring.countsForDriverStatistics(result)) continue;
			UUID driverId = result.getDriver().getId();
			DriverRanking ranking = rankingMap.computeIfAbsent(driverId, id -> {
				Team team = attribution.team(driverId, result.getRace().getId());
				return new DriverRanking(result.getDriver(), team);
			});
			ranking.addResult(result);
			if (attribution.lineups().isGuest(result)) {
				ranking.markGuestAppearance();
			}
		}

		List<DriverRanking> rankings = new ArrayList<>(rankingMap.values());
		sortRankings(rankings);
		log.debug("Calculated driver ranking for phase {}: {} drivers", phaseId, rankings.size());
		return rankings;
	}

	/**
	 * Season-wide aggregation across all specified phases. REGULAR + PLAYOFF + PLACEMENT
	 * results all contribute. Driver-team attribution uses the unified home-first /
	 * fallback-fielding policy: a rostered driver is attributed to their SeasonDriver team,
	 * a pure guest to the fielding RaceLineup team (sub-team rolled up to parent).
	 */
	@Transactional(readOnly = true)
	public List<DriverRanking> aggregateAcrossPhases(List<UUID> phaseIds, UUID seasonId) {
		Map<UUID, DriverRanking> rankingMap = new LinkedHashMap<>();
		var phaseRankings = phaseIds.stream().map(this::calculateRankingForPhase).toList();
		var attribution = attribution(seasonId, playedRaces(phaseRankings.stream().flatMap(List::stream)
				.flatMap(ranking -> ranking.getRaceResults().stream())));
		for (var rankingsOfPhase : phaseRankings) {
			for (DriverRanking phaseRanking : rankingsOfPhase) {
				UUID driverId = phaseRanking.getDriver().getId();
				rankingMap.computeIfAbsent(driverId, id -> {
					Team team = attribution.team(driverId, null);
					return new DriverRanking(phaseRanking.getDriver(), team);
				});
				// Merge phase results into season-wide ranking
				DriverRanking merged = rankingMap.get(driverId);
				phaseRanking.getRaceResults().forEach(merged::addResult);
				if (phaseRanking.isHasGuestAppearance()) {
					merged.markGuestAppearance();
				}
			}
		}

		List<DriverRanking> rankings = new ArrayList<>(rankingMap.values());
		sortRankings(rankings);
		log.debug("Aggregated driver ranking across {} phases of season {}: {} drivers",
				phaseIds.size(), seasonId, rankings.size());
		return rankings;
	}

	@Transactional(readOnly = true)
	public List<DriverRanking> calculateAlltimeRanking() {
		return calculateAlltimeRanking(
				raceResultRepository.findAll(),
				seasonDriverRepository.findAll());
	}

	/**
	 * Calculates alltime driver ranking restricted to the given season IDs.
	 * Used by the site generator to exclude Test seasons from public pages.
	 *
	 * <p>Aggregation includes PLAYOFF-matchup-linked race results, not just REGULAR-phase results,
	 * so multi-phase seasons reflect all races a driver competed in across every phase.
	 */
	@Transactional(readOnly = true)
	public List<DriverRanking> calculateAlltimeRanking(List<UUID> seasonIds) {
		return calculateAlltimeRanking(
				raceResultRepository.findByRaceMatchdaySeasonIdIn(seasonIds),
				seasonDriverRepository.findBySeasonIdIn(seasonIds));
	}

	private List<DriverRanking> calculateAlltimeRanking(List<RaceResult> results,
	                                                     List<SeasonDriver> allSeasonDrivers) {

		// For each driver, find their most recent team by year and number, resolved to parent
		Map<UUID, Team> driverTeamMap = allSeasonDrivers.stream()
				.collect(Collectors.groupingBy(sd -> sd.getDriver().getId()))
				.entrySet().stream()
				.collect(Collectors.toMap(
						Map.Entry::getKey,
						e -> e.getValue().stream()
								.max(Comparator.comparing((SeasonDriver sd) -> sd.getSeason(), Season.CHRONOLOGICAL))
								.map(sd -> sd.getTeam().getParentOrSelf())
								.orElse(null)));

		// Pure guests have no SeasonDriver row — backfill from their own in-scope fielding race
		// (deterministic: smallest race id), with sub-team→parent rollup. Scoping to a race that
		// is actually in `results` keeps the team in the same season set as the points.
		Map<UUID, UUID> guestRaceByDriver = new LinkedHashMap<>();
		for (RaceResult result : results) {
            if (!WalkoverScoring.countsForDriverStatistics(result)) continue;
			UUID driverId = result.getDriver().getId();
			if (driverTeamMap.containsKey(driverId)) {
				continue;
			}
			guestRaceByDriver.merge(driverId, result.getRace().getId(),
					(existing, candidate) -> existing.compareTo(candidate) <= 0 ? existing : candidate);
		}
		var playedRaces = playedRaces(results.stream());
		raceRepository.findWithResultsByIdIn(playedRaces);
		var lineups = lineups(playedRaces);
		guestRaceByDriver.forEach((driverId, raceId) -> lineups.of(driverId, raceId)
				.ifPresent(rl -> driverTeamMap.put(driverId, rl.getTeam().getParentOrSelf())));

		Map<UUID, DriverRanking> rankingMap = new LinkedHashMap<>();

		for (RaceResult result : results) {
            if (!WalkoverScoring.countsForDriverStatistics(result)) continue;
			UUID driverId = result.getDriver().getId();
			DriverRanking ranking = rankingMap.computeIfAbsent(driverId,
					id -> new DriverRanking(result.getDriver(), driverTeamMap.get(id)));
			ranking.addResult(result);
			if (lineups.isGuest(result)) {
				ranking.markGuestAppearance();
			}
		}

		List<DriverRanking> rankings = new ArrayList<>(rankingMap.values());
		sortRankings(rankings);

		log.debug("Calculated alltime driver ranking: {} drivers", rankings.size());
		return rankings;
	}

	private Attribution attribution(UUID seasonId, Set<UUID> playedRaces) {
		var rosterTeams = seasonDriverRepository.findBySeasonId(seasonId).stream()
				.collect(Collectors.toMap(sd -> sd.getDriver().getId(), sd -> sd.getTeam().getParentOrSelf()));
		return new Attribution(rosterTeams, lineups(playedRaces));
	}

	private Lineups lineups(Set<UUID> races) {
		return new Lineups(raceLineupRepository.findByRaceIdIn(races).stream()
				.collect(Collectors.groupingBy(rl -> rl.getDriver().getId())));
	}

	/**
	 * Unified team attribution of a season's rankings: home-first, then fallback fielding.
	 *
	 * <ul>
	 *   <li>A rostered driver is attributed to their {@code SeasonDriver} team (home-first).</li>
	 *   <li>A pure guest (no {@code SeasonDriver}) is attributed to the fielding {@code RaceLineup}
	 *       team of the given race, otherwise of any played race, because lineups of races without a
	 *       result are private.</li>
	 * </ul>
	 *
	 * <p>Sub-teams always roll up to their parent via {@link Team#getParentOrSelf()}.
	 */
	private record Attribution(Map<UUID, Team> rosterTeams, Lineups lineups) {

		/** The attributed parent team, or {@code null} if no roster or lineup exists; {@code raceId} may be null. */
		Team team(UUID driverId, UUID raceId) {
			var rostered = rosterTeams.get(driverId);
			if (rostered != null) {
				return rostered;
			}
			return lineups.of(driverId, raceId).map(rl -> rl.getTeam().getParentOrSelf())
					.orElseGet(() -> lineups.byDriver().getOrDefault(driverId, List.of()).stream()
							.map(rl -> rl.getTeam().getParentOrSelf())
							.min(Comparator.comparing(Team::getId))
							.orElse(null));
		}
	}

	private record Lineups(Map<UUID, List<RaceLineup>> byDriver) {

		Optional<RaceLineup> of(UUID driverId, UUID raceId) {
			return byDriver.getOrDefault(driverId, List.of()).stream()
					.filter(rl -> rl.getRace().getId().equals(raceId))
					.findFirst();
		}

		boolean isGuest(RaceResult result) {
			return of(result.getDriver().getId(), result.getRace().getId()).filter(RaceLineup::isGuest).isPresent();
		}
	}

	private static Set<UUID> playedRaces(Stream<RaceResult> results) {
		return results.map(result -> result.getRace().getId()).collect(Collectors.toSet());
	}

	private void sortRankings(List<DriverRanking> rankings) {
		rankings.sort(Comparator
				.comparing(DriverRanking::getTotalPoints, Comparator.reverseOrder())
				.thenComparing(DriverRanking::getRacesCount)
				.thenComparing(ranking -> ranking.getDriver().getPsnId(), String.CASE_INSENSITIVE_ORDER)
				.thenComparing(ranking -> ranking.getDriver().getId()));
	}

	public static class DriverRanking {
		private final Driver driver;
		private final Team team;
		private int totalPoints;
		private int totalRacePoints;
		private int totalQualiPoints;
		private int totalFlPoints;
		private int racesCount;
		private int bestPosition = Integer.MAX_VALUE;
		private boolean hasGuestAppearance;
		private final List<RaceResult> raceResults = new ArrayList<>();

		public DriverRanking(Driver driver, Team team) {
			this.driver = driver;
			this.team = team;
		}

		public void addResult(RaceResult result) {
			totalPoints += result.getPointsTotal();
			totalRacePoints += result.getPointsRace();
			totalQualiPoints += result.getPointsQuali();
			totalFlPoints += result.getPointsFl();
			racesCount++;
			if (result.shownOutcome() == RaceOutcome.FINISHED && result.getClassificationPosition() < bestPosition) {
				bestPosition = result.getClassificationPosition();
			}
			raceResults.add(result);
		}

		public void markGuestAppearance() {
			this.hasGuestAppearance = true;
		}

		public boolean isHasGuestAppearance() {
			return hasGuestAppearance;
		}

		public Driver getDriver() {
			return driver;
		}

		public Team getTeam() {
			return team;
		}

		public int getTotalPoints() {
			return totalPoints;
		}

		public int getTotalRacePoints() {
			return totalRacePoints;
		}

		public int getTotalQualiPoints() {
			return totalQualiPoints;
		}

		public int getTotalFlPoints() {
			return totalFlPoints;
		}

		public int getRacesCount() {
			return racesCount;
		}

		public int getBestPosition() {
			return bestPosition == Integer.MAX_VALUE ? 0 : bestPosition;
		}

        public String getBestPositionLabel() { return getBestPosition() == 0 ? "-" : "P" + getBestPosition(); }

		public double getAveragePoints() {
			return racesCount > 0 ? (double) totalPoints / racesCount : 0;
		}

		public List<RaceResult> getRaceResults() {
			return Collections.unmodifiableList(raceResults);
		}
	}
}
