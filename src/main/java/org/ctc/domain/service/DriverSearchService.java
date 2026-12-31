package org.ctc.domain.service;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.dataimport.DriverMatchingService;
import org.ctc.dataimport.DriverNameComparison;
import org.ctc.dataimport.DriverNameComparison.Core;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.PsnAlias;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.RaceResultRepository.RacedFor;
import org.ctc.domain.repository.TeamRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Finds existing drivers for a typed PSN ID, so that nobody proposes them as new ones. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class DriverSearchService {
	public static final int LIMIT = 25;
	private static final double SIMILAR = 0.8;

	private final DriverRepository drivers;
	private final TeamRepository teams;
	private final RaceResultRepository results;
	private final DriverMatchingService matching;
	private final DriverNameComparison names;

	/** {@code label} names the main team of the newest regular result, never a registration or a lineup without one. */
	public record Hit(UUID driverId, String psnId, String displayName, String label) {}

	/** {@code exact} is null without a driver of that current or earlier PSN ID; {@code similar} is empty with one. */
	public record Result(Hit exact, List<Hit> similar) {
		public Result { similar = List.copyOf(similar); }
	}

	/** All drivers and team tags, for several searches in one transaction. */
	public record Directory(List<Driver> drivers, Set<String> tags) {}

	private record Match(Driver driver, int rank, double similarity) {}

	/** The driver with this PSN ID, else at most {@link #LIMIT} drivers with a name that contains or resembles the text, team tags aside. */
	public Result search(String text) {
		return search(text, this::directory);
	}

	public Directory directory() {
		return new Directory(drivers.findAllWithAliases(), DriverNameComparison.tags(teams.findAll()));
	}

	/** Like {@link #search(String)}; {@code directory} is only asked without an exact match. */
	public Result search(String text, Supplier<Directory> directory) {
		String wanted = text.strip().toLowerCase(Locale.ROOT);
		var exact = matching.findExactDriver(wanted);
		if (exact.isPresent()) return new Result(hits(List.of(exact.get())).getFirst(), List.of());
		var known = directory.get();
		var tags = known.tags();
		var core = DriverNameComparison.core(wanted, tags);
		var found = known.drivers().stream().map(driver -> match(driver, wanted, core, tags))
				.filter(match -> match.rank() < 2 || match.similarity() >= SIMILAR)
				.sorted(Comparator.comparingInt(Match::rank)
						.thenComparing(match -> match.rank() < 2 ? 0 : -match.similarity())
						.thenComparing(match -> match.driver().getPsnId(), String.CASE_INSENSITIVE_ORDER))
				.limit(LIMIT).map(Match::driver).toList();
		return new Result(null, hits(found));
	}

	private Match match(Driver driver, String wanted, Core core, Set<String> tags) {
		var known = Stream.concat(Stream.of(driver.getPsnId(), driver.getNickname()), driver.getAliases().stream().map(PsnAlias::getAlias))
				.map(name -> name.toLowerCase(Locale.ROOT)).toList();
		int rank = known.stream().anyMatch(name -> name.startsWith(wanted)) ? 0 : known.stream().anyMatch(name -> name.contains(wanted)) ? 1 : 2;
		return new Match(driver, rank, known.stream().mapToDouble(name -> Math.max(matching.calculateSimilarity(wanted, name),
				names.compare(core, DriverNameComparison.core(name, tags)).score())).max().orElse(0));
	}

	private List<Hit> hits(List<Driver> found) {
		var raced = lastStarts(found.stream().map(Driver::getId).toList());
		return found.stream().map(driver -> {
			var last = raced.get(driver.getId());
			var team = last == null ? null : team(last);
			return new Hit(driver.getId(), driver.getPsnId(), driver.getNickname(), driver.getPsnId()
					+ (team == null ? "" : " · last team " + team.getParentOrSelf().getShortName() + " (" + last.getSeason().getYear() + ")"));
		}).toList();
	}

	private Map<UUID, RacedFor> lastStarts(Collection<UUID> driverIds) {
		if (driverIds.isEmpty()) return Map.of();
		return results.findRegularStarts(driverIds).stream().filter(start -> team(start) != null)
				.collect(Collectors.toMap(RacedFor::getDriverId, start -> start, (first, second) ->
						Season.CHRONOLOGICAL.compare(second.getSeason(), first.getSeason()) > 0 ? second : first));
	}

	private static Team team(RacedFor start) {
		return start.getFielded() != null ? start.getFielded() : start.getRegistered();
	}
}
