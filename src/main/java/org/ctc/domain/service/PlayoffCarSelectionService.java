package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Serializes indirect selection ownership changes through the owning season and seats the teams of playoff races. */
@Service
@RequiredArgsConstructor
@Transactional
public class PlayoffCarSelectionService {
    private final SeasonRepository seasons;
    private final RaceRepository races;
    private final RaceCarSelectionService selections;
    private final RaceTrackSelectionService trackSelections;
    private final EntityManager entityManager;
    private final PickLifecycleGuard pickGuard;
    private final IncidentLifecycleGuard incidentGuard;
    private final RacePenaltyLifecycleGuard penaltyGuard;
    private final RaceDisqualificationLifecycleGuard disqualificationGuard;

    public void lock(Playoff playoff) {
        try {
            var seasonId = playoff.getSeason().getId();
            seasons.findByIdForUpdate(seasonId).orElseThrow();
            races.findBySeasonForSelectionUpdate(seasonId);
            var matchups = entityManager.createQuery(
                    "select m from PlayoffMatchup m where m.round.playoff.id = :playoffId order by m.id", PlayoffMatchup.class)
                    .setParameter("playoffId", playoff.getId()).setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList();
            for (var matchup : matchups) entityManager.refresh(matchup, LockModeType.PESSIMISTIC_WRITE);
        } catch (RuntimeException ex) {
            throw RaceSelectionConcurrency.translate(ex);
        }
    }

    /** Checks the races of matchups whose teams are about to change; {@link #align} seats the new teams afterwards. */
    public void requireValid(Playoff playoff, List<Participants> changes) {
        try {
            var seasonId = playoff.getSeason().getId();
            seasons.findByIdForUpdate(seasonId).orElseThrow();
            var rows = races.findBySeasonForSelectionUpdate(seasonId);
            var sides = new ArrayList<PlayoffHomeSides.Side>();
            boolean teamMissing = false;
            for (var change : changes) {
                var matchup = change.matchup();
                incidentGuard.requirePlayoffIdentity(matchup, change.team1(), change.team2());
                penaltyGuard.requirePlayoffIdentity(matchup, change.team1(), change.team2());
                disqualificationGuard.requirePlayoffIdentity(matchup, change.team1(), change.team2());
                boolean teamsStay = same(matchup.getTeam1(), change.team1()) && same(matchup.getTeam2(), change.team2());
                var legs = legsOf(matchup, rows);
                var planned = PlayoffHomeSides.plan(change.team1(), change.team2(), teamsStay ? withRecords(legs) : withoutRecords(legs));
                if (!teamsStay) planned.forEach(this::requireIdentity);
                sides.addAll(planned);
                teamMissing |= change.team1() == null || change.team2() == null;
            }
            var rejection = rejection(playoff.getSeason(), sides);
            if (rejection != null) {
                throw new BusinessRuleException(teamMissing ? sentence(rejection)
                        + " While a team is missing, team 1 is at home in every race. Clear the track and car of the races first" : rejection);
            }
        } catch (RuntimeException ex) {
            throw RaceSelectionConcurrency.translate(ex);
        }
    }

    /** Seats the current teams of the matchup in its races, after {@link #requireValid} accepted them. */
    public void align(PlayoffMatchup matchup) {
        PlayoffHomeSides.plan(matchup.getTeam1(), matchup.getTeam2(), withRecords(races.findByPlayoffMatchupId(matchup.getId())))
                .forEach(PlayoffHomeSides.Side::apply);
    }

    /** Seats the teams again after the races of the matchup changed; rejects a track or car its new home team already used. */
    public void realign(PlayoffMatchup matchup) {
        try {
            var season = matchup.getRound().getPlayoff().getSeason();
            seasons.findByIdForUpdate(season.getId()).orElseThrow();
            var legs = legsOf(matchup, races.findBySeasonForSelectionUpdate(season.getId()));
            var sides = PlayoffHomeSides.plan(matchup.getTeam1(), matchup.getTeam2(), withRecords(legs));
            var rejection = rejection(season, sides);
            if (rejection != null) {
                throw new BusinessRuleException(sentence(rejection)
                        + " The remaining races get new numbers, which changes who is at home. Clear the track and car first");
            }
            sides.forEach(PlayoffHomeSides.Side::apply);
        } catch (RuntimeException ex) {
            throw RaceSelectionConcurrency.translate(ex);
        }
    }

