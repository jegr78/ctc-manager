package org.ctc.domain.service;

import static org.ctc.util.LogSanitizer.sanitize;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.dto.SignupTeamOptions;
import org.ctc.admin.dto.TeamParentField;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.exception.TeamParentException;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.stats.StatsPeriod;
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
    private final ScoreWriteLockService locks;
    private final EntityManager entityManager;

    @Transactional(readOnly = true)
    public TeamParentField field(UUID teamId) {
        var team = teams.findById(teamId).orElseThrow(() -> new EntityNotFoundException("Team", teamId));
        var parents = teams.findAll().stream()
                .filter(other -> other.canBeParent() && !other.getId().equals(teamId) || other.equals(team.getParentTeam())).toList();
        var seasonsWithResults = seasonsWithResults(team);
        return new TeamParentField(SignupTeamOptions.sorted(parents), team.isSubTeam() ? null : subTeamRefusal(team),
                seasonsWithResults.isEmpty() ? null : pastResults(team, seasonsWithResults));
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
     * @param confirmed whether the owner agreed that past results move along
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void change(UUID teamId, UUID shown, UUID parentId, boolean confirmed) {
        if (teamId.equals(parentId)) throw new TeamParentException("A team cannot be its own parent team.");
        // Before the teams, because every other writer locks the season first.
        locks.lockAllSeasons();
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
        if (previous != null) requireNoStarts(team, previous);
        var seasonsWithResults = seasonsWithResults(team);
        if (!confirmed && !seasonsWithResults.isEmpty()) {
            throw new TeamParentException(TeamParentException.CONFIRMATION, "Confirm that the past results move along.");
        }

        if (previous != null) previous.getSubTeams().removeIf(sub -> sub.getId().equals(teamId));
        team.setParentTeam(parent);
        if (parent != null) parent.getSubTeams().add(team);
        seasonManagement.followParent(team, previous);
        log.info("Changed the parent of team {} from {} to {}", sanitize(team.getShortName()), name(previous), name(parent));
    }

    private Team locked(Team team) {
        entityManager.refresh(team, LockModeType.PESSIMISTIC_WRITE);
        return team;
    }

    private void requireFree(Team team, Team parent) {
        String refusal = subTeamRefusal(team);
        if (refusal != null) throw new TeamParentException(refusal);
        requireNoStarts(team, parent);
        var organisation = Stream.concat(Stream.of(parent), parent.getSubTeams().stream()).map(Team::getId).toList();
        var overlaps = lineups.findStartsOnSameMatchday(team.getId(), organisation);
        if (!overlaps.isEmpty()) {
            throw new TeamParentException("A driver may field for only one team of an organisation on a matchday, but "
                    + overlaps.stream().map(row -> overlap(row, team)).distinct().sorted().limit(NAMED_MATCHDAYS).collect(Collectors.joining("; ")) + ".");
        }
    }

    private static String overlap(RaceLineup row, Team team) {
        return row.getDriver().getPsnId() + " drove for " + team.getShortName() + " and " + row.getTeam().getShortName()
                + " on " + label(row.getRace().getMatchday());
    }

    /** Points of such a start belong to the side of the parent team, so they would change sides with the parent. */
    private void requireNoStarts(Team team, Team parent) {
        var starts = races.findWhereTeamStartsForParent(team.getId(), parent.getId());
        if (starts.isEmpty()) return;
        var meetings = starts.stream().filter(race -> isSide(race, team) && isSide(race, parent))
                .map(race -> StatsPeriod.StatsSeason.title(race.getMatchday().getSeason())).distinct().sorted().toList();
        if (!meetings.isEmpty()) {
            throw new TeamParentException(team.getShortName() + " drove against " + parent.getShortName() + " in " + String.join(", ", meetings)
                    + ". The points of a sub-team count for its parent team, so the scores of these races would change.");
        }
        var days = starts.stream().map(Race::getMatchday).map(TeamParentService::label).distinct().sorted().toList();
        throw new TeamParentException(team.getShortName() + " has drivers in races of " + parent.getShortName() + ": "
                + days.stream().limit(NAMED_MATCHDAYS).collect(Collectors.joining(", "))
                + (days.size() > NAMED_MATCHDAYS ? " and " + (days.size() - NAMED_MATCHDAYS) + " more" : "")
                + ". Their points would count for another team. Correct the lineups of these races first.");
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

    /** Seasons in which the team, or one it replaced, has a decided match. */
    private List<Season> seasonsWithResults(Team team) {
        return seasons.findBySeasonTeamsTeamId(team.getId()).stream().distinct().filter(season -> hasResults(season, team))
                .sorted(Season.CHRONOLOGICAL).toList();
    }

    private boolean hasResults(Season season, Team team) {
        Collection<UUID> own = season.getSeasonTeams().stream()
                .filter(entry -> entry.getTeam().getId().equals(team.getId()) || entry.getActiveSeasonTeam().getTeam().getId().equals(team.getId()))
                .map(entry -> entry.getTeam().getId()).toList();
        return matches.existsDecided(season.getId(), own) || matchups.existsDecided(season.getId(), own);
    }

    private static String pastResults(Team team, List<Season> seasons) {
        return team.getShortName() + " has results in " + seasons.stream().map(StatsPeriod.StatsSeason::title).collect(Collectors.joining(", "))
                + ". In the all-time standings, the statistics and the career pages they count for the parent team, or for "
                + team.getShortName() + " itself without one. The standings of these seasons and the marks of guest starts stay the same.";
    }

    private static String name(Team team) {
        return team == null ? "none" : sanitize(team.getShortName());
    }
}
