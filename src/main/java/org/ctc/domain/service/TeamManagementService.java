package org.ctc.domain.service;

import static org.ctc.util.LogSanitizer.sanitize;
import static org.springframework.util.StringUtils.hasText;

import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.dto.TeamForm;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.*;
import org.ctc.domain.repository.RaceLineupRepository.FieldedDriver;
import org.ctc.domain.util.HexColor;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Slf4j
@Service
@RequiredArgsConstructor
public class TeamManagementService {
	private static final Comparator<Season> ACTIVE_THEN_NEWEST = Comparator.comparing(Season::isActive).reversed()
			.thenComparing(Season.CHRONOLOGICAL.reversed());


	private final TeamRepository teamRepository;
	private final SeasonRepository seasonRepository;
	private final SeasonTeamRepository seasonTeamRepository;
	private final RaceLineupRepository raceLineupRepository;
	private final SeasonDriverRepository seasonDriverRepository;
	private final FileStorageService fileStorageService;
	private final TeamParentService teamParents;

	/**
	 * Loads all data needed for the team detail view: team, seasons, driver groups (from RaceLineups
	 * with SeasonDriver fallback), and seasons without any drivers.
	 */
	@Transactional(readOnly = true)
	public TeamDetailData getTeamDetailData(UUID teamId) {
		var team = teamRepository.findById(teamId)
				.orElseThrow(() -> new EntityNotFoundException("Team", teamId));
		var seasons = seasonRepository.findBySeasonTeamsTeamId(teamId);

		var teamIds = new ArrayList<UUID>();
		teamIds.add(teamId);
		team.getSubTeams().forEach(sub -> teamIds.add(sub.getId()));

		// RaceLineups as primary data source: only drivers who actually raced
		var allLineups = raceLineupRepository.findFieldedDrivers(teamIds);

		var seasonDriverGroups = allLineups.stream()
				.collect(Collectors.groupingBy(
						FieldedDriver::getSeason,
						LinkedHashMap::new,
						Collectors.groupingBy(
								FieldedDriver::getTeam,
								LinkedHashMap::new,
								Collectors.mapping(
										FieldedDriver::getDriver,
										Collectors.toCollection(
												() -> new TreeSet<>(Comparator.comparing(Driver::getPsnId)))
								)
						)
				))
				.entrySet().stream()
				.map(entry -> {
					var sortedByTeam = new LinkedHashMap<Team, List<Driver>>();
					entry.getValue().entrySet().stream()
							.sorted(Comparator.comparing(e -> e.getKey().getShortName()))
							.forEach(e -> sortedByTeam.put(e.getKey(), new ArrayList<>(e.getValue())));
					return new SeasonDriverGroup(entry.getKey(), sortedByTeam);
				})
				.toList();

		// Seasons without lineups: fallback to SeasonDriver assignments
		var groupedSeasonIds = seasonDriverGroups.stream()
				.map(g -> g.season().getId())
				.collect(Collectors.toSet());

		var allSeasonDrivers = seasonDriverRepository.findByTeamIdIn(teamIds);
		var fallbackGroups = allSeasonDrivers.stream()
				.filter(sd -> !groupedSeasonIds.contains(sd.getSeason().getId()))
				.collect(Collectors.groupingBy(
						SeasonDriver::getSeason,
						LinkedHashMap::new,
						Collectors.groupingBy(
								SeasonDriver::getTeam,
								LinkedHashMap::new,
								Collectors.mapping(
										SeasonDriver::getDriver,
										Collectors.toCollection(
												() -> new TreeSet<>(Comparator.comparing(Driver::getPsnId)))
								)
						)
				))
				.entrySet().stream()
				.map(entry -> {
					var sortedByTeam = new LinkedHashMap<Team, List<Driver>>();
					entry.getValue().entrySet().stream()
							.sorted(Comparator.comparing(e -> e.getKey().getShortName()))
							.forEach(e -> sortedByTeam.put(e.getKey(), new ArrayList<>(e.getValue())));
					return new SeasonDriverGroup(entry.getKey(), sortedByTeam);
				})
				.toList();

		// Merge: lineup groups first, then fallback groups
		var allGroups = new ArrayList<>(seasonDriverGroups);
		allGroups.addAll(fallbackGroups);
		allGroups.sort(Comparator.comparing(SeasonDriverGroup::season, ACTIVE_THEN_NEWEST));

		var allGroupedSeasonIds = allGroups.stream()
				.map(g -> g.season().getId())
				.collect(Collectors.toSet());
		var seasonsWithoutDrivers = seasons.stream()
				.filter(s -> !allGroupedSeasonIds.contains(s.getId()))
				.toList();

		return new TeamDetailData(team, seasons, allGroups, seasonsWithoutDrivers);
	}

