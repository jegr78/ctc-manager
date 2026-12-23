package org.ctc.admin.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.service.DriverListService.DriverRow;
import org.ctc.dataimport.DriverMatchingService;
import org.ctc.domain.model.Season;
import org.ctc.domain.repository.TeamRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Finds driver profiles whose names suggest the same person. It only reads; the merge stays a manual decision. */
@Service
@RequiredArgsConstructor
public class DriverDuplicateService {

	private static final double THRESHOLD = 0.8;
	private static final double CONTAINED = 0.9;

	private final DriverListService driverList;
	private final TeamRepository teamRepository;
	private final DriverMatchingService matching;

	/**
	 * Two profiles that may belong together. {@code keep} has the newest registration. {@code sharedSeasons} names
	 * the seasons that register both, which often means two people.
	 */
	public record Candidate(DriverRow keep, DriverRow other, double score, String reason, List<String> sharedSeasons) {}

	/** A name without team tags and separators, split from its trailing number. */
	private record Core(String name, String number, String original) {}

	private record Names(DriverRow row, Set<Core> cores) {}

	private record Match(double score, String reason) {}

	/** The candidates, most similar first; pairs that share a season come last. */
	@Transactional(readOnly = true)
	public List<Candidate> findCandidates() {
		var tags = teamRepository.findAll().stream().flatMap(team -> parts(team.getShortName()))
				.filter(part -> part.length() > 1 && !part.chars().allMatch(Character::isDigit))
				.collect(Collectors.toSet());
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
				var match = match(a, b);
				if (match.score() > best.score()) {
					best = match;
				}
			}
		}
		return best;
	}

	private Match match(Core first, Core second) {
		if (!first.number().isEmpty() && !second.number().isEmpty() && !first.number().equals(second.number())) {
			return new Match(0, "");
		}
		var names = first.original() + " and " + second.original();
		if (first.name().equals(second.name())) {
			return new Match(1, names + ": same name apart from team tag, separators and number");
		}
		int shorter = Math.min(first.name().length(), second.name().length());
		double spelling = shorter < 4 ? 0 : matching.calculateSimilarity(first.name(), second.name());
		boolean contained = shorter >= 5 && (first.name().contains(second.name()) || second.name().contains(first.name()));
		return contained && spelling < CONTAINED ? new Match(CONTAINED, names + ": one name contains the other")
				: new Match(spelling, names + ": similar spelling (" + Math.round(spelling * 100) + " %)");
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
				.map(name -> core(name, tags)).filter(core -> core.name().length() >= 3).collect(Collectors.toSet()));
	}

	/** Keeps a trailing number in the name when fewer than three characters would remain without it. */
	private static Core core(String name, Set<String> tags) {
		var untagged = parts(name).filter(part -> !tags.contains(part)).collect(Collectors.joining());
		var joined = untagged.isEmpty() ? parts(name).collect(Collectors.joining()) : untagged;
		var withoutNumber = joined.replaceFirst("\\d+$", "");
		return withoutNumber.length() >= 3 ? new Core(withoutNumber, joined.substring(withoutNumber.length()).replaceFirst("^0+(?=\\d)", ""), name)
				: new Core(joined, "", name);
	}

	private static Stream<String> parts(String name) {
		return Arrays.stream(name.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")).filter(part -> !part.isEmpty());
	}
}
