package org.ctc.domain.service;

import static org.ctc.util.LogSanitizer.sanitize;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.DuplicateMatchdayException;
import org.ctc.domain.exception.DuplicateSortOrderException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.exception.ValidationException;
import org.ctc.domain.model.LineupTargetRules;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TieBreakRule;
import org.ctc.domain.model.WalkoverScoring;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class MatchdayService {
    private final PickLifecycleGuard pickGuard;
    private final IncidentLifecycleGuard incidentGuard;
    private final RacePenaltyLifecycleGuard penaltyGuard;
    private final RaceDisqualificationLifecycleGuard disqualificationGuard;

    private final MatchdayRepository matchdayRepository;
    private final SeasonRepository seasonRepository;
    private final RaceLineupRepository raceLineupRepository;
    private final SeasonPhaseService seasonPhaseService;
    private final RaceRepository raceRepository;
    private final MatchRepository matchRepository;
    private final EntityManager entityManager;
    private final ScoringService scoringService;
    private final MatchGroupService matchGroups;

    public record MatchdayData(UUID id, String label, int sortIndex, String groupName) {}

    /** {@code matchdays} are those of phases with a table; {@code knockoutRaces} says that there are races of a bracket besides them. */
    public record MatchdayListData(List<Matchday> matchdays, UUID selectedSeasonId, List<Season> seasons, boolean knockoutRaces) {}

    public record MatchdayDetailData(Matchday matchday, Map<UUID, LineupStatus> lineupStatus,
                                      boolean hasMatches, boolean hasSchedule, long scheduleMissingCount,
                                      boolean hasResults, Map<UUID, RaceCarPresentation> carPresentations,
                                      Map<UUID, List<Race>> legsByMatch, Map<UUID, String> raceLabels, Map<UUID, String> matchGroups,
                                      List<SeasonPhaseGroup> groups) {}

    public List<Season> getAllSeasons() {
        return seasonRepository.findAll();
    }

    public Season findSeasonById(UUID id) {
        return seasonRepository.findById(id).orElse(null);
    }

    public MatchdayListData getMatchdayList(UUID seasonId) {
        List<Matchday> matchdays;
        UUID selectedSeasonId = null;

        if (seasonId != null) {
            matchdays = matchdayRepository.findBySeasonIdOrderBySortIndexAsc(seasonId);
            selectedSeasonId = seasonId;
        } else {
            var activeSeason = seasonRepository.findByActiveTrue();
            if (activeSeason.isPresent()) {
                matchdays = matchdayRepository.findBySeasonIdOrderBySortIndexAsc(activeSeason.get().getId());
                selectedSeasonId = activeSeason.get().getId();
            } else {
                matchdays = matchdayRepository.findAll();
            }
        }

        var withTable = matchdays.stream().filter(day -> !day.getPhase().isBracket()).toList();
        return new MatchdayListData(withTable, selectedSeasonId, seasonRepository.findAll(), withTable.size() < matchdays.size());
    }

    /** A playoff or placement race of a matchday; the scores are null until there is a result. */
    public record KnockoutRace(Race race, PlayoffMatchup matchup, Integer homeScore, Integer awayScore) {
        public boolean isHomeForfeit() { return forfeits(race.getHomeTeam()); }
        public boolean isAwayForfeit() { return forfeits(race.getAwayTeam()); }
        private boolean forfeits(Team team) {
            return team != null && matchup.getWalkoverTeam() != null && matchup.getWalkoverTeam().getId().equals(team.getId());
        }
        public String homeOutcome() { return outcome(homeScore, awayScore); }
        public String awayOutcome() { return outcome(awayScore, homeScore); }
        private static String outcome(Integer own, Integer other) {
            if (own == null) return "match-score-value--dim";
            return own > other ? "score-win" : own < other ? "score-loss" : "score-draw";
        }
    }

    /** True when the matchday only holds races of a bracket, whose pairings are matchups instead of matches. */
    public boolean isKnockout(UUID matchdayId) {
        return matchdayRepository.findById(matchdayId).map(day -> day.getPhase().isBracket()).orElse(false);
    }

    /** Knockout races have a matchup instead of a match. */
    public List<KnockoutRace> knockoutRaces(UUID matchdayId) {
        return raceRepository.findByMatchdayId(matchdayId).stream().filter(race -> race.getPlayoffMatchup() != null)
                .sorted(Comparator.comparing(Race::getDateTime, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(this::knockoutRace).toList();
    }

    private KnockoutRace knockoutRace(Race race) {
        if (race.getHomeTeam() == null || race.getResults().isEmpty() && !WalkoverScoring.isWalkover(race)) {
            return new KnockoutRace(race, race.getPlayoffMatchup(), null, null);
        }
        var totals = scoringService.calculateRaceTotals(race, race.getHomeTeam().getId());
        return new KnockoutRace(race, race.getPlayoffMatchup(), totals.home().official(), totals.away().official());
    }

    public MatchdayDetailData getMatchdayDetail(UUID id) {
        var matchday = matchdayRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Matchday", id));
        var lineups = raceLineupRepository.findByRaceMatchdayId(id);
        var nonByeMatches = matchday.getMatches().stream().filter(m -> !m.isBye()).toList();
        boolean hasMatches = !nonByeMatches.isEmpty();
        boolean hasSchedule = nonByeMatches.stream()
                .anyMatch(m -> m.getRaces().stream().anyMatch(r -> r.getDateTime() != null));
        long matchesWithDateTime = nonByeMatches.stream()
                .filter(m -> m.getRaces().stream().anyMatch(r -> r.getDateTime() != null)).count();
        long scheduleMissingCount = nonByeMatches.size() - matchesWithDateTime;
        boolean hasResults = nonByeMatches.stream()
                .anyMatch(m -> m.getWalkoverTeam() != null || m.getHomeScore() != null && m.getAwayScore() != null);
        return new MatchdayDetailData(matchday, lineupStatus(matchday, lineups), hasMatches, hasSchedule, scheduleMissingCount, hasResults,
                RaceCarPresentation.forRaces(matchday.getRaces()),
                matchday.getMatches().stream().collect(Collectors.toMap(Match::getId, match -> TieBreakRule.ordered(match.getRaces()))),
                RaceNumbering.labels(matchday.getMatches().stream().flatMap(match -> match.getRaces().stream()).toList()),
                matchGroups.matchGroupNames(matchday.getMatches()), shownGroups(matchday));
    }

    /** How many races of a match have a lineup for both teams, and the first race without one. */
    public record LineupStatus(long entered, int races, UUID missingRaceId) {
        public boolean isComplete() {
            return missingRaceId == null;
        }
    }

    /** Matches without an opponent, without a race, decided by walkover or by a quick score alone need no lineup. */
    private static Map<UUID, LineupStatus> lineupStatus(Matchday matchday, List<RaceLineup> lineups) {
        var byRace = lineups.stream().collect(Collectors.groupingBy(row -> row.getRace().getId()));
        var status = new HashMap<UUID, LineupStatus>();
        for (var match : matchday.getMatches()) {
            if (!match.hasTwoTeams() || match.getWalkoverTeam() != null || match.getRaces().isEmpty() || onlyQuickScore(match)) continue;
            var missing = TieBreakRule.ordered(match.getRaces()).stream()
                    .filter(race -> !hasBothLineups(race, byRace.getOrDefault(race.getId(), List.of()))).toList();
            status.put(match.getId(), new LineupStatus(match.getRaces().size() - missing.size(), match.getRaces().size(),
                    missing.isEmpty() ? null : missing.getFirst().getId()));
        }
        return status;
    }

    private static boolean hasBothLineups(Race race, List<RaceLineup> rows) {
        var home = race.getHomeTeam();
        var away = race.getAwayTeam();
        return rows.stream().anyMatch(row -> LineupTargetRules.fieldedFor(row.getTeam(), home, away))
                && rows.stream().anyMatch(row -> LineupTargetRules.fieldedFor(row.getTeam(), away, home));
    }

    private static boolean onlyQuickScore(Match match) {
        return match.getHomeScore() != null && match.getAwayScore() != null
                && match.getRaces().stream().allMatch(race -> race.getResults().isEmpty());
    }

    /** The groups with a match on this matchday; a matchday of one group needs no separate graphics. */
    private List<SeasonPhaseGroup> shownGroups(Matchday matchday) {
        var phase = matchday.getPhase();
        if (phase.getLayout() != PhaseLayout.GROUPS) return List.of();
        var groups = matchGroups.of(phase);
        var shown = phase.getGroups().stream()
                .filter(group -> matchday.getMatches().stream().anyMatch(match -> groups.contains(match, group.getId()))).toList();
        return shown.size() < 2 ? List.of() : shown;
    }

    /** The confirmation text per matchday: what a deletion removes and what stays behind outside the database. */
    public Map<UUID, String> deletionWarnings(List<Matchday> matchdays) {
        var ids = matchdays.stream().map(Matchday::getId).toList();
        var scoredRaces = raceRepository.countRacesWithResults(ids).stream()
                .collect(Collectors.toMap(RaceRepository.ScoredRaces::getMatchdayId, RaceRepository.ScoredRaces::getRaces));
        var decidedMatches = matchRepository.findMatchdayIdsOfMatchesDecidedWithoutResults(ids).stream()
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
        var channels = matchRepository.findByMatchdayIdInAndDiscordChannelIdIsNotNull(ids).stream()
                .collect(Collectors.groupingBy(match -> match.getMatchday().getId(), Collectors.mapping(
                        match -> match.getHomeTeam().getShortName() + " vs "
                                + (match.getAwayTeam() == null ? "bye" : match.getAwayTeam().getShortName()), Collectors.toList())));
        return matchdays.stream().collect(Collectors.toMap(Matchday::getId, matchday ->
                deletionWarning(scoredRaces.getOrDefault(matchday.getId(), 0L), decidedMatches.getOrDefault(matchday.getId(), 0L),
                        channels.getOrDefault(matchday.getId(), List.of()))));
    }

    private static String deletionWarning(long scoredRaces, long decidedMatches, List<String> channels) {
        var text = new StringBuilder("Really delete this matchday?");
        if (scoredRaces > 0) {
            text.append(' ').append(scoredRaces).append(scoredRaces == 1
                    ? " race with recorded results is deleted with it." : " races with recorded results are deleted with it.");
        }
        if (decidedMatches > 0) {
            text.append(' ').append(decidedMatches).append(decidedMatches == 1
                    ? " match decided by a quick score or walkover is deleted with it."
                    : " matches decided by a quick score or walkover are deleted with it.");
        }
        if (!channels.isEmpty()) {
            text.append(channels.size() == 1 ? " The Discord channel of " : " The Discord channels of ")
                    .append(channels.stream().sorted().collect(Collectors.joining(", ")))
                    .append(channels.size() == 1 ? " stays." : " stay.");
        }
        if (scoredRaces > 0 || decidedMatches > 0 || !channels.isEmpty()) {
            text.append(" Discord posts and calendar events are not removed.");
        }
        return text.toString();
    }

    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Matchday saveMatchday(String label, int sortIndex, UUID seasonId, UUID matchdayId, UUID groupId) {
        var season = seasonRepository.findByIdForUpdate(seasonId)
                .orElseThrow(() -> new EntityNotFoundException("Season", seasonId));

        Matchday matchday;
        if (matchdayId != null) {
            matchday = matchdayRepository.findById(matchdayId)
                    .orElseThrow(() -> new EntityNotFoundException("Matchday", matchdayId));
            entityManager.refresh(matchday, LockModeType.PESSIMISTIC_WRITE);
            if (!matchday.getSeason().getId().equals(season.getId())) {
                throw new BusinessRuleException("A matchday cannot move to another season");
            }
            if (!matchday.getLabel().equalsIgnoreCase(label)) requireNewLabel(matchday.getPhase(), label);
            matchday.setLabel(label);
        } else {
            matchday = new Matchday(seasonPhaseService.findRegularPhase(season.getId()), label, sortIndex);
            if (groupId == null && !groupsOf(matchday.getPhase()).isEmpty()) {
                throw new ValidationException("Choose the group this matchday belongs to");
            }
            requireNewLabel(matchday.getPhase(), label);
        }
        boolean moved = matchdayId == null || matchday.getSortIndex() != sortIndex
                || !Objects.equals(matchday.getGroup() == null ? null : matchday.getGroup().getId(), groupId);
        matchday.setSortIndex(sortIndex);
        assignGroup(matchday, groupId);
        if (moved) requireFreeSortIndex(matchday);

        matchdayRepository.save(matchday);
        log.info("Saved matchday: {} (season {})", sanitize(label), seasonId);
        return matchday;
    }

    /** In a phase with groups one matchday holds the matches of all of them, so a second one of that name is a mistake. */
    private void requireNewLabel(SeasonPhase phase, String label) {
        if (phase.getLayout() == PhaseLayout.GROUPS && !seasonPhaseService.keepsMatchdaysPerGroup(phase)
                && matchdayRepository.findByPhaseIdOrderBySortIndexAsc(phase.getId()).stream()
                .anyMatch(other -> other.getLabel().strip().equalsIgnoreCase(label.strip()))) {
            throw new DuplicateMatchdayException("'" + label + "' already exists. One matchday holds the matches of all groups of its phase");
        }
    }

    /** Graphics read from the sort order which matchdays came before, so two of them must not share one. */
    private void requireFreeSortIndex(Matchday matchday) {
        var others = matchdayRepository.findByPhaseIdOrderBySortIndexAsc(matchday.getPhase().getId()).stream()
                .filter(other -> !other.getId().equals(matchday.getId())).toList();
        others.stream().filter(matchday::sharesSortOrderWith).findFirst().ifPresent(other -> {
            throw new DuplicateSortOrderException("Sort order %d already belongs to '%s'. The next free number is %d"
                    .formatted(matchday.getSortIndex(), other.getLabel(), nextSortIndex(others)));
        });
    }

    /** The sort order of a new matchday in the season's regular phase. */
    @Transactional(readOnly = true)
    public int nextSortIndex(UUID seasonId) {
        return seasonPhaseService.findByType(seasonId, PhaseType.REGULAR)
                .map(phase -> nextSortIndex(matchdayRepository.findByPhaseIdOrderBySortIndexAsc(phase.getId()))).orElse(0);
    }

    private static int nextSortIndex(List<Matchday> matchdays) {
        return matchdays.stream().mapToInt(Matchday::getSortIndex).max().orElse(-1) + 1;
    }

    /** The groups a matchday must choose from; only the rounds of a Swiss phase with groups belong to one. */
    @Transactional(readOnly = true)
    public List<SeasonPhaseGroup> getSelectableGroups(UUID seasonId, UUID matchdayId) {
        var phase = matchdayId != null
                ? matchdayRepository.findById(matchdayId).map(Matchday::getPhase)
                : seasonPhaseService.findByType(seasonId, PhaseType.REGULAR);
        return phase.map(this::groupsOf).orElse(List.of());
    }

    private List<SeasonPhaseGroup> groupsOf(SeasonPhase phase) {
        return seasonPhaseService.keepsMatchdaysPerGroup(phase) ? seasonPhaseService.findGroups(phase.getId()) : List.of();
    }

    private void assignGroup(Matchday matchday, UUID groupId) {
        var current = matchday.getGroup();
        if (groupId == null || current != null && current.getId().equals(groupId)) {
            return;
        }
        var group = groupsOf(matchday.getPhase()).stream().filter(candidate -> candidate.getId().equals(groupId))
                .findFirst().orElseThrow(() -> new ValidationException("The group does not belong to the phase of this matchday"));
        requireTeamsInGroup(matchday, group);
        matchday.setGroup(group);
    }

    private void requireTeamsInGroup(Matchday matchday, SeasonPhaseGroup group) {
        var placed = seasonPhaseService.findPhaseTeams(matchday.getPhase().getId(), group.getId()).stream()
                .map(place -> place.getTeam().getId()).collect(Collectors.toSet());
        matchday.getMatches().stream()
                .flatMap(match -> Stream.of(match.getHomeTeam(), match.getAwayTeam()).filter(Objects::nonNull))
                .filter(team -> !placed.contains(matchday.getSeason().activeTeam(team).getId()))
                .findFirst()
                .ifPresent(team -> {
                    throw new ValidationException("This matchday has a match of " + team.getShortName()
                            + ", which has no place in group '" + group.getName() + "'");
                });
    }

    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public UUID deleteMatchday(UUID id) {
        var matchday = matchdayRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Matchday", id));
        var seasonId = matchday.getSeason().getId();
        seasonRepository.findByIdForUpdate(seasonId).orElseThrow();
        raceRepository.findBySeasonForSelectionUpdate(seasonId);
        for (var match : matchday.getMatches()) {
            entityManager.refresh(match, LockModeType.PESSIMISTIC_WRITE);
            if (!id.equals(match.getMatchday().getId())) {
                throw new BusinessRuleException("Pairings moved while deleting. Reload the matchday and try again.");
            }
        }
        for (var race : matchday.getRaces()) {
            var current = raceRepository.findByIdForSelectionUpdate(race.getId()).orElseThrow();
            if (!id.equals(current.getMatchday().getId())) {
                throw new BusinessRuleException("Races moved while deleting. Reload the matchday and try again.");
            }
        }
        entityManager.refresh(matchday, LockModeType.PESSIMISTIC_WRITE);
        matchday.getRaces().forEach(PlayoffDecisionGuard::requireOpen);
        pickGuard.requireNoHistory(matchday.getRaces());
        incidentGuard.requireNoHistory(matchday.getRaces());
        penaltyGuard.requireNoHistory(matchday.getRaces());
        disqualificationGuard.requireNoHistory(matchday.getRaces());
        matchday.getMatches().forEach(incidentGuard::requireMatchDeletion);
        var races = Stream.concat(matchday.getRaces().stream(),
                matchday.getMatches().stream().flatMap(match -> match.getRaces().stream())).distinct().toList();
        raceLineupRepository.deleteAll(raceLineupRepository.findByRaceIdIn(races.stream().map(Race::getId).toList()));
        var scoredMatchups = ScoringService.scoredMatchups(races);
        matchdayRepository.delete(matchday);
        matchdayRepository.flush();
        PlayoffRaceNames.renameAfterDeletion(races, raceRepository, matchdayRepository);
        scoredMatchups.forEach(scoringService::recomputePlayoffMatchupScores);
        log.info("Deleted matchday: {}", matchday.getLabel());
        return seasonId;
    }

    /**
     * Returns all matchdays of a phase, ordered by {@code sortIndex} ascending.
     */
    public List<Matchday> findByPhaseId(UUID phaseId) {
        return matchdayRepository.findByPhaseIdOrderBySortIndexAsc(phaseId);
    }

    /** The matchdays of the phase with a match of the group, and those that belong to it, by {@code sortIndex}. */
    public List<Matchday> findByPhaseIdAndGroupId(UUID phaseId, UUID groupId) {
        var matchdays = matchdayRepository.findByPhaseIdOrderBySortIndexAsc(phaseId);
        if (matchdays.isEmpty()) return matchdays;
        var groups = matchGroups.of(matchdays.getFirst().getPhase());
        return matchdays.stream()
                .filter(matchday -> matchday.getGroup() != null && matchday.getGroup().getId().equals(groupId)
                        || matchday.getMatches().stream().anyMatch(match -> groups.contains(match, groupId)))
                .toList();
    }

    public List<MatchdayData> getMatchdaysBySeason(UUID seasonId) {
        return matchdayRepository.findBySeasonIdOrderBySortIndexAsc(seasonId).stream()
                .map(md -> new MatchdayData(md.getId(), md.getLabel(), md.getSortIndex(),
                        md.getGroup() == null ? null : md.getGroup().getName()))
                .toList();
    }

    @Transactional
    /**
     * Creates a matchday inline (JSON API) bound to the season's REGULAR phase. The duplicate-label
     * guard and {@code sortIndex} computation are scoped to the REGULAR phase to avoid cross-phase
     * collisions with PLAYOFF matchdays (which use sortIndex &gt;= 100).
     */
    public MatchdayData createInline(UUID seasonId, String label) {
        var season = seasonRepository.findByIdForUpdate(seasonId)
                .orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
        var regular = seasonPhaseService.findRegularPhase(season.getId());

        if (!groupsOf(regular).isEmpty()) {
            throw new ValidationException("This Swiss season has groups. Create the round on the Matchdays page and choose its group");
        }

        // Scope to the REGULAR phase: a season-wide lookup would (1) let playoff matchdays
        // (sortIndex >= 100) poison the next REGULAR sortIndex and (2) make the duplicate-label
        // check collide across phases.
        var existingMatchdays = matchdayRepository.findByPhaseIdOrderBySortIndexAsc(regular.getId());

        boolean duplicateLabel = existingMatchdays.stream()
                .anyMatch(md -> md.getLabel().strip().equalsIgnoreCase(label.strip()));
        if (duplicateLabel) {
            throw new BusinessRuleException("Matchday label already exists in this season: " + label);
        }

        int nextSortIndex = existingMatchdays.stream()
                .mapToInt(Matchday::getSortIndex)
                .max()
                .orElse(0) + 1;

        var matchday = matchdayRepository.save(new Matchday(regular, label, nextSortIndex));
        log.info("Created matchday inline: {} (season {})", matchday.getLabel(), season.getName());

        return new MatchdayData(matchday.getId(), matchday.getLabel(), matchday.getSortIndex(), null);
    }
}
