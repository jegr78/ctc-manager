package org.ctc.dataimport;

import static org.ctc.util.LogSanitizer.sanitize;
import static org.springframework.util.StringUtils.hasText;

import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.text.similarity.LevenshteinDistance;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.PsnAlias;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.PsnAliasRepository;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class DriverMatchingService {

	private static final double FUZZY_THRESHOLD = 0.8;
	private static final LevenshteinDistance LEVENSHTEIN = new LevenshteinDistance();

	private final DriverRepository driverRepository;
	private final PsnAliasRepository aliasRepository;

	public MatchResult findDriver(String searchTerm) {
		if (!hasText(searchTerm)) {
			return MatchResult.noMatch(searchTerm);
		}

		var exact = findExactDriver(searchTerm);
		if (exact.isPresent()) {
			log.debug("Exact match for '{}': {}", sanitize(searchTerm), sanitize(exact.get().getPsnId()));
			return MatchResult.exact(searchTerm, exact.get());
		}

		// Fuzzy match on PSN ID, nickname and aliases
		var allDrivers = driverRepository.findAllWithAliases();
		var bestFuzzy = findBestFuzzyMatch(searchTerm, allDrivers);
		if (bestFuzzy.isPresent()) {
			var match = bestFuzzy.get();
			log.debug("Fuzzy match for '{}': {} (similarity: {})",
					sanitize(searchTerm), sanitize(match.driver().getPsnId()), match.similarity());
			return MatchResult.fuzzy(searchTerm, match.driver(), match.similarity());
		}

		// No match
		log.debug("No match found for '{}'", sanitize(searchTerm));
		return MatchResult.noMatch(searchTerm);
	}

	/** The driver whose PSN ID or alias equals {@code searchTerm}, ignoring case; never a fuzzy guess. */
	public Optional<Driver> findExactDriver(String searchTerm) {
		if (!hasText(searchTerm)) {
			return Optional.empty();
		}
		return driverRepository.findByPsnId(searchTerm)
				.or(() -> driverRepository.findByPsnIdIgnoreCase(searchTerm))
				.or(() -> driverRepository.findByAliasIgnoreCase(searchTerm));
	}

	/**
	 * {@link #findExactDriver} for many names in three queries. A name without a driver, or whose
	 * PSN ID matches two drivers ignoring case, is absent from the map.
	 */
	public Map<String, Driver> findExactDrivers(Collection<String> searchTerms) {
		var names = searchTerms.stream().filter(name -> hasText(name)).collect(Collectors.toSet());
		if (names.isEmpty()) {
			return Map.of();
		}
		var lowerNames = names.stream().map(DriverMatchingService::folded).collect(Collectors.toSet());
		var byPsnId = driverRepository.findByPsnIdIn(names).stream()
				.collect(Collectors.toMap(Driver::getPsnId, driver -> driver, (first, second) -> first));
		var byFoldedPsnId = driverRepository.findByLowerPsnIdIn(lowerNames).stream()
				.collect(Collectors.groupingBy(driver -> folded(driver.getPsnId())));
		var byFoldedAlias = aliasRepository.findByLowerAliasIn(lowerNames).stream()
				.collect(Collectors.toMap(alias -> folded(alias.getAlias()), PsnAlias::getDriver, (first, second) -> first));
		var found = new HashMap<String, Driver>();
		for (var name : names) {
			var sameIgnoringCase = byFoldedPsnId.getOrDefault(folded(name), List.of());
			var driver = byPsnId.containsKey(name) ? byPsnId.get(name)
					: sameIgnoringCase.size() == 1 ? sameIgnoringCase.getFirst()
					: sameIgnoringCase.isEmpty() ? byFoldedAlias.get(folded(name)) : null;
			if (driver != null) {
				found.put(name, driver);
			}
		}
		return found;
	}

	private static String folded(String name) {
		return name.toLowerCase(Locale.ROOT);
	}

	private Optional<FuzzyMatch> findBestFuzzyMatch(String searchTerm, List<Driver> drivers) {
		return drivers.stream()
				.map(driver -> {
					double psnSimilarity = calculateSimilarity(searchTerm, driver.getPsnId());
					double nickSimilarity = calculateSimilarity(searchTerm, driver.getNickname());
					double aliasSimilarity = driver.getAliases().stream()
							.mapToDouble(alias -> calculateSimilarity(searchTerm, alias.getAlias()))
							.max().orElse(0.0);
					double bestSimilarity = Math.max(Math.max(psnSimilarity, nickSimilarity), aliasSimilarity);
					return new FuzzyMatch(driver, bestSimilarity);
				})
				.filter(m -> m.similarity() >= FUZZY_THRESHOLD)
				.max(Comparator.comparingDouble(FuzzyMatch::similarity));
	}

	/** 1 for equal names ignoring case, down to 0; the Levenshtein distance relative to the longer name. */
	public double calculateSimilarity(String a, String b) {
		if (a == null || b == null) {
			return 0.0;
		}
		String lowerA = a.toLowerCase();
		String lowerB = b.toLowerCase();
		int maxLen = Math.max(lowerA.length(), lowerB.length());
		if (maxLen == 0) {
			return 1.0;
		}
		int distance = LEVENSHTEIN.apply(lowerA, lowerB);
		return 1.0 - ((double) distance / maxLen);
	}

	public enum MatchType {
		EXACT, FUZZY, NONE
	}

	public record FuzzyMatch(Driver driver, double similarity) {
	}

	public record MatchResult(String searchTerm, Driver driver, MatchType type, double similarity) {

		public static MatchResult exact(String searchTerm, Driver driver) {
			return new MatchResult(searchTerm, driver, MatchType.EXACT, 1.0);
		}

		public static MatchResult fuzzy(String searchTerm, Driver driver, double similarity) {
			return new MatchResult(searchTerm, driver, MatchType.FUZZY, similarity);
		}

		public static MatchResult noMatch(String searchTerm) {
			return new MatchResult(searchTerm, null, MatchType.NONE, 0.0);
		}

		public boolean isMatch() {
			return type != MatchType.NONE;
		}

		public boolean needsConfirmation() {
			return type == MatchType.FUZZY;
		}
	}
}