    public void realignAfterDeletion(Collection<Race> deleted) {
        deleted.stream().map(Race::getPlayoffMatchup).filter(Objects::nonNull).distinct().forEach(this::realign);
    }

    /** Without validation, the sides of all races of the matchup when this start or matchday would change their order, else none. */
    public List<PlayoffHomeSides.Side> sidesAfterEdit(Race edited, Matchday matchday, Instant start) {
        var matchup = edited.getPlayoffMatchup();
        if (matchup == null || !matchup.isReady()) return List.of();
        var before = withRecords(races.findByPlayoffMatchupId(matchup.getId()));
        var after = before.stream().map(leg -> leg.race() != edited ? leg
                : new PlayoffHomeSides.Leg(edited, start, matchday.getSortIndex(), leg.fixed())).toList();
        return order(before).equals(order(after)) ? List.of() : PlayoffHomeSides.plan(matchup.getTeam1(), matchup.getTeam2(), after);
    }

    private static List<UUID> order(List<PlayoffHomeSides.Leg> legs) {
        return PlayoffHomeSides.ordered(legs).stream().map(leg -> leg.race().getId()).toList();
    }

    private static List<Race> legsOf(PlayoffMatchup matchup, List<Race> rows) {
        return rows.stream().filter(race -> race.getPlayoffMatchup() != null && race.getPlayoffMatchup().getId().equals(matchup.getId())).toList();
    }

    /** An imported race takes its sides from the file, and a race whose teams are on record keeps them. */
    private List<PlayoffHomeSides.Leg> withRecords(List<Race> legs) {
        if (legs.isEmpty()) return List.of();
        var recorded = races.findIdsWithRecordedTeams(legs.stream().map(Race::getId).toList());
        return legs.stream().map(race -> PlayoffHomeSides.Leg.of(race, race.getMatch() != null || recorded.contains(race.getId()))).toList();
    }

    private static List<PlayoffHomeSides.Leg> withoutRecords(List<Race> legs) {
        return legs.stream().map(race -> PlayoffHomeSides.Leg.of(race, race.getMatch() != null)).toList();
    }

    private void requireIdentity(PlayoffHomeSides.Side side) {
        var race = side.race();
        var matchday = race.getMatchday().getId();
        pickGuard.requireIdentity(race, matchday, side.home(), side.away());
        incidentGuard.requireIdentity(race, matchday, side.home(), side.away());
        penaltyGuard.requireIdentity(race, matchday, side.home(), side.away());
        disqualificationGuard.requireIdentity(race, matchday, side.home(), side.away());
    }

    private String rejection(Season season, List<PlayoffHomeSides.Side> sides) {
        var assignments = new ArrayList<RaceCarSelectionService.Assignment>();
        var tracks = new ArrayList<RaceTrackSelectionService.Assignment>();
        for (var side : sides) {
            if (!side.movesHome()) continue;
            var race = side.race();
            var home = side.home();
            boolean bye = race.isBye() || race.getPlayoffMatchup().isBye();
            assignments.add(new RaceCarSelectionService.Assignment(race.getId(), home == null ? null : home.getId(), bye,
                    race.getCarPoolEntry() == null ? null : race.getCarPoolEntry().getId(),
                    race.getCar() == null ? null : race.getCar().getId()));
            tracks.add(bye ? RaceTrackSelectionService.Assignment.cleared(race.getId())
                    : new RaceTrackSelectionService.Assignment(race.getId(), home, race.getTrack()));
        }
        if (assignments.isEmpty()) return null;
        var cars = selections.validateAssignments(season.getId(), assignments);
        return cars.valid() ? trackSelections.rejection(season, tracks) : cars.message();
    }

    static String sentence(String rejection) {
        return rejection.endsWith(".") ? rejection : rejection + ".";
    }

    private static boolean same(Team first, Team second) {
        return Objects.equals(first == null ? null : first.getId(), second == null ? null : second.getId());
    }

    public record Participants(PlayoffMatchup matchup, Team team1, Team team2) {}
}
