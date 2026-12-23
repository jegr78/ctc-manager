package org.ctc.admin.service;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.PsnAlias;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.PsnAliasRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Prepares drivers with their aliases and season teams for the admin driver pages. */
@Service
@RequiredArgsConstructor
public class DriverListService {

	static final Comparator<SeasonDriver> NEWEST_SEASON_FIRST = Comparator
			.comparing((SeasonDriver row) -> row.getSeason().getYear())
			.thenComparing(row -> row.getSeason().getNumber())
			.reversed();

	private final DriverRepository driverRepository;
	private final PsnAliasRepository aliasRepository;
	private final SeasonDriverRepository seasonDriverRepository;

	/** One driver; {@code registrations} start with the newest season. */
	public record DriverRow(Driver driver, List<String> aliases, List<SeasonDriver> registrations) {

		public String teamNames() {
			return registrations.stream().map(row -> row.getTeam().getShortName()).distinct().collect(Collectors.joining(", "));
		}

		public String aliasNames() {
			return String.join(", ", aliases);
		}

		/** The organisations as a space-separated list, so that a parent team also finds its sub-teams. */
		public String teamKeys() {
			return registrations.stream().map(row -> row.getTeam().getParentOrSelf().getId().toString())
					.distinct().collect(Collectors.joining(" "));
		}

		public String searchText() {
			return Stream.concat(Stream.of(driver.getPsnId(), driver.getNickname()), aliases.stream())
					.collect(Collectors.joining(" "));
		}
	}

	public record DriverOverview(List<DriverRow> drivers, List<Team> teams) {}

	@Transactional(readOnly = true)
	public DriverOverview overview() {
		var rows = rows();
		var teams = rows.stream().flatMap(row -> row.registrations().stream())
				.map(row -> row.getTeam().getParentOrSelf())
				.collect(Collectors.toMap(Team::getId, team -> team, (first, second) -> first)).values().stream()
				.sorted(Comparator.comparing(Team::getShortName, String.CASE_INSENSITIVE_ORDER)).toList();
		return new DriverOverview(rows, teams);
	}

	@Transactional(readOnly = true)
	public List<DriverRow> rows() {
		Map<UUID, List<String>> aliases = aliasRepository.findAllForBackup().stream()
				.sorted(Comparator.comparing(PsnAlias::getAlias, String.CASE_INSENSITIVE_ORDER))
				.collect(Collectors.groupingBy(alias -> alias.getDriver().getId(),
						Collectors.mapping(PsnAlias::getAlias, Collectors.toList())));
		Map<UUID, List<SeasonDriver>> registrations = seasonDriverRepository.findAllForBackup().stream()
				.sorted(NEWEST_SEASON_FIRST)
				.collect(Collectors.groupingBy(row -> row.getDriver().getId()));
		return driverRepository.findAll().stream()
				.map(driver -> new DriverRow(driver, aliases.getOrDefault(driver.getId(), List.of()),
						registrations.getOrDefault(driver.getId(), List.of())))
				.toList();
	}
}
