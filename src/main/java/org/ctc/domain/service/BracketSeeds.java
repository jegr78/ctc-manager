package org.ctc.domain.service;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PlayoffSeed;
import org.ctc.domain.model.Season;
import org.ctc.domain.repository.PlayoffSeedRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The stored seeds of a bracket and how graphics show them. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class BracketSeeds {

	private final PlayoffSeedRepository seeds;
	private final SeasonPhaseService phases;

	/** "#9", the way graphics tell a seed from the table position "P9"; empty for 0. */
	public static String label(int seed) {
		return seed == 0 ? "" : "#" + seed;
	}

	/** Like {@link #numbers(Season, Map)} for stored seeds. */
	public static Map<UUID, Integer> numbers(Season season, Collection<PlayoffSeed> stored) {
		return numbers(season, stored.stream().collect(Collectors.toMap(seed -> seed.getTeam().getId(), PlayoffSeed::getSeed)));
	}

	/**
	 * The seed of every team by team ID, for graphics, pages and the home rule alike. A replaced team and its successors share a number: the own one of a team comes first, then
	 * that of the active team, then the lowest of the others.
	 */
	public static Map<UUID, Integer> numbers(Season season, Map<UUID, Integer> own) {
		var shared = new HashMap<UUID, Integer>();
		for (var team : season.getTeams()) {
			var number = own.get(team.getId());
			if (number != null) shared.merge(season.activeTeam(team).getId(), number, Math::min);
		}
		var numbers = new HashMap<UUID, Integer>();
		for (var team : season.getTeams()) {
			var active = season.activeTeam(team).getId();
			var number = own.getOrDefault(active, shared.get(active));
			if (number != null) numbers.put(team.getId(), number);
		}
		numbers.putAll(own);
		return numbers;
	}

	/** The seeds in the bracket of the matchday, see {@link #numbers}; empty in every other phase. */
	public Map<UUID, Integer> of(Matchday matchday) {
		if (!matchday.getPhase().isBracket()) return Map.of();
		var phase = phases.findById(matchday.getPhase().getId());
		return numbers(phase.getSeason(), seeds.findByPlayoffPhaseId(phase.getId()));
	}
}
