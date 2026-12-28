package org.ctc.domain.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.*;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.SeasonPhaseGroupRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class MatchdayGeneratorService {

	private static final Pattern GENERATED = Pattern.compile("(?i)MD (\\d{1,3})");

	private final SeasonRepository seasonRepository;
	private final MatchdayRepository matchdayRepository;
	private final MatchService matchService;
	private final SeasonPhaseService seasonPhaseService;
	private final PhaseTeamRepository phaseTeamRepository;
	private final SeasonPhaseGroupRepository seasonPhaseGroupRepository;

	/**
	 * Generates the schedule of the given phase or of one of its groups. Groups share the matchdays "MD 1", "MD 2" and so on.
	 *
	 * <p>Layout validation:
	 * <ul>
	 *   <li>For {@code layout=LEAGUE}: {@code groupId} MUST be null — throws {@link IllegalArgumentException} if not.</li>
	 *   <li>For {@code layout=GROUPS}: {@code groupId} MUST be non-null — throws {@link IllegalArgumentException} if null.</li>
	 * </ul>
	 *
	 * <p>Teams are sourced from {@link PhaseTeamRepository} (not {@code season.getEligibleTeams()}).
	 *
	 * <p>Runs READ_COMMITTED to see matchdays that a parallel call created while this one waited for the season lock.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public void generate(UUID phaseId, UUID groupId, int numberOfRounds, boolean homeAndAway) {
		var phase = seasonPhaseService.findById(phaseId);
		seasonRepository.findByIdForUpdate(phase.getSeason().getId())
				.orElseThrow(() -> new EntityNotFoundException("Season", phase.getSeason().getId()));

		if (phase.getLayout() == PhaseLayout.LEAGUE && groupId != null) {
			throw new IllegalArgumentException(
					"LEAGUE layout requires groupId=null, got: " + groupId);
		}
		if (phase.getLayout() == PhaseLayout.GROUPS && groupId == null) {
			throw new IllegalArgumentException(
					"GROUPS layout requires non-null groupId");
		}
		if (groupId != null && !seasonPhaseGroupRepository.findById(groupId)
				.orElseThrow(() -> new EntityNotFoundException("SeasonPhaseGroup", groupId))
				.getPhase().getId().equals(phaseId)) {
			throw new IllegalArgumentException("Group does not belong to this phase: " + groupId);
		}

		if (phase.getFormat() == SeasonFormat.SWISS) {
			throw new IllegalArgumentException(
					"Generator does not support Swiss format — use Swiss Rounds instead");
		}

		var matchdays = matchdayRepository.findByPhaseIdOrderBySortIndexAsc(phaseId);
		var groups = PhaseGroups.of(phase, phaseTeamRepository.findByPhaseId(phaseId));
		if (isScheduled(matchdays, groups, groupId)) {
			throw new IllegalStateException(groupId == null ? "Phase already has matchdays — delete them first"
					: "Group already has matches — delete them first");
		}

		var rosterRows = groupId != null
				? phaseTeamRepository.findByPhaseIdAndGroupId(phaseId, groupId)
				: phaseTeamRepository.findByPhaseId(phaseId);
		var teams = rosterRows.stream().map(PhaseTeam::getTeam).toList();
		if (teams.size() < 2) {
			throw new IllegalStateException("Need at least 2 teams to generate matchdays");
		}

		List<List<int[]>> rounds = circleMethod(teams.size(), numberOfRounds);

		var schedule = new ArrayList<>(rounds);
		if (homeAndAway) {
			schedule.addAll(returnRounds(rounds));
		}
		var known = new ArrayList<>(matchdays);
		int previousOrder = 0;
		for (int number = 1; number <= schedule.size(); number++) {
			var matchday = matchday(phase, known, number, previousOrder);
			createMatchesForRound(matchday, schedule.get(number - 1), teams);
			previousOrder = matchday.getSortIndex();
		}

		log.info("Generated {} matchdays for phase {} group {}", schedule.size(), phaseId, groupId);
	}

	private static boolean isScheduled(List<Matchday> matchdays, PhaseGroups groups, UUID groupId) {
		return groupId == null ? !matchdays.isEmpty()
				: matchdays.stream().flatMap(matchday -> matchday.getMatches().stream()).anyMatch(match -> groups.contains(match, groupId));
	}

	/**
	 * Whether the generator page can create a schedule for this phase, or for the group if one is given. The page serves the
	 * regular phase only.
	 */
	@Transactional(readOnly = true)
	public boolean canGenerate(UUID phaseId, UUID groupId) {
		var phase = seasonPhaseService.findById(phaseId);
		if (phase.getPhaseType() != PhaseType.REGULAR || phase.getFormat() == SeasonFormat.SWISS) {
			return false;
		}
		if (phase.getLayout() == PhaseLayout.GROUPS) {
			return generatorGroups(phase).stream().anyMatch(group -> group.open() && (groupId == null || groupId.equals(group.id())));
		}
		return groupId == null && phaseTeamRepository.findByPhaseId(phaseId).size() >= 2
				&& matchdayRepository.findByPhaseIdOrderBySortIndexAsc(phaseId).isEmpty();
	}

	/** A new matchday takes a free sort order between those of the rounds before and after it; stored ones never change. */
	private Matchday matchday(SeasonPhase phase, List<Matchday> known, int number, int previousOrder) {
		var label = "MD " + number;
		return known.stream().filter(matchday -> matchday.getLabel().strip().equalsIgnoreCase(label)).findFirst()
				.orElseGet(() -> {
					var created = matchdayRepository.save(new Matchday(phase, label, freeOrder(known, number, previousOrder)));
					known.add(created);
					return created;
				});
	}

	private static int freeOrder(List<Matchday> known, int number, int previousOrder) {
		var taken = known.stream().map(Matchday::getSortIndex).collect(Collectors.toSet());
		var later = known.stream().filter(matchday -> roundNumber(matchday) > number && matchday.getSortIndex() > previousOrder)
				.min(Comparator.comparingInt(Matchday::getSortIndex));
		int end = later.map(Matchday::getSortIndex).orElse(Integer.MAX_VALUE);
		int start = Math.max(number, previousOrder + 1);
		return IntStream.range(start, end).filter(order -> !taken.contains(order)).boxed().findFirst()
				.or(() -> IntStream.range(previousOrder + 1, Math.min(start, end)).filter(order -> !taken.contains(order)).boxed().findFirst())
				.orElseThrow(() -> new IllegalStateException("MD %d needs a free sort order between %s and %s (%d). Change the sort order of a matchday first"
						.formatted(number, number == 1 ? "the start (0)" : "MD %d (%d)".formatted(number - 1, previousOrder), later.orElseThrow().getLabel(), end)));
	}

	/** The number of a matchday named by the generator, else 0. */
	private static int roundNumber(Matchday matchday) {
		var name = GENERATED.matcher(matchday.getLabel().strip());
		return name.matches() ? Integer.parseInt(name.group(1)) : 0;
	}

	@Transactional(readOnly = true)
	public GeneratorFormData getFormData(UUID seasonId) {
		var season = seasonRepository.findById(seasonId)
				.orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
		var phase = seasonPhaseService.findRegularPhase(seasonId);
		int n = phaseTeamRepository.findByPhaseId(phase.getId()).size();
		return new GeneratorFormData(season, phase, n, optimalRounds(n), generatorGroups(phase));
	}

	private List<GeneratorGroup> generatorGroups(SeasonPhase phase) {
		var matchdays = matchdayRepository.findByPhaseIdOrderBySortIndexAsc(phase.getId());
		var groups = PhaseGroups.of(phase, phaseTeamRepository.findByPhaseId(phase.getId()));
		return seasonPhaseGroupRepository.findByPhaseIdOrderBySortIndex(phase.getId()).stream()
				.map(group -> {
					int count = phaseTeamRepository.findByPhaseIdAndGroupId(phase.getId(), group.getId()).size();
					return new GeneratorGroup(group.getId(), group.getName(), count, optimalRounds(count),
							count >= 2 && !isScheduled(matchdays, groups, group.getId()));
				}).toList();
	}

	private int optimalRounds(int teamCount) {
		return teamCount < 2 ? 0 : (teamCount % 2 == 0 ? teamCount - 1 : teamCount);
	}

	/**
	 * Circle method for a round robin: the first seat stays, the others move on by one seat each round. The seats of a
	 * pair alternate between home and away, so a team changes sides almost every round and its home and away matches
	 * never differ by more than one. With an odd number of teams the first seat stays empty and its opponent has a bye.
	 *
	 * @return the rounds as lists of [home, away] indexes, away is -1 for a bye
	 */
	static List<List<int[]>> circleMethod(int teamCount, int maxRounds) {
		boolean odd = teamCount % 2 != 0;
		int seats = odd ? teamCount + 1 : teamCount;
		int[] circle = new int[seats];
		for (int seat = 0; seat < seats; seat++) {
			circle[seat] = odd ? seat - 1 : seat;
		}

		List<List<int[]>> rounds = new ArrayList<>();
		for (int round = 0; round < Math.min(seats - 1, maxRounds); round++) {
			List<int[]> pairs = new ArrayList<>();
			for (int seat = 0; seat < seats / 2; seat++) {
				int team = circle[seat];
				int opponent = circle[seats - 1 - seat];
				boolean home = seat == 0 ? round % 2 == 0 : seat % 2 != 0;
				if (team == -1) {
					pairs.add(new int[]{opponent, -1});
				} else {
					pairs.add(home ? new int[]{team, opponent} : new int[]{opponent, team});
				}
			}
			rounds.add(pairs);

			int last = circle[seats - 1];
			System.arraycopy(circle, 1, circle, 2, seats - 2);
			circle[1] = last;
		}
		return rounds;
	}

	/**
	 * The same matches with turned sides. After an odd number of rounds the return of round 1 comes last, otherwise a
	 * team could have three matches in a row on one side.
	 */
	static List<List<int[]>> returnRounds(List<List<int[]>> rounds) {
		var turned = new ArrayList<>(rounds.stream()
				.map(round -> round.stream().map(pair -> pair[1] == -1 ? pair : new int[]{pair[1], pair[0]}).toList()).toList());
		if (rounds.size() % 2 != 0) {
			Collections.rotate(turned, -1);
		}
		return turned;
	}

	private void createMatchesForRound(Matchday matchday, List<int[]> pairs, List<Team> teams) {
		for (int[] pair : pairs) {
			if (pair[1] == -1) {
				matchService.createMatchWithLegs(matchday, teams.get(pair[0]), null, true);
			} else {
				matchService.createMatchWithLegs(matchday, teams.get(pair[0]), teams.get(pair[1]), false);
			}
		}
	}

	/**
	 * Form data for the matchday generator UI. Carries both {@link Season} and
	 * {@link SeasonPhase} for template compatibility.
	 */
	public record GeneratorFormData(Season season, SeasonPhase phase, int teamCount, int optimalRounds,
	                                List<GeneratorGroup> groups) {

		/** The requested group, else the first that has no schedule yet. */
		public Optional<GeneratorGroup> suggestedGroup(UUID requested) {
			return groups.stream().filter(group -> group.id().equals(requested)).findFirst()
					.or(() -> groups.stream().filter(GeneratorGroup::open).findFirst())
					.or(() -> groups.stream().findFirst());
		}
	}

	/** {@code open} means that a schedule can be generated. */
	public record GeneratorGroup(UUID id, String name, int teamCount, int optimalRounds, boolean open) {
	}
}