	/** Throws IllegalStateException when the team takes no part in the season. */
	@Transactional(readOnly = true)
	public SeasonTeam requireSeasonTeam(UUID seasonId, UUID teamId) {
		return seasonTeamRepository.findBySeasonIdAndTeamId(seasonId, teamId)
				.orElseThrow(() -> new IllegalStateException("SeasonTeam missing for season " + seasonId + " and team " + teamId));
	}

	/**
	 * Propagates primary/secondary/accent colors from a parent team to its sub-teams
	 * where the sub-team value is null.
	 */
	@Transactional
	public void propagateColorsToSubTeams(Team parent) {
		if (!parent.hasSubTeams()) {
			return;
		}
		for (var sub : parent.getSubTeams()) {
			boolean changed = false;
			if (sub.getPrimaryColor() == null && parent.getPrimaryColor() != null) {
				sub.setPrimaryColor(parent.getPrimaryColor());
				changed = true;
			}
			if (sub.getSecondaryColor() == null && parent.getSecondaryColor() != null) {
				sub.setSecondaryColor(parent.getSecondaryColor());
				changed = true;
			}
			if (sub.getAccentColor() == null && parent.getAccentColor() != null) {
				sub.setAccentColor(parent.getAccentColor());
				changed = true;
			}
			if (changed) {
				teamRepository.save(sub);
				log.info("Propagated colors from {} to {}", sanitize(parent.getShortName()), sanitize(sub.getShortName()));
			}
		}
	}

	/**
	 * Propagates a logo URL from a parent team to its sub-teams that have no logo or still show the
	 * parent's previous one.
	 */
	@Transactional
	public void propagateLogoToSubTeams(Team parent, @Nullable String previousUrl, String logoUrl) {
		if (!parent.hasSubTeams()) {
			return;
		}
		for (var sub : parent.getSubTeams()) {
			if (sub.getLogoUrl() == null || sub.getLogoUrl().equals(previousUrl)) {
				sub.setLogoUrl(logoUrl);
				teamRepository.save(sub);
				log.info("Propagated logo from {} to {}", sanitize(parent.getShortName()), sanitize(sub.getShortName()));
			}
		}
	}

	/**
	 * Finds a season team by ID or throws EntityNotFoundException.
	 */
	@Transactional(readOnly = true)
	public SeasonTeam findSeasonTeamById(UUID id) {
		return seasonTeamRepository.findById(id)
				.orElseThrow(() -> new EntityNotFoundException("SeasonTeam", id));
	}

	/**
	 * Returns all season teams for a given season.
	 */
	@Transactional(readOnly = true)
	public List<SeasonTeam> findSeasonTeamsBySeasonId(UUID seasonId) {
		return seasonTeamRepository.findBySeasonId(seasonId);
	}

	/**
	 * Returns all parent teams (no parentTeam) sorted by shortName.
	 */
	@Transactional(readOnly = true)
	public List<Team> findParentTeamsSorted() {
		return teamRepository.findAll().stream()
				.filter(t -> t.getParentTeam() == null)
				.sorted(Comparator.comparing(Team::getShortName))
				.toList();
	}

	/**
	 * Finds a team by ID or throws EntityNotFoundException.
	 */
	@Transactional(readOnly = true)
	public Team findById(UUID id) {
		return teamRepository.findById(id)
				.orElseThrow(() -> new EntityNotFoundException("Team", id));
	}

