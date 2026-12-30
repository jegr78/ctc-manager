package org.ctc.domain.service;

import static org.ctc.util.LogSanitizer.sanitize;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.dto.SignupTeamOptions;
import org.ctc.admin.dto.TeamParentField;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.exception.TeamParentException;
import org.ctc.domain.model.MainTeamRule;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.stats.StatsPeriod;
import org.springframework.orm.jpa.EntityManagerFactoryUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Decides which team can be the parent of another one and changes it without moving stored points between the sides of a race. */
@Slf4j
@Service
@RequiredArgsConstructor
public class TeamParentService {

    private static final int NAMED_MATCHDAYS = 3;

    private final TeamRepository teams;
    private final SeasonRepository seasons;
    private final RaceRepository races;
    private final RaceLineupRepository lineups;
    private final MatchRepository matches;
    private final PlayoffMatchupRepository matchups;
    private final SeasonManagementService seasonManagement;
    private final PhaseTeamRepository phaseTeams;
    private final ScoringService scoring;
    private final ScoreWriteLockService locks;
    private final EntityManager entityManager;
    private final DriverOrganisationRule organisations;

    @Transactional(readOnly = true)
    public TeamParentField field(UUID teamId, UUID chosenId) {
        var team = teams.findById(teamId).orElseThrow(() -> new EntityNotFoundException("Team", teamId));
        var parents = teams.findAll().stream()
                .filter(other -> other.canBeParent() && !other.getId().equals(teamId) || other.equals(team.getParentTeam())).toList();
        var seasonsWithResults = seasonsWithResults(team);
        var chosen = chosenId == null || team.isSubTeam() && chosenId.equals(team.getParentTeam().getId()) ? null : teams.findById(chosenId).orElse(null);
        var standIns = chosen == null ? List.<Race>of() : scoredStandIns(team, chosen);
        return new TeamParentField(SignupTeamOptions.sorted(parents), team.isSubTeam() ? null : subTeamRefusal(team),
                seasonsWithResults.isEmpty() ? null : pastResults(team, seasonsWithResults),
                standIns.isEmpty() ? List.of() : List.of(recalculated(team, chosen, standIns)));
    }

    /** The team, locked until the end of the transaction, so that it cannot become a sub-team meanwhile. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Team requireParent(UUID id) {
        return teams.findById(id).map(this::locked).filter(Team::canBeParent)
                .orElseThrow(() -> new TeamParentException("This team cannot be a parent team. Choose another one."));
    }

    /**
     * Sets, changes or removes the parent team.
     *
     * @param shown     the parent the owner saw, null for none; another stored one refuses the change
     * @param parentId  the new parent, null for none
     * @param confirmed whether the owner agreed to the effects the page listed
     * @param confirmedFor the new parent for which the page listed effects, null when it listed none
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void change(UUID teamId, UUID shown, UUID parentId, boolean confirmed, UUID confirmedFor) {
        if (teamId.equals(parentId)) throw new TeamParentException("A team cannot be its own parent team.");
        lockSeasons();
        var affected = Stream.of(teamId, parentId).filter(Objects::nonNull).sorted().map(teams::findById).flatMap(Optional::stream)
                .map(this::locked).collect(Collectors.toMap(Team::getId, team -> team));
        var team = affected.get(teamId);
        if (team == null) throw new EntityNotFoundException("Team", teamId);
        var previous = team.getParentTeam();
        if (!Objects.equals(previous == null ? null : previous.getId(), shown)) {
            throw new TeamParentException("The parent team was changed meanwhile. Reload the page and try again.");
        }
        var parent = parentId == null ? null : requireParent(parentId);
        if (parent != null) requireFree(team, parent);
        if (previous != null) {
            requireNoStandIns(team, previous);
            requireNoStarts(team, previous);
        }
        var standIns = parent == null ? List.<Race>of() : scoredStandIns(team, parent);
        if (!standIns.isEmpty() && !(confirmed && parentId.equals(confirmedFor)) || !confirmed && !seasonsWithResults(team).isEmpty()) {
            throw new TeamParentException(TeamParentException.CONFIRMATION, "Confirm the effects listed here.");
        }

        var before = organisationCounts();
        if (previous != null) previous.getSubTeams().removeIf(sub -> sub.getId().equals(teamId));
        if (previous != null && parent != null && team.getLogoUrl() != null && team.getLogoUrl().equals(previous.getLogoUrl())) {
            team.setLogoUrl(parent.getLogoUrl());
        }
        team.setParentTeam(parent);
        if (parent != null) parent.getSubTeams().add(team);
        seasonManagement.followParent(team, previous);
        standIns.forEach(this::recalculate);
        requireNoAddedOrganisation(before);
        log.info("Changed the parent of team {} from {} to {}", sanitize(team.getShortName()), name(previous), name(parent));
    }

    private void recalculate(Race race) {
        try {
            scoring.aggregateMatchScores(race);
        } catch (BusinessRuleException decided) {
            var matchup = race.getPlayoffMatchup();
            var refusal = new TeamParentException(matchup == null ? decided.getMessage() : "The score of the decided matchup in the "
                    + matchup.getRound().getLabel() + " (" + StatsPeriod.StatsSeason.title(matchup.getRound().getPlayoff().getSeason())
                    + ") would change with this parent team. Reopen the matchup first.");
            refusal.initCause(decided);
            throw rolledBack(refusal);
        }
    }

    /** The page shows the stored team again, not the change that is rolled back. */
    private TeamParentException rolledBack(TeamParentException refusal) {
        entityManager.clear();
        return refusal;
    }

