package org.ctc.domain.service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.*;
import org.ctc.domain.model.SeasonFormat;
import org.ctc.domain.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static org.ctc.util.LogSanitizer.sanitize;

/**
 * Central phase resolver and CRUD service for {@link SeasonPhase}, {@link SeasonPhaseGroup},
 * and {@link PhaseTeam}.
 *
 * <p>Contract highlights:
 * <ul>
 *   <li>{@link #findRegularPhase(UUID)} is the single resolution point for the REGULAR phase
 *       and fails loud ({@link EntityNotFoundException}) if none exists.</li>
 *   <li>{@link #create} enforces the "max 1 phase per type per season" rule before INSERT.
 *       The DB {@code UNIQUE(season_id, phase_type)} is the belt; this service guard is the suspenders.</li>
 *   <li>{@link #create} for REGULAR+LEAGUE auto-derives {@link PhaseTeam} from existing {@link SeasonTeam}
 *       rows. PLAYOFF, PLACEMENT, and REGULAR+GROUPS leave the roster empty.</li>
 *   <li>{@link #update} blocks layout changes when matchdays exist.</li>
 *   <li>{@link #delete} blocks deletion when matchdays, phase teams, or decided matchups exist; an undecided bracket goes with its phase.</li>
 *   <li>{@link #deleteGroup} blocks deletion when the group has teams or matchdays.</li>
 *   <li>{@link #createBootstrap} is idempotent REGULAR-phase auto-bootstrap for new seasons.</li>
 *   <li>{@link #getRosterEditorState} provides single-query service-side data prep for the roster editor.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SeasonPhaseService {

    private static final String TIE_BREAK_LOCKED =
            "This phase has scored pairings. Keep its tie-break setting and use a new phase for a different rule.";
    private static final DateTimeFormatter REPLACEMENT_DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private final ScoreWriteLockService scoreLocks;

    private final SeasonPhaseRepository seasonPhaseRepository;
    private final SeasonPhaseGroupRepository seasonPhaseGroupRepository;
    private final PhaseTeamRepository phaseTeamRepository;
    private final SeasonRepository seasonRepository;
    private final MatchdayRepository matchdayRepository;
    private final TeamRepository teamRepository;
    private final RaceScoringRepository raceScoringRepository;
    private final MatchScoringRepository matchScoringRepository;
    private final PlayoffRepository playoffRepository;
    private final RaceResultRepository results;
    private final MatchRepository matchRepository;
    private final PlayoffMatchupRepository playoffMatchupRepository;
    private final IncidentMatchContextRepository incidentContexts;

    /**
     * Input record for {@link #assignTeamsToPhase} bulk diff logic.
     */
    public record Assignment(UUID teamId, boolean included, UUID groupId) {}

    /**
     * Service-side data preparation for the roster editor — single repo call per Lean-Templates rule.
     */
    public record RosterEditorState(Set<UUID> assignedTeamIds,
                                    Map<UUID, UUID> currentGroupByTeamId) {}

    /**
     * One line of a phase roster. {@code replacement} is set only for a team that was replaced during the season.
     */
    public record RosterRow(Team team, SeasonPhaseGroup group, SeasonTeam replacement) {
        public String replacementNote() {
            if (replacement == null) {
                return null;
            }
            String note = "Replaced by " + replacement.getSuccessor().getTeam().getShortName();
            return replacement.getReplacedAt() == null ? note
                    : note + " from " + replacement.getReplacedAt().format(REPLACEMENT_DATE);
        }
    }

    /**
     * Returns the REGULAR phase for the given season, or throws {@link EntityNotFoundException}
     * if none exists.
     */
    @Transactional(readOnly = true)
    public SeasonPhase findRegularPhase(UUID seasonId) {
        return seasonPhaseRepository.findBySeasonIdAndPhaseType(seasonId, PhaseType.REGULAR)
                .orElseThrow(() -> new EntityNotFoundException("Regular SeasonPhase for season", seasonId));
    }

    /**
     * Returns the phase of the given type for the season, or {@link Optional#empty()} if absent.
     */
    @Transactional(readOnly = true)
    public Optional<SeasonPhase> findByType(UUID seasonId, PhaseType type) {
        return seasonPhaseRepository.findBySeasonIdAndPhaseType(seasonId, type);
    }

    /**
     * Returns the phase by id, or throws {@link EntityNotFoundException}.
     */
    @Transactional(readOnly = true)
    public SeasonPhase findById(UUID phaseId) {
        return seasonPhaseRepository.findById(phaseId)
                .orElseThrow(() -> new EntityNotFoundException("SeasonPhase", phaseId));
    }

    /**
     * Returns all phases for the season ordered by {@code sortIndex} ascending.
     */
    @Transactional(readOnly = true)
    public List<SeasonPhase> findAllPhases(UUID seasonId) {
        return seasonPhaseRepository.findBySeasonIdOrderBySortIndex(seasonId);
    }

    /** The groups of a phase in display order. */
    @Transactional(readOnly = true)
    public List<SeasonPhaseGroup> findGroups(UUID phaseId) {
        return seasonPhaseGroupRepository.findByPhaseIdOrderBySortIndex(phaseId);
    }

    /** Swiss groups advance on their own, so each keeps its rounds; every other matchday holds all groups of its phase. */
    public boolean keepsMatchdaysPerGroup(SeasonPhase phase) {
        return phase.getLayout() == PhaseLayout.GROUPS && phase.getFormat() == SeasonFormat.SWISS && !findGroups(phase.getId()).isEmpty();
    }

    /** The seasons whose regular phase is Swiss and has groups, so that each of its matchdays belongs to one of them. */
    @Transactional(readOnly = true)
    public Set<UUID> findSeasonIdsWithGroups() {
        return seasonPhaseGroupRepository.findSeasonIdsByPhase(PhaseType.REGULAR, PhaseLayout.GROUPS, SeasonFormat.SWISS);
    }

    @Transactional(readOnly = true)
    public SeasonPhaseGroup findGroup(UUID groupId) {
        return seasonPhaseGroupRepository.findById(groupId)
                .orElseThrow(() -> new EntityNotFoundException("SeasonPhaseGroup", groupId));
    }

    /** The sort index behind the last group of the phase, 0 for the first group. */
    @Transactional(readOnly = true)
    public int nextGroupSortIndex(UUID phaseId) {
        return findGroups(phaseId).stream().mapToInt(group -> group.getSortIndex() + 1).max().orElse(0);
    }

    @Transactional(readOnly = true)
    public List<PhaseTeam> findPhaseTeams(UUID phaseId) {
        return phaseTeamRepository.findByPhaseId(phaseId);
    }

    @Transactional(readOnly = true)
    public List<PhaseTeam> findPhaseTeams(UUID phaseId, UUID groupId) {
        return phaseTeamRepository.findByPhaseIdAndGroupId(phaseId, groupId);
    }

    /**
     * Service-side data preparation for the roster editor — single repo call per CLAUDE.md
     * "Keep Thymeleaf Templates Lean".
     */
    @Transactional(readOnly = true)
    public RosterEditorState getRosterEditorState(UUID phaseId) {
        var pts = phaseTeamRepository.findByPhaseId(phaseId);
        var assignedTeamIds = pts.stream()
                .map(pt -> pt.getTeam().getId())
                .collect(Collectors.toSet());
        var currentGroupByTeamId = pts.stream()
                .filter(pt -> pt.getGroup() != null)
                .collect(Collectors.toMap(
                        pt -> pt.getTeam().getId(),
                        pt -> pt.getGroup().getId()));
        return new RosterEditorState(assignedTeamIds, currentGroupByTeamId);
    }

    /**
     * Returns the places of the phase, or of one of its groups. A replaced team follows the team that
     * took its place, because its matches stay in the season.
     */
    @Transactional(readOnly = true)
    public List<RosterRow> getRoster(UUID phaseId, UUID groupId) {
        var season = findById(phaseId).getSeason();
        var allPlaces = phaseTeamRepository.findByPhaseId(phaseId);
        var placedTeamIds = allPlaces.stream().map(place -> place.getTeam().getId()).collect(Collectors.toSet());
        var replaced = season.getSeasonTeams().stream().filter(SeasonTeam::isReplaced)
                .sorted(Comparator.comparing(SeasonTeam::getReplacedAt, Comparator.nullsFirst(Comparator.reverseOrder())))
                .toList();

        var rows = new ArrayList<RosterRow>();
        for (var place : groupId == null ? allPlaces : phaseTeamRepository.findByPhaseIdAndGroupId(phaseId, groupId)) {
            var teamId = place.getTeam().getId();
            rows.add(new RosterRow(place.getTeam(), place.getGroup(), replaced.stream()
                    .filter(st -> st.getTeam().getId().equals(teamId)).findFirst().orElse(null)));
            replaced.stream()
                    .filter(st -> st.getActiveSeasonTeam().getTeam().getId().equals(teamId))
                    .filter(st -> !placedTeamIds.contains(st.getTeam().getId()))
                    .forEach(st -> rows.add(new RosterRow(st.getTeam(), place.getGroup(), st)));
        }
        return rows;
    }

    /**
     * Creates a new {@link SeasonPhase} for the given season.
     *
     * <p>Throws {@link BusinessRuleException} if a phase of this type already exists for the
     * season, or if a REGULAR phase uses the BRACKET layout.
     *
     * <p>Roster init: REGULAR+LEAGUE auto-derives {@link PhaseTeam} rows from existing
     * {@link SeasonTeam} entries, without main teams whose sub-teams take part. All other phase types / layouts start with an empty roster.
     */
    @Transactional
    public SeasonPhase create(UUID seasonId, PhaseType type, PhaseLayout layout, int sortIndex,
                              String label, RaceScoring raceScoring, MatchScoring matchScoring,
                              SeasonFormat format, LocalDate startDate, LocalDate endDate,
                              Integer totalRounds, int legs, Integer eventDurationMinutes) {
        return create(seasonId, type, layout, sortIndex, label, raceScoring, matchScoring, format, startDate, endDate,
                totalRounds, legs, eventDurationMinutes, false);
    }

    /** Like the other overload, with the phase's tie-break rule set in the same transaction. */
    @Transactional
    public SeasonPhase create(UUID seasonId, PhaseType type, PhaseLayout layout, int sortIndex,
                              String label, RaceScoring raceScoring, MatchScoring matchScoring,
                              SeasonFormat format, LocalDate startDate, LocalDate endDate,
                              Integer totalRounds, int legs, Integer eventDurationMinutes, boolean tieBreakRaceWinner) {

        if (seasonPhaseRepository.findBySeasonIdAndPhaseType(seasonId, type).isPresent()) {
            throw new BusinessRuleException("Season already has " + type + " phase");
        }
        requireLayout(type, layout);

        var season = seasonRepository.findById(seasonId)
                .orElseThrow(() -> new EntityNotFoundException("Season", seasonId));

        var phase = new SeasonPhase(season, type, layout, sortIndex);
        phase.setLabel(label);
        phase.setRaceScoring(raceScoring);
        phase.setMatchScoring(matchScoring);
        if (format != null) {
            phase.setFormat(format);
        }
        phase.setStartDate(startDate);
        phase.setEndDate(endDate);
        phase.setTotalRounds(totalRounds);
        phase.setLegs(legs);
        phase.setEventDurationMinutes(eventDurationMinutes);
        phase.setTieBreakRaceWinner(tieBreakRaceWinner);

        phase = seasonPhaseRepository.save(phase);

        if (type == PhaseType.REGULAR && layout == PhaseLayout.LEAGUE) {
            for (Team team : season.getEligibleTeams()) {
                phaseTeamRepository.save(new PhaseTeam(phase, team));
            }
        }

        log.info("Created {} phase (layout={}) for season {}", type, layout, season.getName());
        return phase;
    }

    /**
     * Idempotent REGULAR-phase auto-bootstrap for newly-created seasons.
     *
     * <p>Null-tolerant; reuses the duplicate-check path from {@link #create} so invariants
     * are never bypassed. If a REGULAR phase already exists, returns it (idempotent — safe
     * to call after a partial save).
     */
    @Transactional
    public SeasonPhase createBootstrap(Season season) {
        var existing = seasonPhaseRepository.findBySeasonIdAndPhaseType(season.getId(), PhaseType.REGULAR);
        if (existing.isPresent()) {
            return existing.get();
        }
        return create(season.getId(), PhaseType.REGULAR, PhaseLayout.LEAGUE,
                /* sortIndex */ 0, /* label */ null,
                /* raceScoring */ null, /* matchScoring */ null,
                /* format */ null,
                /* startDate */ null, /* endDate */ null,
                /* totalRounds */ null, /* legs */ 1, /* eventDurationMinutes */ null);
    }

    /**
     * Updates mutable fields of an existing {@link SeasonPhase}.
     *
     * <p>Layout changes are blocked when matchdays exist; BRACKET layout is not valid for
     * REGULAR phases, and a PLACEMENT phase never switches to or from it. {@code phaseType} is immutable post-create — the update signature
     * intentionally omits it.
     */
    @Transactional
    public SeasonPhase update(UUID phaseId,
                              PhaseLayout layout,
                              SeasonFormat format,
                              UUID raceScoringId,
                              UUID matchScoringId,
                              LocalDate startDate,
                              LocalDate endDate,
                              Integer totalRounds,
                              int legs,
                              Integer eventDurationMinutes,
                              String label,
                              Integer sortIndex) {
        return update(phaseId, layout, format, raceScoringId, matchScoringId, startDate, endDate, totalRounds, legs,
                eventDurationMinutes, label, sortIndex, null);
    }

    /** Like the other overload; a non-null {@code tieBreakRaceWinner} changes the setting while no pairing is scored. */
    @Transactional
    public SeasonPhase update(UUID phaseId,
                              PhaseLayout layout,
                              SeasonFormat format,
                              UUID raceScoringId,
                              UUID matchScoringId,
                              LocalDate startDate,
                              LocalDate endDate,
                              Integer totalRounds,
                              int legs,
                              Integer eventDurationMinutes,
                              String label,
                              Integer sortIndex,
                              Boolean tieBreakRaceWinner) {
        scoreLocks.lockAllSeasons();
        var phase = seasonPhaseRepository.findById(phaseId)
                .orElseThrow(() -> new EntityNotFoundException("SeasonPhase", phaseId));
        if (tieBreakRaceWinner != null) applyTieBreakRule(phase, tieBreakRaceWinner);
        UUID currentScoringId = phase.getRaceScoring() == null ? null : phase.getRaceScoring().getId();
        if (!Objects.equals(currentScoringId, raceScoringId) && results.findFirstByRaceMatchdayPhaseId(phaseId).isPresent()) {
            throw new BusinessRuleException("This phase has results. Keep its race scoring and use a new phase for a different scheme.");
        }

        var matchdays = matchdayRepository.findByPhaseId(phaseId);
        if (!matchdays.isEmpty() && phase.getLayout() != layout) {
            throw new BusinessRuleException(
                    "Phase has " + matchdays.size() + " matchdays — changing layout requires deleting them first.");
        }
        if (!matchdays.isEmpty() && layout == PhaseLayout.GROUPS
                && (phase.getFormat() == SeasonFormat.SWISS) != (format == SeasonFormat.SWISS)) {
            throw new BusinessRuleException("This phase with groups has " + matchdays.size() + " matchdays. Swiss groups keep their own "
                    + "rounds and other formats share them, so delete the matchdays before you change the format");
        }
        requireLayout(phase.getPhaseType(), layout);
        if (phase.getPhaseType() == PhaseType.PLACEMENT && phase.getLayout() != layout
                && (layout == PhaseLayout.BRACKET || phase.getLayout() == PhaseLayout.BRACKET)) {
            throw new BusinessRuleException("A placement phase keeps its bracket or its table. Delete the phase and create it again to change it.");
        }

        phase.setLayout(layout);
        phase.setFormat(format);
        phase.setRaceScoring(raceScoringId != null
                ? raceScoringRepository.findById(raceScoringId)
                        .orElseThrow(() -> new EntityNotFoundException("RaceScoring", raceScoringId))
                : null);
        phase.setMatchScoring(matchScoringId != null
                ? matchScoringRepository.findById(matchScoringId)
                        .orElseThrow(() -> new EntityNotFoundException("MatchScoring", matchScoringId))
                : null);
        phase.setStartDate(startDate);
        phase.setEndDate(endDate);
        phase.setTotalRounds(totalRounds);
        phase.setLegs(legs);
        phase.setEventDurationMinutes(eventDurationMinutes);
        phase.setLabel(label);
		if (sortIndex != null) {
			phase.setSortIndex(sortIndex);
		}
        if (phase.isBracket()) {
            playoffRepository.findByPhaseId(phaseId).ifPresent(playoff -> {
                if (label != null && !label.isBlank()) playoff.setName(label);
                playoff.setStartDate(startDate);
                playoff.setEndDate(endDate);
                playoff.setEventDurationMinutes(eventDurationMinutes);
                playoffRepository.save(playoff);
            });
        }
        log.info("Updated phase {} (type={}, layout={})", phaseId, phase.getPhaseType(), layout);
        return seasonPhaseRepository.save(phase);
    }

    private static void requireLayout(PhaseType type, PhaseLayout layout) {
        if (layout == PhaseLayout.BRACKET && type == PhaseType.REGULAR) {
            throw new BusinessRuleException("BRACKET layout is only valid for PLAYOFF and PLACEMENT phases.");
        }
    }

    /** True once a match, playoff matchup or race of the phase carries a score, result, walkover or winner; byes do not count. */
    @Transactional(readOnly = true)
    public boolean hasScoredPairing(UUID phaseId) {
        return results.existsByRaceMatchdayPhaseId(phaseId)
                || matchRepository.existsScoredInPhase(phaseId)
                || playoffMatchupRepository.existsScoredInPhase(phaseId);
    }

    /** Changes the phase's tie-break rule inside the caller's transaction; rejected once a pairing is scored. */
    public void applyTieBreakRule(SeasonPhase phase, boolean enabled) {
        if (phase.isTieBreakRaceWinner() == enabled) return;
        if (phase.getId() != null && (results.findFirstByRaceMatchdayPhaseId(phase.getId()).isPresent() || hasScoredPairing(phase.getId()))) {
            throw new BusinessRuleException(TIE_BREAK_LOCKED);
        }
        phase.setTieBreakRaceWinner(enabled);
    }

    /**
     * Deletes a {@link SeasonPhase} after strict guards.
     *
     * <p>Refuses deletion when the phase has matchdays, phase-team roster entries, or a
     * bracket with decided matchups. User must clear those first — no silent cascade per CLAUDE.md
     * "No Fallback Calculations".
     */
    @Transactional
    public void delete(UUID phaseId) {
        var phase = seasonPhaseRepository.findById(phaseId)
                .orElseThrow(() -> new EntityNotFoundException("SeasonPhase", phaseId));

        var matchdayCount = matchdayRepository.findByPhaseId(phaseId).size();
        if (matchdayCount > 0) {
            throw new BusinessRuleException("Phase has " + matchdayCount + " matchdays — clear them first.");
        }
        var phaseTeamCount = phaseTeamRepository.findByPhaseId(phaseId).size();
        if (phaseTeamCount > 0) {
            throw new BusinessRuleException("Phase has " + phaseTeamCount + " teams in roster — clear them first.");
        }
        if (phase.isBracket()) {
            playoffRepository.findByPhaseId(phaseId).ifPresent(this::deleteUndecidedBracket);
        }
        log.info("Deleting phase {} ({})", phaseId, phase.getPhaseType());
        seasonPhaseRepository.delete(phase);
    }

    private void deleteUndecidedBracket(Playoff playoff) {
        var matchups = playoffMatchupRepository.findByRoundPlayoffId(playoff.getId());
        if (matchups.stream().anyMatch(PlayoffMatchup::isSettled)) {
            throw new BusinessRuleException("The bracket has decided matchups. Reopen them first.");
        }
        if (matchups.stream().anyMatch(matchup -> incidentContexts.findByPlayoffMatchupId(matchup.getId()).isPresent())) {
            throw new BusinessRuleException("The bracket has incident reports and stays.");
        }
        matchups.forEach(matchup -> {
            matchup.setNextMatchup(null);
            matchup.setLoserNextMatchup(null);
        });
        playoffMatchupRepository.saveAllAndFlush(matchups);
        playoffRepository.delete(playoff);
        playoffRepository.flush();
    }

    /**
     * Creates a new {@link SeasonPhaseGroup} for the given phase.
     */
    @Transactional
    public SeasonPhaseGroup createGroup(UUID phaseId, String name, int sortIndex) {
        var phase = findById(phaseId);
        var group = new SeasonPhaseGroup(phase, name, sortIndex);
        var saved = seasonPhaseGroupRepository.save(group);
        log.info("Created group '{}' (sortIndex={}) for phase {}", sanitize(name), sortIndex, phaseId);
        return saved;
    }

    /**
     * Updates name and/or sortIndex of an existing {@link SeasonPhaseGroup}.
     */
    @Transactional
    public SeasonPhaseGroup updateGroup(UUID groupId, String name, Integer sortIndex) {
        var group = seasonPhaseGroupRepository.findById(groupId)
                .orElseThrow(() -> new EntityNotFoundException("SeasonPhaseGroup", groupId));
        group.setName(name);
		if (sortIndex != null) {
			group.setSortIndex(sortIndex);
		}
        log.info("Updated group {} ({})", groupId, sanitize(name));
        return seasonPhaseGroupRepository.save(group);
    }

    /**
     * Deletes a {@link SeasonPhaseGroup}. Refuses deletion when the group has team
     * assignments or matchdays.
     */
    @Transactional
    public void deleteGroup(UUID groupId) {
        var group = seasonPhaseGroupRepository.findById(groupId)
                .orElseThrow(() -> new EntityNotFoundException("SeasonPhaseGroup", groupId));

        var teamCount = phaseTeamRepository.findByPhaseIdAndGroupId(group.getPhase().getId(), groupId).size();
        if (teamCount > 0) {
            throw new BusinessRuleException("Group has " + teamCount + " teams — reassign them first.");
        }
        var matchdayCount = matchdayRepository.findByGroupId(groupId).size();
        if (matchdayCount > 0) {
            throw new BusinessRuleException("Group has " + matchdayCount + " matchdays — clear them first.");
        }
        log.info("Deleting group {} ({})", groupId, group.getName());
        seasonPhaseGroupRepository.delete(group);
    }

    /**
     * Assigns a team to a phase (and optionally a group within that phase).
     *
     * @param groupId nullable — null for LEAGUE-layout phases, non-null for GROUPS-layout
     */
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public PhaseTeam assignTeamToPhase(UUID phaseId, UUID teamId, UUID groupId) {
        scoreLocks.lockPhase(phaseId);
        var phase = findById(phaseId);
        var team = teamRepository.findById(teamId).orElseThrow(() -> new EntityNotFoundException("Team", teamId));
        requirePlace(phase.getSeason(), team, Set.of());
        var pt = new PhaseTeam(phase, team);
        if (groupId != null) {
            pt.setGroup(groupOfPhase(phase, groupId));
        }
        var saved = phaseTeamRepository.save(pt);
        log.info("Assigned team {} to phase {} (group={})", teamId, phaseId, groupId);
        return saved;
    }

    /**
     * Every phase place of a season is given through this check: a main team and its sub-teams never both hold one.
     *
     * @param leaving the teams whose places end with this change
     */
    @Transactional(readOnly = true)
    public void requirePlace(Season season, Team team, Collection<UUID> leaving) {
        MainTeamRule.requirePlace(season, team, phaseTeamRepository.findByPhaseSeasonId(season.getId()).stream()
                .map(PhaseTeam::getTeam).filter(holder -> !leaving.contains(holder.getId())).toList());
    }

    /**
     * Bulk diff-save for the roster editor.
     *
     * <p>Compares the submitted {@link Assignment} list against the current {@link PhaseTeam} rows
     * and applies minimal inserts, updates (group change), and deletes in a single transaction.
     * Rejects a removal or group change that would take matches of the team out of the standings.
     */
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void assignTeamsToPhase(UUID phaseId, List<Assignment> assignments) {
        scoreLocks.lockPhase(phaseId);
        var phase = seasonPhaseRepository.findById(phaseId)
                .orElseThrow(() -> new EntityNotFoundException("SeasonPhase", phaseId));

        var existing = phaseTeamRepository.findByPhaseId(phaseId);
        var existingByTeamId = existing.stream()
                .collect(Collectors.toMap(pt -> pt.getTeam().getId(), pt -> pt));

        var requested = assignments.stream().filter(Assignment::included)
                .collect(Collectors.toMap(Assignment::teamId, Function.identity(), (first, last) -> last));
        existing.forEach(place -> requireMatchesKept(place, requested));
        requested.values().stream().filter(added -> !existingByTeamId.containsKey(added.teamId())).forEach(added ->
                teamRepository.findById(added.teamId()).ifPresent(team -> requireMatchesKept(new PhaseTeam(phase, team), requested)));

        requireMainTeamsApart(phase, existingByTeamId.keySet(), requested.keySet());

        Set<UUID> includedTeamIds = new HashSet<>();
        for (var a : assignments) {
			if (!a.included()) {
				continue;
			}
            includedTeamIds.add(a.teamId());

            var pt = existingByTeamId.get(a.teamId());
            if (pt == null) {
                // INSERT
                requireNotReplaced(phase.getSeason(), a.teamId());
                var team = teamRepository.findById(a.teamId())
                        .orElseThrow(() -> new EntityNotFoundException("Team", a.teamId()));
                var newPt = new PhaseTeam(phase, team);
                if (a.groupId() != null) {
                    newPt.setGroup(groupOfPhase(phase, a.groupId()));
                }
                phaseTeamRepository.save(newPt);
            } else {
                // UPDATE only if group changed
                UUID currentGroupId = pt.getGroup() != null ? pt.getGroup().getId() : null;
                if (!Objects.equals(currentGroupId, a.groupId())) {
                    pt.setGroup(a.groupId() != null ? groupOfPhase(phase, a.groupId()) : null);
                    phaseTeamRepository.save(pt);
                }
            }
        }
        // DELETE removed
        for (var pt : existing) {
            if (!includedTeamIds.contains(pt.getTeam().getId())) {
                phaseTeamRepository.delete(pt);
            }
        }
        log.info("Assigned {} teams to phase {} (existing: {})", includedTeamIds.size(), phaseId, existing.size());
    }

    /** Only new places are checked, so that a historic season with both kinds can still be saved. */
    private void requireMainTeamsApart(SeasonPhase phase, Set<UUID> existing, Set<UUID> requested) {
        var season = phase.getSeason();
        var holders = new ArrayList<>(phaseTeamRepository.findByPhaseSeasonId(season.getId()).stream()
                .filter(place -> !place.getPhase().getId().equals(phase.getId())).map(PhaseTeam::getTeam).toList());
        holders.addAll(teamRepository.findAllById(requested));
        holders.stream().filter(team -> requested.contains(team.getId()) && !existing.contains(team.getId())).toList()
                .forEach(team -> MainTeamRule.requirePlace(season, team, holders));
    }

    private static void requireNotReplaced(Season season, UUID teamId) {
        season.getSeasonTeams().stream()
                .filter(st -> st.isReplaced() && st.getTeam().getId().equals(teamId))
                .findFirst()
                .ifPresent(st -> {
                    throw new BusinessRuleException(st.getTeam().getShortName() + " was replaced by "
                            + st.getActiveSeasonTeam().getTeam().getShortName() + ", which holds its place");
                });
    }

    private void requireMatchesKept(PhaseTeam place, Map<UUID, Assignment> assignments) {
        var group = place.getGroup();
        var requested = assignments.get(place.getTeam().getId());
        boolean regrouped = requested != null && !Objects.equals(group == null ? null : group.getId(), requested.groupId());
        if (requested != null && !regrouped) {
            return;
        }
        var counted = countedMatches(place).stream()
                .filter(match -> !regrouped || leavesGroup(match, place, requested.groupId(), assignments))
                .count();
        if (counted == 0) {
            return;
        }
        String matches = place.getTeam().getShortName() + " has " + counted + (counted == 1 ? " match" : " matches");
        throw new BusinessRuleException(regrouped
                ? matches + (group == null ? " against teams of another group. "
                        : " in group '" + group.getName() + "', which the standings would lose. ")
                        + "Move its opponents too, or delete these matches first"
                : matches + " in this phase, which the standings would lose. "
                        + "Replace the team in the season, or delete its matches first");
    }

    /** True when the new group separates the team from its opponent, or from a matchday that belongs to its old group. */
    private static boolean leavesGroup(Match match, PhaseTeam place, UUID newGroupId, Map<UUID, Assignment> assignments) {
        var own = match.getMatchday().getGroup();
        if (own != null) {
            return place.getGroup() == null ? !own.getId().equals(newGroupId) : own.getId().equals(place.getGroup().getId());
        }
        var season = place.getPhase().getSeason();
        return Stream.of(match.getHomeTeam(), match.getAwayTeam()).filter(Objects::nonNull)
                .map(team -> season.activeTeam(team).getId()).filter(id -> !id.equals(place.getTeam().getId()))
                .map(assignments::get).filter(Objects::nonNull)
                .anyMatch(opponent -> opponent.groupId() != null && !opponent.groupId().equals(newGroupId));
    }

    /** The team's own matches and those of the teams it replaced; a bracket phase has no standings table. */
    private List<Match> countedMatches(PhaseTeam place) {
        var phase = place.getPhase();
        if (phase.isBracket()) {
            return List.of();
        }
        var successors = phase.getSeason().buildSuccessionMap();
        UUID teamId = place.getTeam().getId();
        return matchRepository.findByMatchdayPhaseId(phase.getId()).stream()
                .filter(match -> Stream.of(match.getHomeTeam(), match.getAwayTeam()).filter(Objects::nonNull)
                        .anyMatch(team -> successors.getOrDefault(team.getId(), team.getId()).equals(teamId)))
                .toList();
    }

    private SeasonPhaseGroup groupOfPhase(SeasonPhase phase, UUID groupId) {
        var group = seasonPhaseGroupRepository.findById(groupId)
                .orElseThrow(() -> new EntityNotFoundException("SeasonPhaseGroup", groupId));
        if (!group.getPhase().getId().equals(phase.getId())) {
            throw new BusinessRuleException("Group '" + group.getName() + "' does not belong to this phase");
        }
        return group;
    }
}
