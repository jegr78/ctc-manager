package org.ctc.testsupport;

import java.nio.file.Path;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Season;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.SeasonPhaseGroupRepository;
import org.ctc.domain.repository.SeasonPhaseRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.springframework.stereotype.Component;

/** Finds the generated pages of the seeded seasons, whose addresses consist of IDs. */
@Component
@RequiredArgsConstructor
public class SeededSite {

	private final SeasonRepository seasons;
	private final SeasonPhaseRepository phases;
	private final SeasonPhaseGroupRepository groups;
	private final MatchdayRepository matchdays;
	private final TeamRepository teams;

	public Path season(Path root, int year, int number) {
		return root.resolve("season").resolve(seasonOf(year, number).getId().toString());
	}

	/** The file of a group of the regular phase, such as {@code standings-regular-group-<id>.html}. */
	public String groupFile(String kind, int year, int number, String group) {
		var regular = phases.findBySeasonIdOrderBySortIndex(seasonOf(year, number).getId()).stream()
				.filter(phase -> phase.getPhaseType() == PhaseType.REGULAR).findFirst().orElseThrow();
		return kind + "-regular-group-" + groups.findByPhaseIdOrderBySortIndex(regular.getId()).stream()
				.filter(candidate -> candidate.getName().equals(group)).findFirst().orElseThrow().getId() + ".html";
	}

	public String matchdayFile(int year, int number, String label) {
		return matchdays.findBySeasonIdOrderBySortIndexAsc(seasonOf(year, number).getId()).stream()
				.filter(matchday -> matchday.getLabel().equals(label)).findFirst().orElseThrow().getId() + ".html";
	}

	public String teamFile(String shortName) {
		return teams.findAllByShortName(shortName).getFirst().getId() + ".html";
	}

	public UUID seasonId(int year, int number) {
		return seasonOf(year, number).getId();
	}

	private Season seasonOf(int year, int number) {
		return seasons.findByYearAndNumber(year, number).getFirst();
	}
}