    /** The number of organisations per season and driver, for the drivers who raced for several. */
    private Map<UUID, Map<UUID, Integer>> organisationCounts() {
        return seasons.findAll().stream().collect(Collectors.toMap(Season::getId, season -> organisations.violations(season).stream()
                .collect(Collectors.toMap(violation -> violation.driver().getId(), violation -> violation.teams().size()))));
    }

    private void requireNoAddedOrganisation(Map<UUID, Map<UUID, Integer>> before) {
        entityManager.flush();
        var added = seasons.findAll().stream().sorted(Season.CHRONOLOGICAL).flatMap(season -> organisations.violations(season).stream()
                .filter(violation -> violation.teams().size() > before.get(season.getId()).getOrDefault(violation.driver().getId(), 1))
                .map(violation -> violation.driver().getPsnId() + " raced for " + violation.teams().stream().map(Team::getShortName)
                        .collect(Collectors.joining(" and ")) + " in " + StatsPeriod.StatsSeason.title(season))).toList();
        if (added.isEmpty()) return;
        throw rolledBack(new TeamParentException(shortened(added)
                + ". A driver races for one organisation per season, so this team cannot leave or change its organisation."));
    }

    /** Locks a team with its sub-teams in the order of a parent change, before a save that also writes the sub-teams. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockFamily(UUID teamId) {
        var subTeams = teams.findSubTeamIds(teamId);
        Stream.concat(Stream.of(teamId), subTeams.stream()).sorted().map(teams::findById).flatMap(Optional::stream).forEach(this::locked);
        if (!Set.copyOf(teams.findSubTeamIds(teamId)).equals(Set.copyOf(subTeams))) throw busy(null);
    }

    /** Before the teams, because every other writer locks the season first. */
    private void lockSeasons() {
        try {
            locks.lockAllSeasons();
        } catch (BusinessRuleException busy) {
            throw busy(busy);
        }
    }

    private Team locked(Team team) {
        try {
            entityManager.refresh(team, LockModeType.PESSIMISTIC_WRITE);
            return team;
        } catch (RuntimeException failure) {
            var known = EntityManagerFactoryUtils.convertJpaAccessExceptionIfPossible(failure);
            if (RaceSelectionConcurrency.translate(known == null ? failure : known) instanceof BusinessRuleException) throw busy(failure);
            throw failure;
        }
    }

    private static TeamParentException busy(RuntimeException cause) {
        var refusal = new TeamParentException("The team or one of its seasons is being saved elsewhere. Try again.");
        if (cause != null) refusal.initCause(cause);
        return refusal;
    }

