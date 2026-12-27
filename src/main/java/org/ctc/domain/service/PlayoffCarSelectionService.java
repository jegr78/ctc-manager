package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.PlayoffSeedRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Serializes indirect selection ownership changes through the owning season and seats the teams of a matchup. */
@Service
@RequiredArgsConstructor
@Transactional
public class PlayoffCarSelectionService {
    private final SeasonRepository seasons;
    private final RaceRepository races;
    private final RaceCarSelectionService selections;
    private final RaceTrackSelectionService trackSelections;
    private final PlayoffSeedRepository seedRepository;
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

    /** The seed number per team ID before and after a change. */
    public record Seeds(Map<UUID, Integer> before, Map<UUID, Integer> after) {
        public Seeds {
            before = Map.copyOf(before);
            after = Map.copyOf(after);
        }
    }

    public Seeds storedSeeds(Playoff playoff) {
        var stored = PlayoffHomeSides.seedNumbers(seedRepository.findByPlayoffId(playoff.getId()));
        return new Seeds(stored, stored);
    }

    public void requireValid(Playoff playoff, List<Participants> changes) {
        requireValid(playoff, changes, storedSeeds(playoff));
    }

    /** Checks matchups whose teams or seeds are about to change; {@link #seat} changes them afterwards. */
    public void requireValid(Playoff playoff, List<Participants> changes, Seeds seeds) {
        try {
            var seasonId = playoff.getSeason().getId();
            seasons.findByIdForUpdate(seasonId).orElseThrow();
            var rows = races.findBySeasonForSelectionUpdate(seasonId);
            var assignments = new ArrayList<RaceCarSelectionService.Assignment>();
            var tracks = new ArrayList<RaceTrackSelectionService.Assignment>();
            for (var change : changes) {
                incidentGuard.requirePlayoffIdentity(change.matchup(), change.team1(), change.team2());
                var legs = rows.stream().filter(race -> race.getPlayoffMatchup() != null
                        && race.getPlayoffMatchup().getId().equals(change.matchup().getId())).toList();
                if (staysAsItIs(change, legs, seeds)) continue;
                penaltyGuard.requirePlayoffIdentity(change.matchup(), change.team1(), change.team2());
                disqualificationGuard.requirePlayoffIdentity(change.matchup(), change.team1(), change.team2());
                var reversed = PlayoffHomeSides.reversed(change.matchup(), change.team1(), change.team2(), legs, seeds.after());
                for (var race : legs) {
                    boolean imported = race.getMatch() != null;
                    boolean swap = reversed.contains(race.getId());
                    Team home = imported ? race.getHomeTeam() : swap ? change.team2() : change.team1();
                    Team away = imported ? race.getAwayTeam() : swap ? change.team1() : change.team2();
                    pickGuard.requireIdentity(race, race.getMatchday().getId(), home, away);
                    incidentGuard.requireIdentity(race, race.getMatchday().getId(), home, away);
                    penaltyGuard.requireIdentity(race, race.getMatchday().getId(), home, away);
                    disqualificationGuard.requireIdentity(race, race.getMatchday().getId(), home, away);
                    if (same(race.getHomeTeam(), home)) continue;
                    assignments.add(new RaceCarSelectionService.Assignment(race.getId(), home == null ? null : home.getId(),
                            race.isBye() || change.matchup().isBye(),
                            race.getCarPoolEntry() == null ? null : race.getCarPoolEntry().getId(),
                            race.getCar() == null ? null : race.getCar().getId()));
                    tracks.add(race.isBye() || change.matchup().isBye() ? RaceTrackSelectionService.Assignment.cleared(race.getId())
                            : new RaceTrackSelectionService.Assignment(race.getId(), home, race.getTrack()));
                }
            }
            var result = selections.validateAssignments(seasonId, assignments);
            var rejection = result.valid() ? trackSelections.rejection(playoff.getSeason(), tracks) : result.message();
            if (rejection != null) throw new BusinessRuleException(withLeavingHint(rejection, changes));
        } catch (RuntimeException ex) {
            throw RaceSelectionConcurrency.translate(ex);
        }
    }

    public void seat(Participants change) {
        if (!change.teamsStay()) seat(change, storedSeeds(change.matchup().getRound().getPlayoff()));
    }

    /** Changes the teams of the matchup and the sides of its races; without both teams none of them is reversed. */
    public void seat(Participants change, Seeds seeds) {
        var matchup = change.matchup();
        var legs = races.findByPlayoffMatchupId(matchup.getId());
        if (staysAsItIs(change, legs, seeds)) return;
        var reversed = PlayoffHomeSides.reversed(matchup, change.team1(), change.team2(), legs, seeds.after());
        matchup.setTeam1(change.team1());
        matchup.setTeam2(change.team2());
        legs.stream().filter(race -> race.getMatch() == null).forEach(race -> race.seatPlayoffTeams(reversed.contains(race.getId())));
    }

    /** With the same teams only another better seed turns the races, and never those with picks, lineup submissions or incidents. */
    private boolean staysAsItIs(Participants change, List<Race> legs, Seeds seeds) {
        if (!change.teamsStay()) return false;
        return !change.matchup().isReady() || legs.isEmpty()
                || PlayoffHomeSides.team2IsBetterSeeded(change.team1(), change.team2(), seeds.before())
                        == PlayoffHomeSides.team2IsBetterSeeded(change.team1(), change.team2(), seeds.after())
                || legs.stream().anyMatch(race -> pickGuard.protects(race) || incidentGuard.protects(race));
    }

    private static String withLeavingHint(String rejection, List<Participants> changes) {
        var changed = changes.stream().filter(change -> !change.teamsStay()).toList();
        if (!changed.stream().allMatch(change -> change.matchup().isReady() && (change.team1() == null || change.team2() == null))) return rejection;
        return (rejection.endsWith(".") ? rejection : rejection + ".") + " This takes a team out of the " + changed.getFirst().matchup().getRound().getLabel() + ", and until the next one arrives all its races "
                + "count as home races of the first team. Clear the track and car of those races first";
    }

    private static boolean same(Team first, Team second) {
        return Objects.equals(first == null ? null : first.getId(), second == null ? null : second.getId());
    }

    public record Participants(PlayoffMatchup matchup, Team team1, Team team2) {
        boolean teamsStay() {
            return same(matchup.getTeam1(), team1) && same(matchup.getTeam2(), team2);
        }
    }
}