	/**
	 * Creates or updates a team from primitive parameters.
	 * `discordRoleId` is per-team (not propagated to sub-teams).
	 */
	@Transactional
	public Team save(UUID id, String name, String shortName,
	                 String primaryColor, String secondaryColor, String accentColor,
	                 String discordRoleId) {
		Team team;
		if (id != null) {
			team = findById(id);
			team.setName(name);
			team.setShortName(shortName);
			team.setPrimaryColor(HexColor.sanitize(primaryColor));
			team.setSecondaryColor(HexColor.sanitize(secondaryColor));
			team.setAccentColor(HexColor.sanitize(accentColor));
			team.setDiscordRoleId(blankToNull(discordRoleId));
			team = teamRepository.save(team);
			propagateColorsToSubTeams(team);
		} else {
			team = new Team(name, shortName);
			team.setPrimaryColor(HexColor.sanitize(primaryColor));
			team.setSecondaryColor(HexColor.sanitize(secondaryColor));
			team.setAccentColor(HexColor.sanitize(accentColor));
			team.setDiscordRoleId(blankToNull(discordRoleId));
			team = teamRepository.save(team);
		}
		return team;
	}

	/** Saves the team page. The parent team only changes when the form names another one than it was opened with. */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public Team save(TeamForm form) {
		if (form.getId() != null && !Objects.equals(form.getParentTeamId(), form.getLoadedParentTeamId())) {
			teamParents.change(form.getId(), form.getLoadedParentTeamId(), form.getParentTeamId(), form.isParentChangeConfirmed(),
					form.getConfirmedParentTeamId());
		} else if (form.getId() != null) {
			teamParents.lockFamily(form.getId());
		}
		return save(form.getId(), form.getName(), form.getShortName(), form.getPrimaryColor(), form.getSecondaryColor(),
				form.getAccentColor(), form.getDiscordRoleId());
	}

	private static String blankToNull(String value) {
		return !hasText(value) ? null : value;
	}

	/**
	 * Deletes a team by ID. Throws BusinessRuleException if referenced.
	 */
	@Transactional
	public void delete(UUID id) {
		var team = findById(id);
		try {
			teamRepository.delete(team);
			teamRepository.flush();
		} catch (DataIntegrityViolationException e) {
			throw new BusinessRuleException("Cannot delete team '" + team.getShortName()
					+ "' because it is still referenced by other entities.");
		}
		deleteUnusedLogo(team.getLogoUrl());
	}

	private void deleteUnusedLogo(String logoUrl) {
		if (logoUrl != null && !teamRepository.existsByLogoUrl(logoUrl)) {
			fileStorageService.deleteAfterCommit(logoUrl);
		}
	}

	/**
	 * Uploads a team logo and propagates it to sub-teams. The previous file is deleted only when no
	 * team shows it any more, because a parent and its sub-teams can share one file.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public void uploadLogo(UUID id, MultipartFile logo) {
		var team = findById(id);
		try {
            var newUrl = fileStorageService.storeImage("teams", id, logo);
			teamParents.lockFamily(id);
			String previousUrl = team.getLogoUrl();
			team.setLogoUrl(newUrl);
			teamRepository.save(team);
			propagateLogoToSubTeams(team, previousUrl, newUrl);
			deleteUnusedLogo(previousUrl);
		} catch (IOException e) {
			throw new BusinessRuleException("Logo upload failed: " + e.getMessage());
		}
	}

	/**
	 * Creates a sub-team under a parent team. Throws TeamParentException when that team cannot be a parent.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public Team addSubTeam(UUID parentId, String name, String shortName) {
		var parent = teamParents.requireParent(parentId);
		var subTeam = new Team(name, shortName);
		subTeam.setParentTeam(parent);
		return teamRepository.save(subTeam);
	}

	/**
	 * Removes a sub-team of the given parent. Throws BusinessRuleException if it belongs elsewhere or is referenced.
	 */
	@Transactional
	public void removeSubTeam(UUID parentId, UUID subTeamId) {
		var parent = findById(subTeamId).getParentTeam();
		if (parent == null || !parent.getId().equals(parentId)) {
			throw new BusinessRuleException("The team is not a sub-team of this team");
		}
		delete(subTeamId);
	}

	/**
	 * Groups drivers by team within a season — replaces admin SeasonDriverGroupDto.
	 */
	public record SeasonDriverGroup(Season season, Map<Team, List<Driver>> driversByTeam) {
		public int totalDriverCount() {
			return driversByTeam.values().stream().mapToInt(List::size).sum();
		}
	}

	/**
	 * Return value for team detail view data.
	 */
	public record TeamDetailData(
			Team team,
			List<Season> seasons,
			List<SeasonDriverGroup> seasonDriverGroups,
			List<Season> seasonsWithoutDrivers
	) {
	}
}
