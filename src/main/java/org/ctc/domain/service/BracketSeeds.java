package org.ctc.domain.service;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.PlayoffSeedRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The stored seeds graphics show on a matchday of a bracket phase. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class BracketSeeds {

	/** "#9", the way graphics tell a seed from the table position "P9"; empty for 0. */
	public static String label(int seed) {
		return seed == 0 ? "" : "#" + seed;
	}

	private final PlayoffSeedRepository seeds;
	private final SeasonPhaseService phases;

	/** The seed of the team in the bracket of the matchday; empty in every other phase. A replaced team shares it with its successor. */
	public Optional<Integer> seedOf(Matchday matchday, Team team) {
		if (!matchday.getPhase().isBracket()) return Optional.empty();
		var season = phases.findById(matchday.getPhase().getId()).getSeason();
		Map<UUID, Integer> byActiveTeam = new HashMap<>();
		seeds.findByPlayoffPhaseId(matchday.getPhase().getId())
				.forEach(seed -> byActiveTeam.put(season.activeTeam(seed.getTeam()).getId(), seed.getSeed()));
		return Optional.ofNullable(byActiveTeam.get(season.activeTeam(team).getId()));
	}
}
