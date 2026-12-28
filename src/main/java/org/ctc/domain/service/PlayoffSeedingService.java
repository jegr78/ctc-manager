package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import java.util.*;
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
 * Service for playoff seeding logic: auto-seeding, manual seed assignment, and seed number persistence.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PlayoffSeedingService {

	/** Three digits still fit the graphics. */
	public static final int HIGHEST_SEED = 199;

	private final PlayoffRepository playoffRepository;
	private final PlayoffMatchupRepository playoffMatchupRepository;
	private final PlayoffSeedRepository playoffSeedRepository;
	private final TeamRepository teamRepository;
	private final PlayoffBracketViewService playoffBracketViewService;
	private final EntityManager entityManager;
	private final SeasonPhaseService seasonPhaseService;
	private final StandingsService standingsService;
	private final PhaseTeamRepository phaseTeamRepository;
	private final RaceRepository raceRepository;
    private final PlayoffCarSelectionService carSelections;

	/** Fills or empties one slot; the result names the former pair when its stream link and streamer went. */
	@Transactional
	public Optional<String> seedTeam(UUID matchupId, UUID teamId, int slot) {
		PlayoffMatchup matchup = playoffMatchupRepository.findById(matchupId)
				.orElseThrow(() -> new EntityNotFoundException("PlayoffMatchup", matchupId));
        var playoff = matchup.getRound().getPlayoff();
        carSelections.lock(playoff);
        requireSeedingOpen(playoff.getId());
        if (slot != 1 && slot != 2) throw new IllegalArgumentException("Slot must be 1 or 2, got: " + slot);
        var team = teamId == null ? null : findTeam(teamId);
        var change = new PlayoffCarSelectionService.Participants(matchup,
                slot == 1 ? team : matchup.getTeam1(), slot == 2 ? team : matchup.getTeam2());
        requireNameable(playoff, List.of(change));
        carSelections.requireValid(playoff, List.of(change));
        var withoutBroadcast = carSelections.seat(change);
		playoffMatchupRepository.save(matchup);
		return withoutBroadcast;
	}

	@Transactional(readOnly = true)
	public SeedingData getSeedingData(UUID playoffId) {
		var playoff = playoffRepository.findById(playoffId)
				.orElseThrow(() -> new EntityNotFoundException("Playoff", playoffId));
		var bracket = playoffBracketViewService.getBracketView(playoffId);

		var firstRound = playoff.getRounds().stream()
				.filter(r -> r.getRoundIndex() == 0)
				.findFirst().orElseThrow(() -> new EntityNotFoundException("PlayoffRound", "index=0"));

		Map<UUID, Team> teamMap = new LinkedHashMap<>();
		for (Team team : playoff.getSeason().getTeams()) {
			teamMap.putIfAbsent(team.getId(), team);
		}
		Set<UUID> seededTeamIds = firstRound.getMatchups().stream()
				.flatMap(m -> {
					var ids = new ArrayList<UUID>();
					if (m.getTeam1() != null) {
						ids.add(m.getTeam1().getId());
					}
					if (m.getTeam2() != null) {
						ids.add(m.getTeam2().getId());
					}
					return ids.stream();
				})
				.collect(Collectors.toSet());

		var stored = playoffSeedRepository.findByPlayoffId(playoffId);
		var seedNumbers = BracketSeeds.numbers(playoff.getSeason(), stored);
		var numbered = stored.stream().map(seed -> seed.getTeam().getId()).collect(Collectors.toSet());
		var holders = placeHolders(playoff.getSeason());
		var teams = teamMap.values().stream().filter(team -> seededTeamIds.contains(team.getId()) || numbered.contains(team.getId())
				|| !MainTeamRule.isOnlyRegistered(playoff.getSeason(), team, holders)).toList();

		return new SeedingData(playoff, bracket, firstRound, teams, seededTeamIds, seedNumbers,
				isSeedingFrozen(playoffId), regularPlaces(playoff.getSeason()));
	}

	/**
	 * The place of each team in the official regular season table, by team ID. Teams that only their name separates in a table of several
	 * groups share a place.
	 */
	private Map<UUID, Integer> regularPlaces(Season season) {
		var regular = seasonPhaseService.findByType(season.getId(), PhaseType.REGULAR).orElse(null);
		if (regular == null) return Map.of();
		var table = standingsService.standingsSoFar(regular.getId(), null);
		var places = new HashMap<UUID, Integer>();
		for (int i = 0; i < table.size(); i++) {
			boolean shared = i > 0 && regular.getLayout() == PhaseLayout.GROUPS && sameRecord(table.get(i - 1), table.get(i));
			places.put(table.get(i).getTeam().getId(), shared ? places.get(table.get(i - 1).getTeam().getId()) : i + 1);
		}
		var byTeam = new HashMap<UUID, Integer>();
		for (var team : season.getTeams()) {
			var place = places.get(season.activeTeam(team).getId());
			if (place != null) byTeam.put(team.getId(), place);
		}
		return byTeam;
	}

	private static boolean sameRecord(StandingsService.TeamStanding first, StandingsService.TeamStanding second) {
		return first.getPoints() == second.getPoints() && first.getPointDifference() == second.getPointDifference()
				&& first.getPointsFor() == second.getPointsFor();
	}

	/**
	 * Saves the seeding form: every submitted slot takes its team, and an empty slot is cleared.
	 * The seed numbers are replaced by the submitted ones, so an all-empty form removes them.
	 * Matchups whose teams stay turn if their better seed changed and nothing speaks against it.
	 * Once a matchup has results or a winner only the numbers can change: the teams must be the stored ones and every slot submitted.
	 * Throws IllegalArgumentException when a team would hold two slots of the first round, two teams one seed number or a number is
	 * out of range.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public SideChanges saveSeed(UUID playoffId, List<SeedEntry> seeds) {
        var playoff = playoffRepository.findById(playoffId)
                .orElseThrow(() -> new EntityNotFoundException("Playoff", playoffId));
        carSelections.lock(playoff);
        var planned = new LinkedHashMap<UUID, PlayoffCarSelectionService.Participants>();
        for (var entry : seeds) {
            var matchup = entry.matchupId() == null ? null : playoffMatchupRepository.findById(entry.matchupId()).orElse(null);
            if (matchup == null || !matchup.getRound().getPlayoff().getId().equals(playoffId)
                    || matchup.getRound().getRoundIndex() != 0) {
                throw new IllegalArgumentException("The seeding slot does not belong to this playoff");
            }
            if (entry.slot() != 1 && entry.slot() != 2) throw new IllegalArgumentException("Slot must be 1 or 2, got: " + entry.slot());
            var previous = planned.getOrDefault(matchup.getId(),
                    new PlayoffCarSelectionService.Participants(matchup, matchup.getTeam1(), matchup.getTeam2()));
            var team = entry.teamId() == null ? null : findTeam(entry.teamId());
            planned.put(matchup.getId(), new PlayoffCarSelectionService.Participants(matchup,
                    entry.slot() == 1 ? team : previous.team1(), entry.slot() == 2 ? team : previous.team2()));
        }
        requireCompleteIfFrozen(playoff, planned, seeds);
        requireDistinctTeams(playoff, planned);
        requireDistinctSeedNumbers(seeds);
        requireSeedRange(seeds.stream().map(SeedEntry::seedNumber).toList());
		Map<UUID, Integer> teamSeeds = new LinkedHashMap<>();
		for (var entry : seeds) {
			if (entry.teamId() != null && entry.seedNumber() != null) {
				teamSeeds.put(entry.teamId(), entry.seedNumber());
			}
		}
        var seedChange = new PlayoffCarSelectionService.Seeds(BracketSeeds.numbers(playoff.getSeason(), playoffSeedRepository.findByPlayoffId(playoffId)), BracketSeeds.numbers(playoff.getSeason(), teamSeeds));
        requireNameable(playoff, planned.values());
        carSelections.requireValid(playoff, List.copyOf(planned.values()), seedChange);
        var withoutBroadcast = new ArrayList<String>();
        for (var change : planned.values()) {
            carSelections.seat(change, seedChange).ifPresent(withoutBroadcast::add);
            playoffMatchupRepository.save(change.matchup());
        }
        var sides = carSelections.turnForSeeds(playoff, seedChange, withoutBroadcast);
		replaceSeedNumbers(playoff, teamSeeds);

		log.info("Seeding saved for playoff {}", playoffId);
		return sides;
	}

    private void requireCompleteIfFrozen(Playoff playoff, Map<UUID, PlayoffCarSelectionService.Participants> planned, List<SeedEntry> seeds) {
        if (!isSeedingFrozen(playoff.getId())) return;
        if (!planned.values().stream().allMatch(PlayoffCarSelectionService.Participants::teamsStay)) requireSeedingOpen(playoff.getId());
        long slots = playoff.getRounds().stream().filter(round -> round.getRoundIndex() == 0).mapToLong(round -> round.getMatchups().size() * 2L).sum();
        if (seeds.stream().map(entry -> entry.matchupId() + "/" + entry.slot()).distinct().count() < slots) {
            throw new IllegalArgumentException("The form did not contain every team of the first round. Open the page again");
        }
    }

    private static void requireSeedRange(Collection<Integer> numbers) {
        numbers.stream().filter(number -> number != null && !isValidSeed(number)).findFirst().ifPresent(number -> {
            throw new IllegalArgumentException("Seed number " + number + " is not between 1 and " + HIGHEST_SEED);
        });
    }

    public static boolean isValidSeed(int number) {
        return number >= 1 && number <= HIGHEST_SEED;
    }

    private static void requireDistinctTeams(Playoff playoff, Map<UUID, PlayoffCarSelectionService.Participants> planned) {
        var seated = new HashSet<UUID>();
        playoff.getRounds().stream().filter(round -> round.getRoundIndex() == 0).flatMap(round -> round.getMatchups().stream())
                .map(matchup -> planned.getOrDefault(matchup.getId(),
                        new PlayoffCarSelectionService.Participants(matchup, matchup.getTeam1(), matchup.getTeam2())))
                .flatMap(slots -> Stream.of(slots.team1(), slots.team2()).filter(Objects::nonNull))
                .filter(team -> !seated.add(team.getId())).findFirst().ifPresent(team -> {
                    throw new IllegalArgumentException(team.getShortName() + " is assigned to more than one slot");
                });
    }

    private static void requireDistinctSeedNumbers(List<SeedEntry> seeds) {
        var numbers = new HashSet<Integer>();
        for (var entry : seeds) {
            if (entry.teamId() != null && entry.seedNumber() != null && !numbers.add(entry.seedNumber())) {
                throw new IllegalArgumentException("Seed number " + entry.seedNumber() + " is assigned to more than one team");
            }
        }
    }

	@Transactional
	public void saveSeedNumbers(UUID playoffId, Map<UUID, Integer> teamSeeds) {
		requireSeedingOpen(playoffId);
		requireSeedRange(teamSeeds.values());
		var playoff = playoffRepository.findById(playoffId)
				.orElseThrow(() -> new EntityNotFoundException("Playoff", playoffId));
		var numbered = playoffSeedRepository.findByPlayoffId(playoffId).stream().map(seed -> seed.getTeam().getId()).collect(Collectors.toSet());
		requireNameable(playoff, teamSeeds.keySet().stream().filter(id -> !numbered.contains(id)).map(this::findTeam));
		replaceSeedNumbers(playoff, teamSeeds);
	}

	private void requireNameable(Playoff playoff, Collection<PlayoffCarSelectionService.Participants> changes) {
		changes.stream().filter(PlayoffCarSelectionService.Participants::isNewPair)
				.map(change -> MainTeamRule.pairingRejection(playoff.getSeason(), change.team1(), change.team2()))
				.filter(Objects::nonNull).findFirst().ifPresent(PlayoffSeedingService::refuse);
		requireNameable(playoff, changes.stream().flatMap(change -> Stream.of(change.team1(), change.team2()).filter(Objects::nonNull)));
	}

	/** A team that already sits in the bracket stays usable. */
	private void requireNameable(Playoff playoff, Stream<Team> teams) {
		var seated = playoff.getRounds().stream().flatMap(round -> round.getMatchups().stream())
				.flatMap(matchup -> Stream.of(matchup.getTeam1(), matchup.getTeam2())).filter(Objects::nonNull).map(Team::getId).collect(Collectors.toSet());
		var holders = placeHolders(playoff.getSeason());
		teams.filter(team -> !seated.contains(team.getId())).map(team -> MainTeamRule.namingRejection(playoff.getSeason(), team, holders))
				.filter(Objects::nonNull).findFirst().ifPresent(PlayoffSeedingService::refuse);
	}

	private List<Team> placeHolders(Season season) {
		return phaseTeamRepository.findByPhaseSeasonId(season.getId()).stream().map(PhaseTeam::getTeam).toList();
	}

	private static void refuse(String rejection) {
		throw new BusinessRuleException(rejection);
	}

	private void replaceSeedNumbers(Playoff playoff, Map<UUID, Integer> teamSeeds) {
		playoffSeedRepository.deleteByPlayoffId(playoff.getId());
		entityManager.flush();

		for (var entry : teamSeeds.entrySet()) {
			var team = findTeam(entry.getKey());
			var seed = new PlayoffSeed(playoff, team, entry.getValue());
			playoffSeedRepository.save(seed);
		}
		log.info("Saved {} seed numbers for playoff {}", teamSeeds.size(), playoff.getId());
	}

	/**
	 * Auto-seeds the bracket. Two flows are supported:
	 *
	 * <p><b>Manual flow (priority):</b> When manually-saved {@link PlayoffSeed} rows exist
	 * (via {@link #saveSeedNumbers}), they are used directly.
	 *
	 * <p><b>Auto flow:</b> When NO manual seeds exist for a playoff, Top-N teams are pulled from the
	 * REGULAR phase standings (combined-view across groups for GROUPS-layout). Each seeded
	 * team is persisted as a {@link PlayoffSeed} row and added to the PLAYOFF phase's
	 * {@link PhaseTeam} roster.
	 *
	 * <p>If neither source yields seeds, throws {@link IllegalStateException}.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public SideChanges autoSeedBracket(UUID playoffId) {
        playoffRepository.findById(playoffId).ifPresent(carSelections::lock);
		requireSeedingOpen(playoffId);
		var seeds = playoffSeedRepository.findByPlayoffId(playoffId);

		List<Team> sortedTeams;

		if (!seeds.isEmpty()) {
			sortedTeams = seeds.stream()
					.sorted(Comparator.comparingInt(PlayoffSeed::getSeed))
					.map(PlayoffSeed::getTeam)
					.toList();
		} else {
			// Derive Top-N from REGULAR-phase standings.
			// If the playoff or round can't be resolved, treat as "no seeds available".
			var playoffOpt = playoffRepository.findById(playoffId);
			if (playoffOpt.isEmpty()) {
				throw new IllegalStateException("No seed numbers assigned yet");
			}
			var playoff = playoffOpt.get();
			if (playoff.getBestPlace() > 1) {
				throw new IllegalStateException("A placement bracket needs seed numbers. The standings only fill the playoff");
			}
			var firstRoundOpt = playoff.getRounds().stream()
					.filter(r -> r.getRoundIndex() == 0)
					.findFirst();
			if (firstRoundOpt.isEmpty()) {
				throw new IllegalStateException("No seed numbers assigned yet");
			}
			int totalTeams = firstRoundOpt.get().getMatchups().size() * 2;

			sortedTeams = tryLoadFromRegularStandings(playoff, totalTeams);
			if (sortedTeams == null) {
				throw new IllegalStateException("No seed numbers assigned yet");
			}
		}

		// Resolve the playoff again for the bracket-pairing step (works in both flows)
		var playoff = playoffRepository.findById(playoffId)
				.orElseThrow(() -> new EntityNotFoundException("Playoff", playoffId));
		var firstRound = playoff.getRounds().stream()
				.filter(r -> r.getRoundIndex() == 0)
				.findFirst().orElseThrow(() -> new EntityNotFoundException("PlayoffRound", "index=0"));

		var matchups = firstRound.getMatchups().stream()
				.sorted(Comparator.comparingInt(PlayoffMatchup::getBracketPosition))
				.toList();

		int[] matchupOrder = buildBracketOrder(matchups.size());

		int seededTeamCount = sortedTeams.size();
		if (seededTeamCount < matchups.size() * 2) {
			throw new IllegalStateException("Auto-seeding needs seed numbers for all %d teams, found %d"
					.formatted(matchups.size() * 2, seededTeamCount));
		}
        var planned = new ArrayList<PlayoffCarSelectionService.Participants>();
        for (int i = 0; i < matchups.size() && i < matchupOrder.length; i++) {
            int seedIdx = matchupOrder[i];
            planned.add(new PlayoffCarSelectionService.Participants(matchups.get(i), sortedTeams.get(seedIdx),
                    sortedTeams.get(seededTeamCount - 1 - seedIdx)));
        }
        var stored = BracketSeeds.numbers(playoff.getSeason(), seeds);
        var seedChange = new PlayoffCarSelectionService.Seeds(stored, seeds.isEmpty() ? numbered(sortedTeams) : stored);
        requireNameable(playoff, planned);
        carSelections.requireValid(playoff, planned, seedChange);
        if (seeds.isEmpty()) persistDerivedSeeds(playoff, sortedTeams);
        var withoutBroadcast = new ArrayList<String>();
        for (var change : planned) {
            carSelections.seat(change, seedChange).ifPresent(withoutBroadcast::add);
            playoffMatchupRepository.save(change.matchup());
        }
        var sides = carSelections.turnForSeeds(playoff, seedChange, withoutBroadcast);
		log.info("Auto-seeded bracket for playoff {} ({} teams)", playoffId, seededTeamCount);
		return sides;
	}

    /** Reads Top-N regular standings without changing seeds, rosters or participants. */
	private List<Team> tryLoadFromRegularStandings(Playoff playoff, int totalTeams) {
		UUID seasonId = playoff.getSeason().getId();
		var regularPhaseOpt = seasonPhaseService.findByType(seasonId, PhaseType.REGULAR);
		if (regularPhaseOpt.isEmpty()) {
			return null;
		}
		var regularPhase = regularPhaseOpt.get();
		// Combined-view (groupId=null) for GROUPS-layout; flat list for LEAGUE.
		var standings = standingsService.officialStandings(regularPhase.getId(), null);
		if (standings.size() < totalTeams) {
			return null;
		}

		var topTeams = standings.stream()
				.map(StandingsService.TeamStanding::getTeam)
				.limit(totalTeams)
				.toList();

        return topTeams;
    }

    private void persistDerivedSeeds(Playoff playoff, List<Team> topTeams) {
		// Persist Top-N as PlayoffSeed rows (replacing any prior seeds) so getSeedingData and
		// the PlayoffController seed UI stay coherent.
		playoffSeedRepository.deleteByPlayoffId(playoff.getId());
		entityManager.flush();
		var numbers = numbered(topTeams);
		topTeams.forEach(team -> playoffSeedRepository.save(new PlayoffSeed(playoff, team, numbers.get(team.getId()))));

		// Side-effect: each seeded team becomes a PhaseTeam row on the PLAYOFF phase.
		if (playoff.getPhase() != null) {
			Set<UUID> existingTeamIds = phaseTeamRepository.findByPhaseId(playoff.getPhase().getId())
					.stream().map(pt -> pt.getTeam().getId()).collect(Collectors.toSet());
			for (Team t : topTeams) {
				if (!existingTeamIds.contains(t.getId())) {
					seasonPhaseService.requirePlace(playoff.getSeason(), t, Set.of());
					phaseTeamRepository.save(new PhaseTeam(playoff.getPhase(), t));
				}
			}
		}
    }

	private static Map<UUID, Integer> numbered(List<Team> teams) {
		var numbers = new HashMap<UUID, Integer>();
		teams.forEach(team -> numbers.put(team.getId(), numbers.size() + 1));
		return numbers;
	}

	private int[] buildBracketOrder(int matchCount) {
		return switch (matchCount) {
			case 1 -> new int[]{0};
			case 2 -> new int[]{0, 1};
			case 4 -> new int[]{0, 3, 2, 1};
			default -> {
				int[] order = new int[matchCount];
				for (int i = 0; i < matchCount; i++) {
					order[i] = i;
				}
				yield order;
			}
		};
	}

	private Team findTeam(UUID teamId) {
		return teamRepository.findById(teamId)
				.orElseThrow(() -> new EntityNotFoundException("Team", teamId));
	}

	private void requireSeedingOpen(UUID playoffId) {
		if (isSeedingFrozen(playoffId)) {
			throw new IllegalStateException("Seeding is frozen once a playoff matchup has results or a winner");
		}
	}

	private boolean isSeedingFrozen(UUID playoffId) {
		return playoffMatchupRepository.findByRoundPlayoffId(playoffId).stream()
				.anyMatch(matchup -> matchup.isSettled() || raceRepository.findByPlayoffMatchupId(matchup.getId()).stream()
						.anyMatch(race -> !race.getResults().isEmpty()));
	}

	public record SeedEntry(UUID matchupId, int slot, UUID teamId, Integer seedNumber) {
	}

	public record SeedingData(Playoff playoff, PlayoffBracketViewService.PlayoffBracketView bracketView,
	                          PlayoffRound firstRound, List<Team> teams,
	                          Set<UUID> seededTeamIds, Map<UUID, Integer> seedNumbers, boolean seedingFrozen,
	                          Map<UUID, Integer> regularPlaces) {

		/** Whether numbers come from the regular season table, because none is stored. */
		public boolean suggestsNumbers() {
			return seedNumbers.isEmpty() && canSuggest();
		}

		/** Whether the regular season has a table to take numbers from. */
		public boolean canSuggest() {
			return !regularPlaces.isEmpty();
		}

		/**
		 * The stored number of a team, else a suggestion: the seated teams in the order of the regular season table, numbered from the
		 * best place of the bracket. A team without a place of its own has none.
		 */
		public Integer seedNumber(UUID teamId) {
			if (!suggestsNumbers()) return seedNumbers.get(teamId);
			var place = regularPlaces.get(teamId);
			if (place == null || seededTeamIds.stream().filter(other -> place.equals(regularPlaces.get(other))).count() > 1) return null;
			return playoff.getBestPlace() + (int) seededTeamIds.stream().map(regularPlaces::get).filter(other -> other != null && other < place).count();
		}
	}
}
