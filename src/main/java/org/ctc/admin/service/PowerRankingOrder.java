package org.ctc.admin.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Resolves a submitted power rankings order to the current season teams of a season group. Each team keeps
 * the rank of its submitted position, so graphics and texts number it alike.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PowerRankingOrder {

	private final SeasonRepository seasonRepository;
	private final SeasonTeamRepository seasonTeamRepository;

	public record RankedSeasonTeam(int rank, SeasonTeam seasonTeam) {
	}

	public List<RankedSeasonTeam> resolve(int year, int number, List<UUID> teamIds) {
		List<Season> seasons = seasonRepository.findByYearAndNumber(year, number);
		if (seasons.isEmpty()) {
			throw new IllegalStateException("No seasons found for year=" + year + " number=" + number);
		}
		Map<UUID, SeasonTeam> byTeam = new HashMap<>();
		for (Season season : seasons) {
			for (SeasonTeam seasonTeam : seasonTeamRepository.findBySeasonId(season.getId())) {
				if (!seasonTeam.isReplaced()) {
					byTeam.putIfAbsent(seasonTeam.getTeam().getId(), seasonTeam);
				}
			}
		}
		List<RankedSeasonTeam> ranked = new ArrayList<>();
		for (int i = 0; i < teamIds.size(); i++) {
			SeasonTeam seasonTeam = byTeam.get(teamIds.get(i));
			if (seasonTeam != null) {
				ranked.add(new RankedSeasonTeam(i + 1, seasonTeam));
			}
		}
		return ranked;
	}
}
