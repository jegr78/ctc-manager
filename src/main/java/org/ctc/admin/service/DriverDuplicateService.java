package org.ctc.admin.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.service.DriverListService.DriverRow;
import org.ctc.dataimport.DriverNameComparison;
import org.ctc.dataimport.DriverNameComparison.Core;
import org.ctc.dataimport.DriverNameComparison.Match;
import org.ctc.domain.model.Season;
import org.ctc.domain.repository.TeamRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Finds driver profiles whose names suggest the same person. It only reads; the merge stays a manual decision. */
@Service
@RequiredArgsConstructor
public class DriverDuplicateService {

	private static final double THRESHOLD = 0.8;

	private final DriverListService driverList;
	private final TeamRepository teamRepository;
	private final DriverNameComparison names;

	/**
	 * Two profiles that may belong together. {@code keep} has the newest registration. {@code sharedSeasons} names
	 * the seasons that register both, which often means two people.
	 */
	public record Candidate(DriverRow keep, DriverRow other, double score, String reason, List<String> sharedSeasons) {}

	private record Names(DriverRow row, Set<Core> cores) {}

	/** The candidates, most similar first; pairs that share a season come last. */
	@Transactional(readOnly = true)
	public List<Candidate> findCandidates() {
		var tags = DriverNameComparison.tags(teamRepository.findAll());
		var drivers = driverList.rows().stream().map(row -> names(row, tags)).toList();
		var candidates = new ArrayList<Candidate>();
		for (int i = 0; i < drivers.size(); i++) {
			for (int j = i + 1; j < drivers.size(); j++) {
				var match = match(drivers.get(i), drivers.get(j));
				if (match.score() >= THRESHOLD) {
					candidates.add(candidate(drivers.get(i).row(), drivers.get(j).row(), match));
				}
			}
		}
		candidates.sort(Comparator.comparing((Candidate candidate) -> !candidate.sharedSeasons().isEmpty())
				.thenComparing(Candidate::score, Comparator.reverseOrder())
				.thenComparing(candidate -> candidate.keep().driver().getPsnId(), String.CASE_INSENSITIVE_ORDER));
		return candidates;
	}

	private Match match(Names first, Names second) {
		var best = new Match(0, "");
		for (var a : first.cores()) {
			for (var b : second.cores()) {
				var match = names.compare(a, b);
				if (match.score() > best.score()) {
					best = match;
				}
			}
		}
		return best;
	}

	private static Candidate candidate(DriverRow first, DriverRow second, Match match) {
		boolean secondIsNewer = newestSeason(second).compareTo(newestSeason(first)) > 0;
		var seasons = second.registrations().stream().map(row -> row.getSeason().getId()).collect(Collectors.toSet());
		var shared = first.registrations().stream().map(row -> row.getSeason())
				.filter(season -> seasons.contains(season.getId())).map(Season::getDisplayLabel).toList();
		return new Candidate(secondIsNewer ? second : first, secondIsNewer ? first : second, match.score(), match.reason(), shared);
	}

	private static Integer newestSeason(DriverRow row) {
		return row.registrations().stream().findFirst()
				.map(newest -> newest.getSeason().getYear() * 100 + newest.getSeason().getNumber()).orElse(0);
	}

	private static Names names(DriverRow row, Set<String> tags) {
		return new Names(row, Stream.concat(Stream.of(row.driver().getPsnId(), row.driver().getNickname()), row.aliases().stream())
				.map(name -> DriverNameComparison.core(name, tags)).filter(core -> core.name().length() >= 3).collect(Collectors.toSet()));
	}
}
