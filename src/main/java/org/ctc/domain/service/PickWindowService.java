package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.*;
import org.ctc.domain.picks.ManagementPickActor;
import org.ctc.domain.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PickWindowService {
    private final SeasonRepository seasons;
    private final MatchdayRepository matchdays;
    private final MatchRepository matches;
    private final RaceRepository races;
    private final PlayoffMatchupRepository playoffs;
    private final MatchdayPickRepository picks;
    private final MatchdayPickDecisionRepository decisions;
    private final EntityManager entityManager;
    private final PickWriteExecutor writes;
    private final PickSessionEpoch epoch;
    private final PickDeadlinePolicy deadlines;
    private final Clock clock;

    public record DayWindow(UUID id, boolean open, LocalDateTime deadline, String weekend, long version, String scope, String generation) { }
    public record PairingWindow(UUID id, boolean playoff, UUID matchdayId, LocalDateTime defaultDeadline,
                                LocalDateTime override, long version, String scope, String generation) { }
    private record DayScope(Matchday day, List<Match> matches, List<Race> races, List<Race> allRaces) { }
    private record PlayoffOwner(UUID roundId, UUID playoffId, UUID phaseId, UUID seasonId) { }
    private record Pairing(Matchday day, Match match, PlayoffMatchup playoff, PlayoffOwner owner) {
        long version() { return playoff != null ? playoff.getPickWindowVersion() : match.getPickWindowVersion(); }
        LocalDateTime override() { return playoff != null ? playoff.getPickDeadlineOverride() : match.getPickDeadlineOverride(); }
    }

    @Transactional(readOnly = true)
    public DayWindow readMatchday(UUID id) {
        String generation = epoch.managementGeneration();
        var day = matchdays.findById(id).orElseThrow(PickWindowService::unavailable);
        return new DayWindow(id, day.isPicksOpen(), day.getPickDeadline(), day.getScheduledWeekend(), day.getPickWindowVersion(), dayScope(day), generation);
    }

    @Transactional(readOnly = true)
    public PairingWindow readPairing(UUID id, boolean playoff) {
        String generation = epoch.managementGeneration();
        var pair = pairing(id, playoff);
        return new PairingWindow(id, playoff, pair.day().getId(), pair.day().getPickDeadline(), pair.override(), pair.version(), pairingScope(pair), generation);
    }

    public void saveMatchday(UUID id, boolean open, LocalDateTime deadline, String weekend,
                             long expectedVersion, String expectedScope, ManagementPickActor actor) {
        writes.execute(() -> {
            var current = lockDay(id);
            requireActor(actor); requireVersion(current.day().getPickWindowVersion(), expectedVersion);
            requireScope(dayScope(current.day()), expectedScope); validateDeadline(deadline);
            if (weekend != null && weekend.length() > 64) throw new BusinessRuleException("The event window must not exceed 64 characters");
            if (open) validateOpening(current);
            if (open && complete(current)) throw new BusinessRuleException("All matches are completed; picks cannot be opened");
            long next = next(current.day().getPickWindowVersion());
            if (open) clearLegacyClosures(current, actor);
            current.day().setPicksOpen(open); current.day().setPickDeadline(deadline);
            current.day().setScheduledWeekend(weekend); current.day().setPickWindowVersion(next);
            return null;
        });
    }

    public void savePairing(UUID id, boolean playoff, LocalDateTime override, long expectedVersion,
                            String expectedScope, ManagementPickActor actor) {
        writes.execute(() -> {
            var before = pairing(id, playoff);
            var current = lockDay(before.day().getId());
            var pair = pairing(id, playoff, current.allRaces());
            requireActor(actor);
            if (!current.day().getId().equals(pair.day().getId())) throw unavailable();
            requireVersion(pair.version(), expectedVersion); requireScope(pairingScope(pair), expectedScope); validateDeadline(override);
            long next = next(Math.max(pair.match() == null ? 0 : pair.match().getPickWindowVersion(),
                    pair.playoff() == null ? 0 : pair.playoff().getPickWindowVersion()));
            if (pair.match() != null) { pair.match().setPickDeadlineOverride(override); pair.match().setPickWindowVersion(next); }
            if (pair.playoff() != null) { pair.playoff().setPickDeadlineOverride(override); pair.playoff().setPickWindowVersion(next); }
            return null;
        });
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void closeCompletedForSeason(UUID seasonId) {
        entityManager.flush();
        seasons.findByIdForUpdate(seasonId).orElseThrow(PickWindowService::unavailable);
        var openDays = matchdays.findOpenForUpdate(seasonId);
        if (openDays.isEmpty()) return;
        for (var day : openDays) {
            var current = lockDay(day.getId());
            if (current.day().isPicksOpen() && complete(current)) {
                current.day().setPickWindowVersion(next(current.day().getPickWindowVersion()));
                current.day().setPicksOpen(false);
            }
        }
    }

    private DayScope lockDay(UUID id) {
        var day = matchdays.findById(id).orElseThrow(PickWindowService::unavailable);
        if (day.getSeason() == null) throw unavailable();
        var owner = seasons.findByIdForUpdate(day.getSeason().getId()).orElseThrow(PickWindowService::unavailable);
        var all = races.findBySeasonForSelectionUpdate(owner.getId());
        refresh(day);
        refresh(day.getPhase());
        if (!owner.getId().equals(day.getSeason().getId())) throw unavailable();
        var members = matches.findByMatchdayIdForUpdate(id);
        for (var match : members) refresh(match);
        return new DayScope(day, members, all.stream().filter(race -> id.equals(race.getMatchday().getId())).toList(), all);
    }

    private Pairing pairing(UUID id, boolean playoff) {
        return pairing(id, playoff, null);
    }

    private Pairing pairing(UUID id, boolean playoff, List<Race> lockedRows) {
        Match match = playoff ? null : matches.findById(id).orElseThrow(PickWindowService::unavailable);
        PlayoffMatchup matchup = playoff ? playoffs.findById(id).orElseThrow(PickWindowService::unavailable) : null;
        if (lockedRows != null) {
            if (match != null) refresh(match);
            if (matchup != null) refresh(matchup);
        }
        var rows = lockedRows == null ? (playoff ? races.findByPlayoffMatchupId(id) : races.findByMatchId(id))
                : lockedRows.stream().filter(race -> playoff
                    ? race.getPlayoffMatchup() != null && id.equals(race.getPlayoffMatchup().getId())
                    : race.getMatch() != null && id.equals(race.getMatch().getId())).toList();
        var canonicalIds = rows.stream().map(Race::getPlayoffMatchup).filter(Objects::nonNull)
                .map(PlayoffMatchup::getId).distinct().toList();
        if (canonicalIds.size() > 1 || !canonicalIds.isEmpty() && rows.stream().anyMatch(race -> race.getPlayoffMatchup() == null)) throw unavailable();
        if (matchup == null && !canonicalIds.isEmpty()) matchup = playoffs.findById(canonicalIds.getFirst()).orElseThrow(PickWindowService::unavailable);
        if (matchup != null) {
            UUID ownerId = matchup.getId();
            rows = lockedRows == null ? races.findByPlayoffMatchupId(ownerId)
                    : lockedRows.stream().filter(race -> race.getPlayoffMatchup() != null && ownerId.equals(race.getPlayoffMatchup().getId())).toList();
            if (rows.isEmpty()) throw new BusinessRuleException("Configure the playoff pairing's races before setting its pick deadline");
        }
        var day = match == null ? rows.getFirst().getMatchday() : match.getMatchday();
        if (rows.stream().anyMatch(race -> !day.getId().equals(race.getMatchday().getId()))) {
            throw new BusinessRuleException("The pairing spans different matchdays; management must review its deadline context");
        }
        var bridges = rows.stream().map(Race::getMatch).filter(Objects::nonNull).map(Match::getId).distinct().toList();
        if (bridges.size() > 1 || match != null && !bridges.isEmpty() && !bridges.contains(match.getId())) throw unavailable();
        if (match == null && !bridges.isEmpty()) match = matches.findById(bridges.getFirst()).orElseThrow(PickWindowService::unavailable);
        if (matchup != null) requireCompleteMembership(matchup.getId(), true, lockedRows);
        if (match != null) requireCompleteMembership(match.getId(), false, lockedRows);
        if (match != null && matchup != null) {
            UUID bridgeId = match.getId(), canonicalId = matchup.getId();
            var bridgeRows = lockedRows == null ? races.findByMatchId(bridgeId)
                    : lockedRows.stream().filter(race -> race.getMatch() != null && bridgeId.equals(race.getMatch().getId())).toList();
            if (bridgeRows.stream().anyMatch(race -> race.getPlayoffMatchup() == null
                    || !canonicalId.equals(race.getPlayoffMatchup().getId()))) throw unavailable();
        }
        if (lockedRows != null && matchup != null) refresh(matchup);
        var owner = matchup == null ? null : playoffOwner(matchup.getId(), lockedRows != null);
        if (owner != null && !day.getSeason().getId().equals(owner.seasonId())) throw unavailable();
        if (match != null && !day.getId().equals(match.getMatchday().getId())) throw unavailable();
        return new Pairing(day, match, matchup, owner);
    }

    private void requireCompleteMembership(UUID id, boolean playoff, List<Race> lockedRows) {
        if (lockedRows == null) return;
        String relation = playoff ? "playoffMatchup" : "match";
        var current = entityManager.createQuery("select r.id from Race r where r." + relation + ".id = :id order by r.id", UUID.class)
                .setParameter("id", id).setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList();
        var expected = lockedRows.stream().filter(race -> playoff
                ? race.getPlayoffMatchup() != null && id.equals(race.getPlayoffMatchup().getId())
                : race.getMatch() != null && id.equals(race.getMatch().getId())).map(Race::getId).collect(java.util.stream.Collectors.toSet());
        if (!expected.equals(new java.util.HashSet<>(current))) throw unavailable();
    }

    private PlayoffOwner playoffOwner(UUID id, boolean current) {
        var query = entityManager.createQuery("select m.round.id, m.round.playoff.id, m.round.playoff.phase.id, m.round.playoff.phase.season.id "
                + "from PlayoffMatchup m where m.id = :id", Object[].class).setParameter("id", id);
        if (current) query.setLockMode(LockModeType.PESSIMISTIC_WRITE);
        var rows = query.getResultList();
        if (rows.size() != 1) throw unavailable();
        var row = rows.getFirst();
        return new PlayoffOwner((UUID) row[0], (UUID) row[1], (UUID) row[2], (UUID) row[3]);
    }

    private void validateOpening(DayScope current) {
        for (var match : current.matches()) pairing(match.getId(), false, current.allRaces());
        var canonical = new java.util.HashSet<UUID>();
        for (var race : current.races()) {
            if (race.getMatch() != null && !current.day().getId().equals(race.getMatch().getMatchday().getId())) throw unavailable();
            if (race.getPlayoffMatchup() != null && canonical.add(race.getPlayoffMatchup().getId())) {
                var pair = pairing(race.getPlayoffMatchup().getId(), true, current.allRaces());
                if (!current.day().getId().equals(pair.day().getId())) throw unavailable();
            }
        }
    }

    private void clearLegacyClosures(DayScope current, ManagementPickActor actor) {
        for (var race : current.races()) {
            var pick = picks.findByRaceId(race.getId()).orElse(null);
            if (pick == null || pick.isOfAwayTeam(race)) continue;
            refresh(pick);
            if (!pick.matchesTarget(race)) throw unavailable();
            if (pick.getState() != PickState.APPROVED && pick.isManualClosed()) {
                pick.resumeWithinMatchday(); picks.save(pick);
                decisions.save(new MatchdayPickDecision(pick, PickDecisionKind.WINDOW_OPEN, pick.getVersion(),
                        actor.userId(), "Central matchday opening", clock.instant()));
            }
        }
    }

    private void refresh(Object row) {
        entityManager.refresh(org.hibernate.Hibernate.unproxy(row), LockModeType.PESSIMISTIC_WRITE);
    }

    private boolean complete(DayScope current) {
        return MatchdayPickWindowRules.complete(current.matches(), current.races(), current.day().getPhase().getLegs());
    }

    private void validateDeadline(LocalDateTime deadline) {
        if (deadline == null) return;
        if (deadline.getNano() != 0) throw new BusinessRuleException("Pick deadlines must use whole seconds");
        if (deadline.getYear() < 1000 || deadline.getYear() > 9999) throw new BusinessRuleException("Pick deadline year must be between 1000 and 9999");
        deadlines.resolveDeadline(deadline);
    }
    private void requireActor(ManagementPickActor actor) {
        if (actor == null || actor.userId() == null || actor.userId().isBlank() || actor.userId().length() > 128
                || !epoch.managementGeneration().equals(actor.generation())) {
            throw new BusinessRuleException("Reload the current picks settings with a management actor");
        }
    }
    private static void requireVersion(long current, long expected) {
        if (expected < 0 || current != expected) throw new BusinessRuleException("Picks settings changed; reload before saving");
    }
    private static void requireScope(String current, String expected) {
        if (!current.equals(expected)) throw new BusinessRuleException("The picks context changed; reload before saving");
    }
    private static long next(long version) {
        try { return Math.incrementExact(version); }
        catch (ArithmeticException overflow) { throw new BusinessRuleException("Picks settings version exceeds the supported range"); }
    }
    private static String dayScope(Matchday day) {
        return hash(day.getId(), day.getPhase().getId(), day.getSeason().getId(), day.getGroup() == null ? null : day.getGroup().getId(), day.getPickWindowVersion());
    }
    private static String pairingScope(Pairing pair) {
        return hash(dayScope(pair.day()), pair.match() == null ? null : pair.match().getId(),
                pair.match() == null ? null : pair.match().getPickWindowVersion(),
                pair.match() == null || pair.match().getHomeTeam() == null ? null : pair.match().getHomeTeam().getId(),
                pair.match() == null || pair.match().getAwayTeam() == null ? null : pair.match().getAwayTeam().getId(),
                pair.owner() == null ? null : pair.owner().phaseId(),
                pair.owner() == null ? null : pair.owner().roundId(),
                pair.owner() == null ? null : pair.owner().playoffId(),
                pair.playoff() == null ? null : pair.playoff().getId(), pair.playoff() == null ? null : pair.playoff().getPickWindowVersion(),
                pair.playoff() == null || pair.playoff().getTeam1() == null ? null : pair.playoff().getTeam1().getId(),
                pair.playoff() == null || pair.playoff().getTeam2() == null ? null : pair.playoff().getTeam2().getId());
    }
    private static String hash(Object... values) {
        var canonical = new StringBuilder();
        for (var value : values) {
            if (value == null) canonical.append("-1:");
            else { String text = value.toString(); canonical.append(text.length()).append(':').append(text); }
        }
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.toString().getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException missing) { throw new IllegalStateException("Required SHA-256 support is unavailable", missing); }
    }
    private static BusinessRuleException unavailable() { return new BusinessRuleException("The picks context changed or is unavailable; reload its workspace"); }
}