    private void requireFree(Team team, Team parent) {
        String refusal = subTeamRefusal(team);
        if (refusal != null) throw new TeamParentException(refusal);
        requireNoStarts(team, parent);
        requireNotEntered(team, parent);
        var open = openPairings(team, parent);
        if (!open.isEmpty()) {
            throw new TeamParentException(team.getShortName() + " and " + parent.getShortName() + " still have to play against each other: "
                    + shortened(open) + ". Between a parent and its sub-team the home team would get every point. Change or delete this pairing first.");
        }
        var organisation = Stream.concat(Stream.of(parent), parent.getSubTeams().stream()).map(Team::getId).toList();
        var overlaps = lineups.findStartsOnSameMatchday(team.getId(), organisation);
        if (!overlaps.isEmpty()) {
            throw new TeamParentException("A driver may field for only one team of an organisation on a matchday, but "
                    + overlaps.stream().map(row -> overlap(row, team)).distinct().sorted().limit(NAMED_MATCHDAYS).collect(Collectors.joining("; ")) + ".");
        }
    }

    private void requireNotEntered(Team team, Team parent) {
        var both = seasons.findBySeasonTeamsTeamId(team.getId()).stream().distinct()
                .filter(season -> holdsPlace(season, team) && holdsPlace(season, parent)).sorted(Season.CHRONOLOGICAL).toList();
        if (both.isEmpty()) return;
        var competed = both.stream().filter(season -> hasResults(season, team) && hasResults(season, parent)).toList();
        if (!competed.isEmpty()) {
            throw new TeamParentException(parent.getShortName() + " cannot be the parent team of " + team.getShortName() + ", because both competed in "
                    + titles(competed) + ". " + MainTeamRule.EITHER_OR);
        }
        throw new TeamParentException(parent.getShortName() + " takes part itself in " + titles(both) + ", like " + team.getShortName() + ". "
                + MainTeamRule.EITHER_OR + " Take " + parent.getShortName() + " out of the phases of " + (both.size() == 1 ? "this season" : "these seasons") + " first.");
    }

    private boolean holdsPlace(Season season, Team team) {
        return !MainTeamRule.isReplaced(season, team) && phaseTeams.existsByPhaseSeasonIdAndTeamId(season.getId(), team.getId());
    }

    private List<String> openPairings(Team team, Team parent) {
        return Stream.concat(
                matches.findAllForBackup().stream().filter(match -> MainTeamRule.isOpen(match)
                        && MainTeamRule.pairs(match.getMatchday().getSeason(), match.getHomeTeam(), match.getAwayTeam(), team, parent))
                        .map(match -> label(match.getMatchday())),
                matchups.findAllForBackup().stream().filter(matchup -> MainTeamRule.isOpen(matchup)
                        && MainTeamRule.pairs(matchup.getRound().getPlayoff().getSeason(), matchup.getTeam1(), matchup.getTeam2(), team, parent))
                        .map(matchup -> matchup.getRound().getLabel() + " (" + StatsPeriod.StatsSeason.title(matchup.getRound().getPlayoff().getSeason()) + ")"))
                .distinct().sorted().toList();
    }

    private static String overlap(RaceLineup row, Team team) {
        return row.getDriver().getPsnId() + " drove for " + team.getShortName() + " and " + row.getTeam().getShortName()
                + " on " + label(row.getRace().getMatchday());
    }

    /** Points of such a start belong to the side of the parent team, so they would change sides with the parent. */
    private void requireNoStarts(Team team, Team parent) {
        var starts = races.findWhereTeamStartsForParent(team.getId(), parent.getId()).stream().filter(race -> !standsIn(race, team, parent)).toList();
        if (starts.isEmpty()) return;
        var meetings = starts.stream().filter(race -> isSide(race, team) && isSide(race, parent))
                .map(race -> StatsPeriod.StatsSeason.title(race.getMatchday().getSeason())).distinct().sorted().toList();
        if (!meetings.isEmpty()) {
            throw new TeamParentException(team.getShortName() + " drove against " + parent.getShortName() + " in " + String.join(", ", meetings)
                    + ". The points of a sub-team count for its parent team, so the scores of these races would change.");
        }
        var days = starts.stream().map(Race::getMatchday).map(TeamParentService::label).distinct().sorted().toList();
        throw new TeamParentException(team.getShortName() + " has drivers in races of " + parent.getShortName() + ": " + shortened(days)
                + ". Their points would count for another team. Correct the lineups of these races first.");
    }

    private void requireNoStandIns(Team team, Team previous) {
        var days = standIns(team, previous).stream().map(race -> label(race.getMatchday())).distinct().sorted().toList();
        if (days.isEmpty()) return;
        throw new TeamParentException("Races of " + previous.getShortName() + " name " + team.getShortName() + " in its place: " + shortened(days)
                + ". The parent team can only change after their results are removed: delete these races, or delete them and import them again for "
                + previous.getShortName() + ".");
    }

