package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.PlayoffRound;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.PlayoffSeedRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Serializes indirect selection ownership changes through the owning season and seats the teams of a matchup. */
@Slf4j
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
    private final HomeSideChecks homeSides;
    private final MatchupBroadcasts broadcasts;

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
        var stored = BracketSeeds.numbers(playoff.getSeason(), seedRepository.findByPlayoffId(playoff.getId()));
        return new Seeds(stored, stored);
    }

    public void requireValid(Playoff playoff, List<Participants> changes) {
        requireValid(playoff, changes, storedSeeds(playoff));
    }

    /** Checks matchups whose teams are about to change; {@link #seat} changes them afterwards. */
    public void requireValid(Playoff playoff, List<Participants> changes, Seeds seeds) {
        try {
            var seasonId = playoff.getSeason().getId();
            seasons.findByIdForUpdate(seasonId).orElseThrow();
            var rows = races.findBySeasonForSelectionUpdate(seasonId);
            var assignments = new ArrayList<RaceCarSelectionService.Assignment>();
            var tracks = new ArrayList<RaceTrackSelectionService.Assignment>();
            for (var change : changes) {
                if (change.teamsStay()) continue;
                incidentGuard.requirePlayoffIdentity(change.matchup(), change.team1(), change.team2());
                var legs = rows.stream().filter(race -> race.getPlayoffMatchup() != null
                        && race.getPlayoffMatchup().getId().equals(change.matchup().getId())).toList();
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

    public Optional<String> seat(Participants change) {
        return seat(change, storedSeeds(change.matchup().getRound().getPlayoff()));
    }

    /**
     * Changes the teams of the matchup and the sides of its races; without both teams none of them is reversed. A team
     * that leaves a full matchup takes stream link and streamer with it; the result then names the former pair.
     */
    public Optional<String> seat(Participants change, Seeds seeds) {
        if (change.teamsStay()) return Optional.empty();
        var matchup = change.matchup();
        var formerPair = change.breaksPair() && matchup.hasBroadcast() ? Optional.of(name(matchup)) : Optional.<String>empty();
        var legs = races.findByPlayoffMatchupId(matchup.getId());
        var reversed = PlayoffHomeSides.reversed(matchup, change.team1(), change.team2(), legs, seeds.after());
        matchup.setTeam1(change.team1());
        matchup.setTeam2(change.team2());
        legs.stream().filter(race -> race.getMatch() == null).forEach(race -> race.seatPlayoffTeams(reversed.contains(race.getId())));
        if (formerPair.isPresent()) {
            broadcasts.change(matchup, null, null);
            log.info("Cleared the broadcast of matchup {}, because a team left it", matchup.getId());
        }
        return formerPair;
    }

    /**
     * Turns the races of every matchup whose better seed changed. A matchup that cannot turn now keeps its sides, so that
     * new numbers can always be saved.
     */
    public SideChanges turnForSeeds(Playoff playoff, Seeds seeds, List<String> withoutBroadcast) {
        try {
            var seasonId = playoff.getSeason().getId();
            seasons.findByIdForUpdate(seasonId).orElseThrow();
            var turned = new ArrayList<String>();
            var kept = new ArrayList<String>();
            for (var matchup : matchupsInOrder(playoff)) {
                var legs = races.findByPlayoffMatchupId(matchup.getId());
                if (!matchup.isReady() || matchup.isBye() || legs.isEmpty()) continue;
                boolean team2 = PlayoffHomeSides.team2IsBetterSeeded(matchup.getTeam1(), matchup.getTeam2(), seeds.after());
                if (team2 == PlayoffHomeSides.team2IsBetterSeeded(matchup.getTeam1(), matchup.getTeam2(), seeds.before())
                        || team2 == PlayoffHomeSides.startsWithTeam2(matchup, legs, seeds.after())) continue;
                var name = name(matchup);
                var reason = reasonToStay(playoff, matchup, legs);
                if (reason == null) {
                    legs.forEach(race -> race.seatPlayoffTeams(!race.hasTeamOverrides()));
                    races.saveAllAndFlush(legs);
                    turned.add(name);
                } else {
                    kept.add(name + " (" + reason + ")");
                }
            }
            return new SideChanges(turned, kept, withoutBroadcast);
        } catch (RuntimeException ex) {
            throw RaceSelectionConcurrency.translate(ex);
        }
    }

    private static String name(PlayoffMatchup matchup) {
        return "%s %s vs %s".formatted(matchup.getRound().getLabel(), matchup.getTeam1().getShortName(), matchup.getTeam2().getShortName());
    }

    private static List<PlayoffMatchup> matchupsInOrder(Playoff playoff) {
        return playoff.getRounds().stream().sorted(Comparator.comparingInt(PlayoffRound::getRoundIndex))
                .flatMap(round -> round.getMatchups().stream().sorted(Comparator.comparingInt(PlayoffMatchup::getBracketPosition))).toList();
    }

    private String reasonToStay(Playoff playoff, PlayoffMatchup matchup, List<Race> legs) {
        if (matchup.getManualTeam2Home() != null) return "set by hand";
        if (matchup.isNotPlayed()) return "not played";
        if (matchup.isSettled()) return "decided";
        if (legs.stream().anyMatch(race -> !race.getResults().isEmpty())) return "has results";
        if (legs.stream().anyMatch(race -> race.getMatch() != null)) return "imported races";
        if (legs.stream().anyMatch(race -> pickGuard.protects(race) || incidentGuard.protects(race))) return "has picks, lineup submissions or incident reports";
        return legs.stream().map(homeSides::running).flatMap(Optional::stream).findFirst()
                .or(() -> homeSides.conflict(playoff.getSeason(), legs)).orElse(null);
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
        /** Whether one of two known teams leaves; a swap of the slots is none. */
        boolean breaksPair() {
            return matchup.isReady() && Stream.of(matchup.getTeam1(), matchup.getTeam2()).anyMatch(team -> !same(team, team1) && !same(team, team2));
        }

        /** Whether the matchup gets another pair of teams, not only other slots for them. */
        boolean isNewPair() {
            return !(same(matchup.getTeam1(), team1) && same(matchup.getTeam2(), team2) || same(matchup.getTeam1(), team2) && same(matchup.getTeam2(), team1));
        }

        boolean teamsStay() {
            return same(matchup.getTeam1(), team1) && same(matchup.getTeam2(), team2);
        }
    }
}
