package org.ctc.domain.service;

import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.*;
import org.ctc.discord.model.DiscordPost;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class StandingsService {

	private final MatchRepository matchRepository;
	private final SeasonRepository seasonRepository;
	private final SeasonPhaseService seasonPhaseService;
	private final PhaseTeamRepository phaseTeamRepository;
	private final RaceResultRepository raceResultRepository;
	private final SeasonTeamRepository seasonTeamRepository;
	private final PlayoffMatchupRepository playoffMatchupRepository;


	public MatchdayStalenessSnapshot snapshotMatchdayStaleness(Matchday matchday,
	                                                          DiscordPost matchdayResultsPost,
	                                                          DiscordPost powerRankingsPost,
	                                                          DiscordPost matchdayPairingsPost,
	                                                          DiscordPost matchdaySchedulePost) {
		boolean matchdayResultsStale = matchdayResultsPost != null
				&& isMatchdayResultsStale(matchday, matchdayResultsPost);
		boolean powerRankingsStale = powerRankingsPost != null
				&& isPowerRankingsStale(matchday.getSeason(), powerRankingsPost);
		boolean matchdayPairingsStale = matchdayPairingsPost != null
				&& isMatchdayPairingsStale(matchday, matchdayPairingsPost);
		boolean matchdayScheduleStale = matchdaySchedulePost != null
				&& isMatchdayScheduleStale(matchday, matchdaySchedulePost);
		return new MatchdayStalenessSnapshot(
				matchdayResultsStale, powerRankingsStale, matchdayPairingsStale, matchdayScheduleStale);
	}

	public boolean isMatchdayScheduleStale(Matchday matchday, DiscordPost post) {
		LocalDateTime postUpdated = post.getUpdatedAt();
		if (postUpdated == null) {
			return false;
		}
		LocalDateTime latest = null;
		for (Match match : matchday.getMatches()) {
			if (match.isBye()) {
				continue;
			}
			if (match.getUpdatedAt() != null && (latest == null || match.getUpdatedAt().isAfter(latest))) {
				latest = match.getUpdatedAt();
			}
			for (Race race : match.getRaces()) {
				if (race.getUpdatedAt() != null && (latest == null || race.getUpdatedAt().isAfter(latest))) {
					latest = race.getUpdatedAt();
				}
			}
		}
		return latest != null && latest.isAfter(postUpdated);
	}

	public boolean isMatchdayPairingsStale(Matchday matchday, DiscordPost post) {
		LocalDateTime postUpdated = post.getUpdatedAt();
		LocalDateTime matchdayUpdated = matchday.getUpdatedAt();
		if (postUpdated == null || matchdayUpdated == null) {
			return false;
		}
		return matchdayUpdated.isAfter(postUpdated);
	}

	public boolean isMatchdayResultsStale(Matchday matchday, DiscordPost post) {
		LocalDateTime postUpdated = post.getUpdatedAt();
		if (postUpdated == null) {
			return false;
		}
		return matchday.getMatches().stream()
				.flatMap(m -> m.getRaces().stream())
				.flatMap(r -> r.getResults().stream())
				.map(RaceResult::getUpdatedAt)
				.filter(Objects::nonNull)
				.max(LocalDateTime::compareTo)
				.map(latest -> latest.isAfter(postUpdated))
				.orElse(false);
	}

	public boolean isPowerRankingsStale(Season season, DiscordPost post) {
		LocalDateTime postUpdated = post.getUpdatedAt();
		if (postUpdated == null) {
			return false;
		}
		return seasonTeamRepository.findBySeasonId(season.getId()).stream()
				.map(SeasonTeam::getUpdatedAt)
				.filter(Objects::nonNull)
				.max(LocalDateTime::compareTo)
				.map(t -> t.isAfter(postUpdated))
				.orElse(false);
	}

	public record MatchdayStalenessSnapshot(
			boolean matchdayResultsStale,
			boolean powerRankingsStale,
			boolean matchdayPairingsStale,
			boolean matchdayScheduleStale) {}

	@Transactional(readOnly = true)
	public boolean hasNewerResultsSincePhaseScoped(UUID phaseId, LocalDateTime since) {
		if (since == null) {
			return false;
		}
		List<RaceResult> regular = raceResultRepository.findByRaceMatchdayPhaseId(phaseId);
		List<RaceResult> playoff = raceResultRepository.findByRacePlayoffMatchupRoundPlayoffPhaseId(phaseId);
		return Stream.concat(regular.stream(), playoff.stream())
				.map(RaceResult::getUpdatedAt)
				.filter(Objects::nonNull)
				.anyMatch(updatedAt -> updatedAt.isAfter(since));
	}

	/**
	 * Calculates standings for the given phase and optional group.
	 *
	 * <p>For {@code layout=LEAGUE}: {@code groupId} must be null (ignored if provided — returns empty
	 * list since no PhaseTeam rows match a non-null groupId for a LEAGUE phase).
	 *
	 * <p>For {@code layout=GROUPS} with {@code groupId=null}: returns a flat combined-view across all
	 * sub-groups, sorted by {@code points → pointDifference → pointsFor}. Each
	 * {@link TeamStanding#getGroup()} is set to the team's sub-group.
	 *
	 * <p>For {@code layout=GROUPS} with a non-null {@code groupId}: returns standings for that single
	 * group only.
	 */
	@Transactional(readOnly = true)
	public List<TeamStanding> calculateStandings(UUID phaseId, UUID groupId) {
		return calculateStandings(phaseId, groupId, matchday -> true);
	}

	private List<TeamStanding> calculateStandings(UUID phaseId, UUID groupId, Predicate<Matchday> counted) {
		return tableOf(phaseId, groupId, counted).standings();
	}

	/** Standings by points and difference with the matches they count. */
	private record Table(List<TeamStanding> standings, List<Match> matches, Map<UUID, UUID> successionMap) {}

	private Table tableOf(UUID phaseId, UUID groupId, Predicate<Matchday> counted) {
		var phase = seasonPhaseService.findById(phaseId);
		var matchScoring = phase.getMatchScoring();
		var raceScoring = phase.getRaceScoring();
		List<Match> matches = matchRepository.findByMatchdayPhaseId(phaseId).stream()
				.filter(match -> counted.test(match.getMatchday())).toList();

		// Source teams from PhaseTeam, optionally filtered by groupId
		List<PhaseTeam> rosterRows = groupId != null
				? phaseTeamRepository.findByPhaseIdAndGroupId(phaseId, groupId)
				: phaseTeamRepository.findByPhaseId(phaseId);

		Map<UUID, TeamStanding> standingsMap = new HashMap<>();
		for (PhaseTeam pt : rosterRows) {
			var ts = new TeamStanding(pt.getTeam());
			ts.setGroup(pt.getGroup());
			standingsMap.put(pt.getTeam().getId(), ts);
		}

		// Build succession map from the phase's season
		Map<UUID, UUID> successionMap = phase.getSeason().buildSuccessionMap();

		var groups = groupsOf(phase);
		List<Match> filteredMatches = groupId != null
				? matches.stream().filter(match -> groups.contains(match, groupId)).toList()
				: matches;

		for (Match match : filteredMatches) {
			processMatch(match, standingsMap, matchScoring, raceScoring, successionMap);
		}

		List<TeamStanding> standings = new ArrayList<>(standingsMap.values());
		standings.removeIf(s -> s.getPlayed() == 0);
		// Stable tiebreaker on Team.shortName ensures deterministic ordering for tied teams.
		// Without this, HashMap iteration order makes the public site standings.html non-byte-stable
		// across runs, breaking the byte-identity invariant of the static-site generator.
		standings.sort(Comparator
				.comparing(TeamStanding::getPoints, Comparator.reverseOrder())
				.thenComparing(TeamStanding::getPointDifference, Comparator.reverseOrder())
				.thenComparing(TeamStanding::getPointsFor, Comparator.reverseOrder())
				.thenComparing(s -> s.getTeam().getShortName()));

		log.debug("Calculated standings for phase {} group {}: {} teams", phaseId, groupId, standings.size());
		return new Table(standings, filteredMatches, successionMap);
	}

	/**
	 * Calculates standings with the Swiss tie-breaks: teams with equal points rank by their wins against
	 * each other, then by median Buchholz, then by {@code pointDifference → pointsFor}.
	 *
	 * <p>The combined view of a phase with groups carries both values but keeps the order of
	 * {@link #calculateStandings(UUID, UUID)}, because teams of different groups do not meet.
	 */
	@Transactional(readOnly = true)
	public List<TeamStanding> calculateSwissStandings(UUID phaseId, UUID groupId) {
		return calculateSwissStandings(phaseId, groupId, matchday -> true);
	}

	private List<TeamStanding> calculateSwissStandings(UUID phaseId, UUID groupId, Predicate<Matchday> counted) {
		var table = tableOf(phaseId, groupId, counted);
		var standings = table.standings();
		setSwissTieBreaks(table);
		if (groupId != null || seasonPhaseService.findById(phaseId).getLayout() != PhaseLayout.GROUPS) {
			standings.sort(Comparator
					.comparing(TeamStanding::getPoints, Comparator.reverseOrder())
					.thenComparing(TeamStanding::getWinsAgainstTied, Comparator.reverseOrder())
					.thenComparing(TeamStanding::getBuchholz, Comparator.reverseOrder())
					.thenComparing(TeamStanding::getPointDifference, Comparator.reverseOrder())
					.thenComparing(TeamStanding::getPointsFor, Comparator.reverseOrder())
					.thenComparing(s -> s.getTeam().getShortName()));
		}
		log.debug("Calculated standings with Swiss tie-breaks for phase {} group {}: {} teams",
				phaseId, groupId, standings.size());
		return standings;
	}

	/** Swiss league tables and single Swiss groups rank by the Swiss tie-breaks; a combined groups table cannot compare opponents. */
	public static boolean ranksBySwissTieBreaks(SeasonPhase phase, UUID groupId) {
		return phase.getFormat() == SeasonFormat.SWISS && (phase.getLayout() != PhaseLayout.GROUPS || groupId != null);
	}

	/** The published order of a phase or group; use it wherever a team's position matters. */
	@Transactional(readOnly = true)
	public List<TeamStanding> officialStandings(UUID phaseId, UUID groupId) {
		return officialStandings(phaseId, groupId, matchday -> true);
	}

	/** The published order of today; empty before the first result, byes alone make no table. */
	@Transactional(readOnly = true)
	public List<TeamStanding> standingsSoFar(UUID phaseId, UUID groupId) {
		return standingsAfterFirstResult(phaseId, groupId, matchday -> true);
	}

	/** The published order with which the matchday started; empty before the first result, byes alone make no table. */
	@Transactional(readOnly = true)
	public List<TeamStanding> standingsBefore(Matchday matchday, UUID groupId) {
		return standingsAfterFirstResult(matchday.getPhase().getId(), groupId,
				other -> other.getSortIndex() < matchday.getSortIndex());
	}

	/** The published order including the matchday, without later ones; empty before the first result. */
	@Transactional(readOnly = true)
	public List<TeamStanding> standingsThrough(Matchday matchday, UUID groupId) {
		return standingsAfterFirstResult(matchday.getPhase().getId(), groupId, upTo(matchday));
	}

	/** Matchdays up to and including this one; matchdays with the same sort order are one step. */
	static Predicate<Matchday> upTo(Matchday matchday) {
		return other -> other.getSortIndex() <= matchday.getSortIndex();
	}

	/**
	 * A table to show: after a matchday, or the current one, which has no matchday when later byes already count in it.
	 * {@code joined} are further matchdays of the same step, which other groups play on their own.
	 */
	public record MatchdayPage(Matchday matchday, List<Matchday> joined, String label, boolean current) {

		public MatchdayPage {
			joined = List.copyOf(joined);
		}

		public MatchdayPage(Matchday matchday, String label, boolean current) {
			this(matchday, List.of(), label, current);
		}

		public boolean shows(UUID matchdayId) {
			return matchday != null && matchday.getId().equals(matchdayId)
					|| joined.stream().anyMatch(other -> other.getId().equals(matchdayId));
		}
	}

	private static final Comparator<Matchday> CREATED = Comparator
			.comparing(Matchday::getCreatedAt, Comparator.nullsFirst(Comparator.<java.time.LocalDateTime>naturalOrder()))
			.thenComparing(Matchday::getId);

	/**
	 * The tables of a phase or group, one per step with a result of its own, in order; the last one is the current
	 * table. A bracket has none.
	 */
	@Transactional(readOnly = true)
	public List<MatchdayPage> matchdayPages(UUID phaseId, UUID groupId) {
		var phase = seasonPhaseService.findById(phaseId);
		if (phase.isBracket()) return List.of();
		var groups = groupsOf(phase);
		var matches = matchRepository.findByMatchdayPhaseId(phaseId).stream()
				.filter(match -> groupId == null || groups.contains(match, groupId)).toList();
		var steps = new TreeMap<Integer, Map<UUID, Matchday>>();
		matches.stream().filter(StandingsService::hasResult).map(Match::getMatchday)
				.forEach(matchday -> steps.computeIfAbsent(matchday.getSortIndex(), index -> new HashMap<>())
						.putIfAbsent(matchday.getId(), matchday));
		if (steps.isEmpty()) return List.of();
		boolean laterByes = matches.stream()
				.anyMatch(match -> match.isBye() && match.getMatchday().getSortIndex() > steps.lastKey());
		var pages = new ArrayList<MatchdayPage>();
		steps.forEach((index, step) -> {
			var matchdays = step.values().stream()
					.sorted(Comparator.comparing(Matchday::getLabelWithGroup).thenComparing(Matchday::getId)).toList();
			String label = matchdays.size() == 1 && groupId == null ? matchdays.getFirst().getLabelWithGroup()
					: matchdays.stream().map(Matchday::getLabel).distinct().collect(Collectors.joining(" / "));
			var byCreation = matchdays.stream().sorted(CREATED).toList();
			pages.add(new MatchdayPage(byCreation.getFirst(), byCreation.subList(1, byCreation.size()), label, !laterByes && index.equals(steps.lastKey())));
		});
		if (laterByes) pages.add(new MatchdayPage(null, "Current table", true));
		return pages;
	}

	private static boolean hasResult(Match match) {
		return !match.isBye() && (match.getWalkoverTeam() != null || match.getHomeScore() != null && match.getAwayScore() != null);
	}

	/** The name of the race's group, or null in a phase without groups. */
	@Transactional(readOnly = true)
	public String groupNameOf(Race race) {
		var group = groupsOf(race.getMatchday().getPhase()).of(race);
		return group == null ? null : group.getName();
	}

	/** Like {@link #groupNameOf(Race)} for a whole match. */
	@Transactional(readOnly = true)
	public String groupNameOf(Match match) {
		var group = groupsOf(match.getMatchday().getPhase()).of(match);
		return group == null ? null : group.getName();
	}

	/** The team's position in the race's group or phase with which the matchday started, or 0 without one. */
	@Transactional(readOnly = true)
	public int positionBefore(Race race, Team team) {
		var matchday = race.getMatchday();
		var phase = seasonPhaseService.findById(matchday.getPhase().getId());
		var group = groupsOf(phase).of(race);
		var ranked = standingsBefore(matchday, group != null ? group.getId() : null).stream()
				.map(standing -> standing.getTeam().getId()).toList();
		return ranked.indexOf(phase.getSeason().activeTeam(team).getId()) + 1;
	}

	/**
	 * The figures of a team in the regular phase with which the matchday started, or including the matchday. A
	 * matchday of another phase comes after the whole regular phase. A matchday of a bracket adds the wins and losses of
	 * the bracket matches so far, while the points stay. A replaced team has those of its successor.
	 */
	@Transactional(readOnly = true)
	public Optional<TeamStanding> standingAt(Matchday matchday, Team team, boolean includingMatchday) {
		var season = seasonPhaseService.findById(matchday.getPhase().getId()).getSeason();
		var regular = seasonPhaseService.findRegularPhase(season.getId());
		List<TeamStanding> table;
		if (!regular.getId().equals(matchday.getPhase().getId())) {
			table = standingsSoFar(regular.getId(), null);
		} else {
			table = includingMatchday ? standingsThrough(matchday, null) : standingsBefore(matchday, null);
		}
		var teamId = season.activeTeam(team).getId();
		var regularFigures = table.stream().filter(standing -> standing.getTeam().getId().equals(teamId)).findFirst();
		if (!matchday.getPhase().isBracket()) return regularFigures;
		var figures = new TeamStanding(season.activeTeam(team));
		regularFigures.ifPresent(figures::merge);
		var earlierBrackets = season.getPhases().stream().filter(phase -> phase.isBracket() && phase.getSortIndex() < matchday.getPhase().getSortIndex())
				.flatMap(phase -> playoffMatchupRepository.findByRoundPlayoffPhaseIdAndWinnerIsNotNull(phase.getId()).stream());
		var played = raceRepository.findByMatchdayId(matchday.getId()).stream().map(Race::getPlayoffMatchup).filter(Objects::nonNull)
				.filter(matchup -> BracketPath.playsIn(matchup, season, teamId)).collect(Collectors.toSet());
		Stream.concat(earlierBrackets, BracketPath.to(played, includingMatchday).stream()).filter(matchup -> matchup.getLoser() != null).forEach(matchup -> {
			if (season.activeTeam(matchup.getWinner()).getId().equals(teamId)) figures.addWin();
			else if (season.activeTeam(matchup.getLoser()).getId().equals(teamId)) figures.addLoss();
		});
		return Optional.of(figures);
	}

	private List<TeamStanding> standingsAfterFirstResult(UUID phaseId, UUID groupId, Predicate<Matchday> counted) {
		var groups = groupsOf(seasonPhaseService.findById(phaseId));
		boolean started = matchRepository.findByMatchdayPhaseId(phaseId).stream()
				.filter(match -> counted.test(match.getMatchday()))
				.filter(match -> groupId == null || groups.contains(match, groupId))
				.anyMatch(StandingsService::hasResult);
		return started ? officialStandings(phaseId, groupId, counted) : List.of();
	}

	private List<TeamStanding> officialStandings(UUID phaseId, UUID groupId, Predicate<Matchday> counted) {
		return ranksBySwissTieBreaks(seasonPhaseService.findById(phaseId), groupId)
				? calculateSwissStandings(phaseId, groupId, counted)
				: calculateStandings(phaseId, groupId, counted);
	}

	@Transactional(readOnly = true)
	public List<TeamStanding> calculateAlltimeStandings() {
		return calculateAlltimeStandings(seasonRepository.findAll());
	}

	/**
	 * Calculates alltime standings restricted to the given seasons.
	 * Used by the site generator to exclude Test seasons from public pages.
	 *
	 * <p>Aggregation spans ALL phases of each season (REGULAR + PLAYOFF + PLACEMENT). A bracket phase
	 * contributes each decided playoff matchup as one game, see {@link #playoffStandings(SeasonPhase)}.
	 */
	@Transactional(readOnly = true)
	public List<TeamStanding> calculateAlltimeStandings(List<Season> seasons) {
		Map<UUID, TeamStanding> alltimeMap = new HashMap<>();

		for (Season season : seasons) {
			for (SeasonPhase phase : seasonPhaseService.findAllPhases(season.getId())) {
				List<TeamStanding> phaseStandings = phase.isBracket()
						? playoffStandings(phase)
						: calculateStandings(phase.getId(), null);
				if (phaseStandings.isEmpty()) {
					continue;
				}

				for (TeamStanding standing : phaseStandings) {
					Team parentTeam = standing.getTeam().getParentOrSelf();
					TeamStanding alltime = alltimeMap.computeIfAbsent(
							parentTeam.getId(), id -> new TeamStanding(parentTeam));
					alltime.merge(standing);
				}
			}
		}

		List<TeamStanding> result = new ArrayList<>(alltimeMap.values());
		result.sort(Comparator
				.comparing(TeamStanding::getPoints, Comparator.reverseOrder())
				.thenComparing(TeamStanding::getPointDifference, Comparator.reverseOrder())
				.thenComparing(TeamStanding::getPointsFor, Comparator.reverseOrder())
				.thenComparing(s -> s.getTeam().getShortName()));

		log.debug("Calculated alltime standings: {} teams across {} seasons", result.size(), seasons.size());
		return result;
	}

	/**
	 * One game per decided playoff matchup. The declared winner takes the phase's win points and the
	 * loser its loss points, while points for and against stay the summed race points of all legs. A
	 * bye is a win with 0:0 race points. A walkover credits the regular walkover score once and gives
	 * the forfeiting team no match points. A replaced team's results count for its successor.
	 */
	private List<TeamStanding> playoffStandings(SeasonPhase phase) {
		var matchScoring = phase.getMatchScoring();
		var season = phase.getSeason();
		Map<UUID, TeamStanding> standings = new HashMap<>();
		for (PlayoffMatchup matchup : playoffMatchupRepository.findByRoundPlayoffPhaseIdAndWinnerIsNotNull(phase.getId())) {
			Team winnerTeam = season.activeTeam(matchup.getWinner());
			var winner = standings.computeIfAbsent(winnerTeam.getId(), id -> new TeamStanding(winnerTeam));
			winner.addWin();
			winner.addMatchPoints(pointsWin(matchScoring));
			boolean winnerIsTeam1 = matchup.getTeam1() != null && matchup.getWinner().getId().equals(matchup.getTeam1().getId());
			Team beaten = winnerIsTeam1 ? matchup.getTeam2() : matchup.getTeam1();
			if (matchup.isBye() || beaten == null) {
				continue;
			}
			Team loserTeam = season.activeTeam(beaten);
			var loser = standings.computeIfAbsent(loserTeam.getId(), id -> new TeamStanding(loserTeam));
			loser.addLoss();
			if (matchup.getWalkoverTeam() != null) {
				int walkoverScore = fullTeamRaceScore(phase.getRaceScoring());
				loser.setHasWalkover(true);
				loser.addPointsAgainst(walkoverScore);
				winner.addPointsFor(walkoverScore);
				continue;
			}
			loser.addMatchPoints(pointsLoss(matchScoring));
			int team1Points = matchup.getHomeScore() != null ? matchup.getHomeScore() : 0;
			int team2Points = matchup.getAwayScore() != null ? matchup.getAwayScore() : 0;
			winner.addPointsFor(winnerIsTeam1 ? team1Points : team2Points);
			winner.addPointsAgainst(winnerIsTeam1 ? team2Points : team1Points);
			loser.addPointsFor(winnerIsTeam1 ? team2Points : team1Points);
			loser.addPointsAgainst(winnerIsTeam1 ? team1Points : team2Points);
		}
		return List.copyOf(standings.values());
	}

	/**
	 * Sets both tie-break values from the matches of the table that have a result, each match once, so a
	 * rematch counts again and the races of a match do not. A bye has no opponent, so the median leaves it out.
	 */
	private void setSwissTieBreaks(Table table) {
		var byTeam = table.standings().stream()
				.collect(Collectors.toMap(standing -> standing.getTeam().getId(), Function.identity()));
		var opponentPoints = new HashMap<UUID, List<Integer>>();
		for (Match match : table.matches()) {
			if (!hasResult(match) || match.getAwayTeam() == null) {
				continue;
			}
			UUID homeId = resolveTeamId(match.getHomeTeam().getId(), table.successionMap());
			UUID awayId = resolveTeamId(match.getAwayTeam().getId(), table.successionMap());
			if (homeId.equals(awayId)) {
				continue;
			}
			var home = byTeam.get(homeId);
			var away = byTeam.get(awayId);
			if (home == null && match.getWalkoverTeam() == null) {
				continue;
			}
			opponentPoints.computeIfAbsent(homeId, id -> new ArrayList<>()).add(away == null ? 0 : away.getPoints());
			opponentPoints.computeIfAbsent(awayId, id -> new ArrayList<>()).add(home == null ? 0 : home.getPoints());
			if (home != null && away != null && home.getPoints() == away.getPoints()) {
				if (match.isHomeWinner()) home.addWinAgainstTied();
				if (match.isAwayWinner()) away.addWinAgainstTied();
			}
		}
		byTeam.forEach((id, standing) -> standing.setBuchholz(medianSum(opponentPoints.getOrDefault(id, List.of()))));
	}

	/** The sum without the highest and the lowest value; 0 for up to two values. */
	private static int medianSum(List<Integer> values) {
		return values.stream().sorted().skip(1).limit(Math.max(0, values.size() - 2)).mapToInt(Integer::intValue).sum();
	}

	public PhaseGroups groupsOf(SeasonPhase phase) {
		return PhaseGroups.of(phase, phaseTeamRepository.findByPhaseId(phase.getId()));
	}

	private void processMatch(Match match, Map<UUID, TeamStanding> standingsMap,
	                          MatchScoring matchScoring, RaceScoring raceScoring, Map<UUID, UUID> successionMap) {
		if (match.isBye()) {
			UUID homeId = resolveTeamId(match.getHomeTeam().getId(), successionMap);
			var homeStanding = standingsMap.get(homeId);
			if (homeStanding != null) {
				homeStanding.addWin();
				homeStanding.addMatchPoints(pointsWin(matchScoring));
			}
			return;
		}

		if (match.getWalkoverTeam() != null) {
			UUID forfeiterRaw = match.getWalkoverTeam().getId();
			UUID homeRaw = match.getHomeTeam().getId();
			UUID awayRaw = match.getAwayTeam() != null ? match.getAwayTeam().getId() : null;
			UUID forfeiterId = resolveTeamId(forfeiterRaw, successionMap);
			UUID opponentId = forfeiterRaw.equals(homeRaw)
					? (awayRaw != null ? resolveTeamId(awayRaw, successionMap) : null)
					: resolveTeamId(homeRaw, successionMap);
			int walkoverScore = fullTeamRaceScore(raceScoring);
			var forfeiterStanding = standingsMap.get(forfeiterId);
			if (forfeiterStanding != null) {
				forfeiterStanding.addLoss();
				forfeiterStanding.setHasWalkover(true);
				forfeiterStanding.addPointsAgainst(walkoverScore);
			}
			var opponentStanding = opponentId != null ? standingsMap.get(opponentId) : null;
			if (opponentStanding != null) {
				opponentStanding.addWin();
				opponentStanding.addMatchPoints(pointsWin(matchScoring));
				opponentStanding.addPointsFor(walkoverScore);
			}
			return;
		}

		if (match.getHomeScore() == null || match.getAwayScore() == null) {
			return;
		}

		int homeTotal = match.getHomeScore();
		int awayTotal = match.getAwayScore();

		UUID homeId = resolveTeamId(match.getHomeTeam().getId(), successionMap);
		UUID awayId = match.getAwayTeam() != null ? resolveTeamId(match.getAwayTeam().getId(), successionMap) : null;

		var homeStanding = standingsMap.get(homeId);
		var awayStanding = awayId != null ? standingsMap.get(awayId) : null;

		if (homeStanding == null) {
			return;
		}

		homeStanding.addPointsFor(homeTotal);
		homeStanding.addPointsAgainst(awayTotal);
		if (awayStanding != null) {
			awayStanding.addPointsFor(awayTotal);
			awayStanding.addPointsAgainst(homeTotal);
		}

		var outcome = match.outcome();
		if (outcome.isWinner(match.getHomeTeam())) {
			homeStanding.addWin();
			homeStanding.addMatchPoints(pointsWin(matchScoring));
			if (awayStanding != null) {
				awayStanding.addLoss();
				awayStanding.addMatchPoints(pointsLoss(matchScoring));
			}
		} else if (!outcome.isDraw()) {
			homeStanding.addLoss();
			homeStanding.addMatchPoints(pointsLoss(matchScoring));
			if (awayStanding != null) {
				awayStanding.addWin();
				awayStanding.addMatchPoints(pointsWin(matchScoring));
			}
		} else {
			homeStanding.addDraw();
			homeStanding.addMatchPoints(pointsDraw(matchScoring));
			if (awayStanding != null) {
				awayStanding.addDraw();
				awayStanding.addMatchPoints(pointsDraw(matchScoring));
			}
		}
	}

	// A phase without match scoring still counts its games but awards no match points.
	private static int pointsWin(MatchScoring matchScoring) {
		return matchScoring == null ? 0 : matchScoring.getPointsWin();
	}

	private static int pointsDraw(MatchScoring matchScoring) {
		return matchScoring == null ? 0 : matchScoring.getPointsDraw();
	}

	private static int pointsLoss(MatchScoring matchScoring) {
		return matchScoring == null ? 0 : matchScoring.getPointsLoss();
	}

	private UUID resolveTeamId(UUID teamId, Map<UUID, UUID> successionMap) {
		return successionMap.getOrDefault(teamId, teamId);
	}

    private int fullTeamRaceScore(RaceScoring raceScoring) {
        return WalkoverScoring.points(raceScoring);
    }

	public static class TeamStanding {
		private final Team team;
		private int wins;
		private int draws;
		private int losses;
		private int points;
		private int pointsFor;
		private int pointsAgainst;
		private int winsAgainstTied;
		private int buchholz;
		private boolean hasWalkover;
		private SeasonPhaseGroup group;

		public TeamStanding(Team team) {
			this.team = team;
		}

		public void addWin() {
			wins++;
		}

		public void addDraw() {
			draws++;
		}

		public void addLoss() {
			losses++;
		}

		public void addMatchPoints(int pts) {
			points += pts;
		}

		public void addPointsFor(int pts) {
			pointsFor += pts;
		}

		public void addPointsAgainst(int pts) {
			pointsAgainst += pts;
		}

		public void merge(TeamStanding other) {
			this.wins += other.wins;
			this.draws += other.draws;
			this.losses += other.losses;
			this.points += other.points;
			this.pointsFor += other.pointsFor;
			this.pointsAgainst += other.pointsAgainst;
			this.hasWalkover = this.hasWalkover || other.hasWalkover;
		}

		public Team getTeam() {
			return team;
		}

		public int getWins() {
			return wins;
		}

		public int getDraws() {
			return draws;
		}

		public int getLosses() {
			return losses;
		}

		public int getPlayed() {
			return wins + draws + losses;
		}

		public int getPoints() {
			return points;
		}

		public int getPointsFor() {
			return pointsFor;
		}

		public int getPointsAgainst() {
			return pointsAgainst;
		}

		public int getPointDifference() {
			return pointsFor - pointsAgainst;
		}

		/** The difference with its sign, as tables and graphics show it. */
		public String getPointDifferenceLabel() {
			return (getPointDifference() > 0 ? "+" : "") + getPointDifference();
		}

		public String getPointsRatio() {
			return pointsFor + ":" + pointsAgainst;
		}

		/** Matches won against teams with equal points, the first tie-break of a Swiss table. */
		public int getWinsAgainstTied() {
			return winsAgainstTied;
		}

		public void addWinAgainstTied() {
			winsAgainstTied++;
		}

		/** The sum of the opponents' points without the highest and the lowest, the second tie-break of a Swiss table. */
		public int getBuchholz() {
			return buchholz;
		}

		public void setBuchholz(int buchholz) {
			this.buchholz = buchholz;
		}

		public boolean isHasWalkover() {
			return hasWalkover;
		}

		public void setHasWalkover(boolean hasWalkover) {
			this.hasWalkover = hasWalkover;
		}

		/** Nullable — null for LEAGUE-layout phases, set to team's sub-group for GROUPS-layout. */
		public SeasonPhaseGroup getGroup() {
			return group;
		}

		public void setGroup(SeasonPhaseGroup group) {
			this.group = group;
		}

		public String getMatchRecord() {
			return wins + " - " + losses + " - " + draws;
		}
	}
}