    private List<Race> standIns(Team team, Team parent) {
        return races.findWhereTeamStartsForParent(team.getId(), parent.getId()).stream().filter(race -> standsIn(race, team, parent)).toList();
    }

    private List<Race> scoredStandIns(Team team, Team parent) {
        return standIns(team, parent).stream().filter(race -> !race.getResults().isEmpty()).toList();
    }

    private static String recalculated(Team team, Team parent, List<Race> standIns) {
        return "These races name " + team.getShortName() + " in place of " + parent.getShortName() + ": "
                + shortened(standIns.stream().map(race -> label(race.getMatchday())).distinct().sorted().toList())
                + ". Their points then count for " + parent.getShortName() + ", so the scores and the table can change.";
    }

    /** An imported race can name a sub-team although its pairing names the parent; a playoff race belongs to its matchup. */
    private static boolean standsIn(Race race, Team team, Team parent) {
        var pairing = (race.getPlayoffMatchup() != null ? Stream.of(race.getPlayoffMatchup().getTeam1(), race.getPlayoffMatchup().getTeam2())
                : race.getMatch() != null ? Stream.of(race.getMatch().getHomeTeam(), race.getMatch().getAwayTeam()) : Stream.<Team>empty())
                .filter(Objects::nonNull).map(Team::getId).toList();
        return isSide(race, team) && !isSide(race, parent) && pairing.contains(parent.getId()) && !pairing.contains(team.getId());
    }

    private static String shortened(List<String> days) {
        return days.stream().limit(NAMED_MATCHDAYS).collect(Collectors.joining(", "))
                + (days.size() > NAMED_MATCHDAYS ? " and " + (days.size() - NAMED_MATCHDAYS) + " more" : "");
    }

    private static boolean isSide(Race race, Team team) {
        return Stream.of(race.getHomeTeam(), race.getAwayTeam()).filter(Objects::nonNull).anyMatch(side -> side.getId().equals(team.getId()));
    }

    private static String label(Matchday matchday) {
        return matchday.getLabel() + " (" + StatsPeriod.StatsSeason.title(matchday.getSeason()) + ")";
    }

    private static String subTeamRefusal(Team team) {
        if (!team.hasSubTeams()) return null;
        return "This team has sub-teams (" + team.getSubTeams().stream().map(Team::getShortName).collect(Collectors.joining(", "))
                + ") and can therefore not be a sub-team itself. Choose another parent team for them first.";
    }

    private static String titles(List<Season> seasons) {
        return seasons.stream().map(StatsPeriod.StatsSeason::title).collect(Collectors.joining(", "));
    }

    /** Seasons in which the team, or one it replaced, has a decided match or a bye; results of a replaced team belong to its successor. */
    private List<Season> seasonsWithResults(Team team) {
        return seasons.findBySeasonTeamsTeamId(team.getId()).stream().distinct().filter(season -> hasResults(season, team))
                .sorted(Season.CHRONOLOGICAL).toList();
    }

    private boolean hasResults(Season season, Team team) {
        if (season.getSeasonTeams().stream().anyMatch(entry -> entry.isReplaced() && entry.getTeam().getId().equals(team.getId()))) return false;
        Collection<UUID> own = season.getSeasonTeams().stream()
                .filter(entry -> entry.getTeam().getId().equals(team.getId()) || entry.getActiveSeasonTeam().getTeam().getId().equals(team.getId()))
                .map(entry -> entry.getTeam().getId()).toList();
        return matches.existsDecided(season.getId(), own) || matchups.existsDecided(season.getId(), own);
    }

    private static String pastResults(Team team, List<Season> seasons) {
        return team.getShortName() + " has results in " + titles(seasons)
                + ". In the all-time standings, the statistics and the career pages they count for the parent team, or for "
                + team.getShortName() + " itself without one. "
                + "The driver rankings of these seasons name the parent team as well. The marks of guest starts stay the same, and so do the team standings, "
                + "unless races of the chosen parent team are listed here before the change.";
    }

    private static String name(Team team) {
        return team == null ? "none" : sanitize(team.getShortName());
    }
}
