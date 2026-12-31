package org.ctc.admin.service;

import java.util.Comparator;
import java.util.LinkedHashMap;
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
import org.ctc.domain.repository.RaceLineupRepository;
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
	private final RaceLineupRepository lineupRepository;

	/**
	 * One driver; {@code registrations} start with the newest season. {@code teams} also holds the teams he raced for
	 * without a guest start, because a transfer replaces the registration.
	 */
	public record DriverRow(Driver driver, List<String> aliases, List<SeasonDriver> registrations, List<Team> teams) {

		public String teamNames() {
			return teams.stream().map(Team::getShortName).distinct().collect(Collectors.joining(", "));
		}

		/** The label of a driver who left the roster of the active season, null for every other driver. */
		public String formerLabel() {
			return registrations.stream().filter(row -> row.getSeason().isActive() && !row.isInRoster()).findFirst()
					.map(row -> "No longer active in " + row.getSeason().getDisplayLabel()).orElse(null);
		}

		public String aliasNames() {
			return String.join(", ", aliases);
		}

		/** The organisations as a space-separated list, so that a parent team also finds its sub-teams. */
		public String teamKeys() {
			return teams.stream().map(team -> team.getParentOrSelf().getId().toString())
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
		var teams = rows.stream().flatMap(row -> row.teams().stream()).map(Team::getParentOrSelf)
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
		Map<UUID, List<Team>> racedFor = lineupRepository.findRegularTeamsByDriver().stream()
				.collect(Collectors.groupingBy(RaceLineupRepository.DriverTeam::getDriverId,
						Collectors.mapping(RaceLineupRepository.DriverTeam::getTeam, Collectors.toList())));
		return driverRepository.findAll().stream().map(driver -> {
			var registered = registrations.getOrDefault(driver.getId(), List.of());
			var teams = Stream.concat(registered.stream().map(SeasonDriver::getTeam),
							racedFor.getOrDefault(driver.getId(), List.of()).stream())
					.collect(Collectors.toMap(Team::getId, team -> team, (first, second) -> first, LinkedHashMap::new));
			return new DriverRow(driver, aliases.getOrDefault(driver.getId(), List.of()), registered, List.copyOf(teams.values()));
		}).toList();
	}
}
