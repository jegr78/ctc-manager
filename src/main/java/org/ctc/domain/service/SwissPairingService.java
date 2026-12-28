package org.ctc.domain.service;

import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class SwissPairingService {

	private final RaceRepository raceRepository;
	private final MatchRepository matchRepository;
	private final MatchdayRepository matchdayRepository;
	private final StandingsService standingsService;
	private final SeasonPhaseService seasonPhaseService;
	private final PhaseTeamRepository phaseTeamRepository;
	private final SeasonPhaseGroupRepository seasonPhaseGroupRepository;
	private final SeasonRepository seasonRepository;

	/**
	 * Generates the next Swiss round for the given phase and group.
	 *
	 * <p>Layout validation: LEAGUE requires {@code groupId=null}; GROUPS requires non-null groupId.
	 * Per-group isolation: each group tracks its own round counter and bye list.
	 */
	@Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
	public Matchday generateNextRound(UUID phaseId, UUID groupId) {
		var phase = seasonPhaseService.findById(phaseId);
		seasonRepository.findByIdForUpdate(phase.getSeason().getId())
				.orElseThrow(() -> new EntityNotFoundException("Season", phase.getSeason().getId()));
		validateLayoutAndGroupId(phase, groupId);

		if (phase.getFormat() != SeasonFormat.SWISS) {
			throw new IllegalArgumentException("Phase is not in Swiss format");
		}

		var matchdays = getMatchdaysForPhaseGroup(phaseId, groupId);
		int currentRound = matchdays.size();

		if (phase.getTotalRounds() != null && currentRound >= phase.getTotalRounds()) {
			throw new IllegalStateException("All rounds have been generated");
		}

		// Check that all races in the latest round have results
		if (!matchdays.isEmpty()) {
			var lastMatchday = matchdays.get(matchdays.size() - 1);
			var lastRaces = raceRepository.findByMatchdayId(lastMatchday.getId());
			if (!allPairingsDecided(lastRaces)) {
				throw new IllegalStateException("Current round has incomplete races");
			}
		}

		int roundNumber = currentRound + 1;
		int nextIndex;
        try { nextIndex=Math.addExact(matchdays.stream().mapToInt(Matchday::getSortIndex).max().orElse(0),1); }
        catch (ArithmeticException failure) { throw new org.ctc.domain.exception.BusinessRuleException("The matchday order is exhausted. Adjust ordering before adding a round."); }
        var matchday = new Matchday(phase, "Round " + roundNumber, nextIndex);
		SeasonPhaseGroup group = resolveGroup(groupId);
		if (group != null) {
			matchday.setGroup(group);
		}
		matchday = matchdayRepository.save(matchday);

		var rosterRows = groupId != null
				? phaseTeamRepository.findByPhaseIdAndGroupId(phaseId, groupId)
				: phaseTeamRepository.findByPhaseId(phaseId);
		List<Team> teams = rosterRows.stream().map(PhaseTeam::getTeam).toList();

		List<Race> pairings;

		if (currentRound == 0) {
			var teamsMutable = new ArrayList<>(teams);
			pairings = generateFirstRoundPairings(matchday, teamsMutable);
		} else {
			var teamsMutable = new ArrayList<>(teams);
			pairings = generateSubsequentRoundPairings(matchday, teamsMutable, phaseId, groupId, phase.getSeason());
		}

		for (Race race : pairings) {
			raceRepository.save(race);
		}

		log.info("Generated Swiss round {} for phase {} group {}: {} races",
				roundNumber, phaseId, groupId, pairings.size());
		return matchday;
	}

	/**
	 * Returns the set of team IDs that have already received a bye in this phase/group; a replaced team's
	 * bye counts for its successor.
	 *
	 * <p>Per-group isolation — only byes from races in this group's matchdays are considered.
	 */
	public Set<UUID> getByeTeams(UUID phaseId, UUID groupId) {
		var phase = seasonPhaseService.findById(phaseId);
		validateLayoutAndGroupId(phase, groupId);
		var matchdays = getMatchdaysForPhaseGroup(phaseId, groupId);
		var successionMap = phase.getSeason().buildSuccessionMap();
		Set<UUID> byeTeams = new HashSet<>();
		for (var md : matchdays) {
			List<Race> races = raceRepository.findByMatchdayId(md.getId());
			races.stream()
					.filter(Race::isBye)
					.map(r -> successionMap.getOrDefault(r.getHomeTeam().getId(), r.getHomeTeam().getId()))
					.forEach(byeTeams::add);
		}
		return byeTeams;
	}

	/**
	 * Returns the current round number (= number of matchdays generated) for this phase/group.
	 *
	 * <p>Per-group isolation — counts only matchdays belonging to this group.
	 */
	public int getCurrentRound(UUID phaseId, UUID groupId) {
		var phase = seasonPhaseService.findById(phaseId);
		validateLayoutAndGroupId(phase, groupId);
		return getMatchdaysForPhaseGroup(phaseId, groupId).size();
	}

	/**
	 * Returns true if the current (last) round for this phase/group is complete, i.e. all
	 * races have results or the round doesn't exist yet.
	 *
	 * <p>Per-group isolation — only inspects this group's matchdays.
	 */
	public boolean isCurrentRoundComplete(UUID phaseId, UUID groupId) {
		var phase = seasonPhaseService.findById(phaseId);
		validateLayoutAndGroupId(phase, groupId);
		var matchdays = getMatchdaysForPhaseGroup(phaseId, groupId);
		if (matchdays.isEmpty()) {
			return true;
		}

		var lastMatchday = matchdays.get(matchdays.size() - 1);
		var lastRaces = raceRepository.findByMatchdayId(lastMatchday.getId());
		return allPairingsDecided(lastRaces);
	}

	/** The state of a schedule all teams share; groups advance on their own, so a phase with groups has none. */
	public Optional<Progress> progress(UUID phaseId) {
		var phase = seasonPhaseService.findById(phaseId);
		if (phase.getLayout() == PhaseLayout.GROUPS) {
			return Optional.empty();
		}
		int round = getCurrentRound(phaseId, null);
		var planned = phase.getTotalRounds();
		return Optional.of(new Progress(round, planned,
				(planned == null || round < planned) && isCurrentRoundComplete(phaseId, null)));
	}

	public record Progress(int currentRound, Integer totalRounds, boolean canGenerateNext) {
	}

	private static boolean allPairingsDecided(List<Race> races) {
		var legsByMatch = races.stream()
				.filter(race -> race.getMatch() != null)
				.collect(Collectors.groupingBy(race -> race.getMatch().getId()));
		return legsByMatch.values().stream().allMatch(legs -> isDecided(legs.getFirst().getMatch(), legs))
				&& races.stream().filter(race -> race.getMatch() == null)
						.allMatch(race -> race.isBye() || !race.getResults().isEmpty());
	}

	/**
	 * A bye, a walkover, results on every leg, or a quick score without any leg results decides a
	 * pairing, as in the standings.
	 */
	private static boolean isDecided(Match match, List<Race> legs) {
		if (match.isBye() || match.getWalkoverTeam() != null) {
			return true;
		}
		if (legs.stream().noneMatch(leg -> leg.getResults().isEmpty())) {
			return true;
		}
		return legs.stream().allMatch(leg -> leg.getResults().isEmpty())
				&& match.getHomeScore() != null && match.getAwayScore() != null;
	}

	private List<Matchday> getMatchdaysForPhaseGroup(UUID phaseId, UUID groupId) {
		return groupId != null
				? matchdayRepository.findByPhaseIdAndGroupIdOrderBySortIndexAsc(phaseId, groupId)
				: matchdayRepository.findByPhaseIdOrderBySortIndexAsc(phaseId);
	}

	private SeasonPhaseGroup resolveGroup(UUID groupId) {
		if (groupId == null) {
			return null;
		}
		return seasonPhaseGroupRepository.findById(groupId)
				.orElseThrow(() -> new EntityNotFoundException("SeasonPhaseGroup", groupId));
	}

	/**
	 * Layout validation: LEAGUE requires groupId=null; GROUPS requires a non-null groupId of this phase.
	 */
	private void validateLayoutAndGroupId(SeasonPhase phase, UUID groupId) {
		if (phase.getLayout() == PhaseLayout.LEAGUE && groupId != null) {
			throw new IllegalArgumentException("LEAGUE layout requires groupId=null, got: " + groupId);
		}
		if (phase.getLayout() == PhaseLayout.GROUPS && groupId == null) {
			throw new IllegalArgumentException("GROUPS layout requires non-null groupId");
		}
		if (groupId != null && !resolveGroup(groupId).getPhase().getId().equals(phase.getId())) {
			throw new IllegalArgumentException("Group does not belong to this phase: " + groupId);
		}
	}

	private List<Race> generateFirstRoundPairings(Matchday matchday, List<Team> teams) {
		Collections.shuffle(teams);
		return createPairingsFromOrder(matchday, teams);
	}

	private List<Race> generateSubsequentRoundPairings(Matchday matchday, List<Team> teams,
	                                                    UUID phaseId, UUID groupId, Season season) {
		var ranking = standingsService.officialStandings(phaseId, groupId).stream()
				.map(standing -> standing.getTeam().getId()).toList();
		// The standings leave out teams without a played match, so those rank last.
		teams.sort(Comparator.comparingInt(team -> ranking.contains(team.getId())
				? ranking.indexOf(team.getId()) : ranking.size()));

		Map<UUID, UUID> successionMap = season.buildSuccessionMap();

		var played = getMatchdaysForPhaseGroup(phaseId, groupId).stream()
				.flatMap(md -> raceRepository.findByMatchdayId(md.getId()).stream()).toList();

		// Get played opponents for each team (resolved through succession) — per phase/group scope
		Map<UUID, Set<UUID>> playedOpponents = getPlayedOpponents(played, successionMap);

		Set<UUID> byeTeamIds = getByeTeams(phaseId, groupId);

		var homeSides = SwissHomeSides.of(played, successionMap);

		return createSwissPairings(matchday, teams, playedOpponents, byeTeamIds, homeSides);
	}

	private List<Race> createSwissPairings(Matchday matchday, List<Team> teams,
	                                       Map<UUID, Set<UUID>> playedOpponents,
	                                       Set<UUID> byeTeams, SwissHomeSides homeSides) {
		List<Race> pairings = new ArrayList<>();
		List<Team> unpaired = new ArrayList<>(teams);

		// Handle bye for odd number of teams
		if (unpaired.size() % 2 != 0) {
			Team byeTeam = selectByeTeam(unpaired, byeTeams);
			unpaired.remove(byeTeam);
			pairings.addAll(createLegs(matchday, byeTeam, null, true));
		}

		for (var pair : pair(unpaired, playedOpponents, matchday.getPhase().getSeason())) {
			if (playedOpponents.getOrDefault(pair.first().getId(), Set.of()).contains(pair.second().getId())) {
				log.warn("Swiss pairing: forced rematch {} vs {}", pair.first().getShortName(), pair.second().getShortName());
			}
			boolean firstIsHome = homeSides.betterPlacedIsHome(pair.first(), pair.second());
			pairings.addAll(createLegs(matchday, firstIsHome ? pair.first() : pair.second(), firstIsHome ? pair.second() : pair.first(), false));
		}

		return pairings;
	}

	private record Pair(Team first, Team second) {
	}

	/**
	 * Pairs each team with the next one it has not met, or with the next one at all. A main team and its sub-team are no
	 * opponents, so an earlier choice gives way when only they would be left.
	 */
	private static List<Pair> pair(List<Team> teams, Map<UUID, Set<UUID>> played, Season season) {
		var barred = teams.stream().collect(Collectors.toMap(Team::getId, team -> teams.stream()
				.filter(other -> MainTeamRule.pairingRejection(season, team, other) != null).map(Team::getId).collect(Collectors.toSet())));
		return pair(teams, played, barred).orElseThrow(() -> new IllegalStateException(
				"No round is possible without a match between a main team and its sub-team. Correct the teams of the phase first."));
	}

	private static Optional<List<Pair>> pair(List<Team> teams, Map<UUID, Set<UUID>> played, Map<UUID, Set<UUID>> barred) {
		if (teams.isEmpty()) return Optional.of(List.of());
		// A team without any opponent left ends this choice at once instead of after every arrangement of the others.
		if (teams.stream().anyMatch(team -> teams.stream().allMatch(other -> other == team || barred.get(team.getId()).contains(other.getId())))) {
			return Optional.empty();
		}
		var first = teams.getFirst();
		var met = played.getOrDefault(first.getId(), Set.of());
		var opponents = teams.stream().skip(1).filter(team -> !barred.get(first.getId()).contains(team.getId()))
				.sorted(Comparator.comparing(team -> met.contains(team.getId()))).toList();
		for (var opponent : opponents) {
			var rest = pair(teams.stream().filter(team -> team != first && team != opponent).toList(), played, barred);
			if (rest.isPresent()) return Optional.of(Stream.concat(Stream.of(new Pair(first, opponent)), rest.get().stream()).toList());
		}
		return Optional.empty();
	}

	private Team selectByeTeam(List<Team> teams, Set<UUID> byeTeams) {
		// Select lowest-ranked team that hasn't had a bye yet
		for (int i = teams.size() - 1; i >= 0; i--) {
			if (!byeTeams.contains(teams.get(i).getId())) {
				return teams.get(i);
			}
		}
		// All teams had a bye already, pick the lowest-ranked
		return teams.get(teams.size() - 1);
	}

	private List<Race> createPairingsFromOrder(Matchday matchday, List<Team> teams) {
		List<Race> pairings = new ArrayList<>();

		// Handle bye for odd number
		if (teams.size() % 2 != 0) {
			Team byeTeam = teams.remove(teams.size() - 1);
			pairings.addAll(createLegs(matchday, byeTeam, null, true));
		}

		for (var pair : pair(teams, Map.of(), matchday.getPhase().getSeason())) {
			pairings.addAll(createLegs(matchday, pair.first(), pair.second(), false));
		}

		return pairings;
	}

	/**
	 * One race per configured leg of the phase, every even leg with home and away reversed; a bye
	 * gets a single race.
	 */
	private List<Race> createLegs(Matchday matchday, Team homeTeam, Team awayTeam, boolean bye) {
		var match = new Match(matchday, homeTeam, awayTeam);
		match.setBye(bye);
		match = matchRepository.save(match);
		int legs = bye ? 1 : Math.max(1, matchday.getPhase().getLegs());
		List<Race> races = new ArrayList<>();
		for (int leg = 0; leg < legs; leg++) {
			var race = new Race();
			race.setMatchday(matchday);
			race.setMatch(match);
			if (leg % 2 != 0) {
				race.setHomeTeamOverride(awayTeam);
				race.setAwayTeamOverride(homeTeam);
			}
			races.add(race);
		}
		return races;
	}

	/**
	 * Returns the opponents of each team in the given races, resolved through succession.
	 */
	private static Map<UUID, Set<UUID>> getPlayedOpponents(List<Race> races, Map<UUID, UUID> successionMap) {
		Map<UUID, Set<UUID>> opponents = new HashMap<>();
		for (Race race : races) {
			if (race.isBye() || race.getAwayTeam() == null) {
				continue;
			}
			UUID home = successionMap.getOrDefault(race.getHomeTeam().getId(), race.getHomeTeam().getId());
			UUID away = successionMap.getOrDefault(race.getAwayTeam().getId(), race.getAwayTeam().getId());
			opponents.computeIfAbsent(home, k -> new HashSet<>()).add(away);
			opponents.computeIfAbsent(away, k -> new HashSet<>()).add(home);
		}
		return opponents;
	}
}
