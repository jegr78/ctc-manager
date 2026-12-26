package org.ctc.domain.service;

import java.util.*;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.RaceDisqualificationRevisionRepository;
import org.ctc.domain.repository.RaceRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class RaceDisqualificationService {
    /** Tells a DSQ with points apart in the history, which records only the DSQ itself. */
    static final String KEEPS_POINTS = "Race points kept: ";

    private final RaceRepository races;
    private final RaceDisqualificationRevisionRepository revisions;
    private final ScoringService scoring;
    private final PickSessionEpoch epoch;
    private final PickWriteExecutor writes;
    private final ScoreWriteLockService locks;
    private final org.ctc.domain.repository.RaceLineupRepository lineups;

    public record Correction(Boolean disqualified, Integer expectedRevision, String fingerprint, String generation, String reason) {}
    public record View(Race race, RaceResult result, boolean disqualified, int revision, String fingerprint, String generation,
                       List<RaceDisqualificationRevision> history, boolean correctable, String psnId) {}

    @Transactional(readOnly = true)
    public View view(UUID raceId, UUID resultId) {
        String generation = epoch.managementGeneration();
        var race = findRace(raceId); var result = findResult(race, resultId);
        var history = List.copyOf(result.getDisqualificationRevisions());
        int revision = history.isEmpty() ? 0 : history.getLast().getRevisionNumber();
        var snapshot = scoring.calculateRaceScoreSnapshot(race, race.getHomeTeam().getId());
        boolean disqualified = snapshot.drivers().stream().filter(r -> r.resultId().equals(resultId)).findFirst().orElseThrow().disqualified();
        return new View(race, result, disqualified, revision, RacePenaltyService.fingerprint(race, snapshot), generation, history,
                RaceDisqualificationHistory.played(race) && result.shownOutcome().isPlaced() && (race.getPlayoffMatchup() == null || !race.getPlayoffMatchup().isComplete()),
                lineups.findByRaceIdAndDriverId(raceId, result.getDriver().getId()).map(RaceLineup::shownPsnId).orElse(result.getDriver().getPsnId()));
    }

    public int save(UUID raceId, UUID resultId, Correction correction, String actor) {
        return writes.execute(() -> saveAdmitted(raceId, resultId, correction, actor));
    }

    private int saveAdmitted(UUID raceId, UUID resultId, Correction correction, String actor) {
        requireActor(actor);
        if (correction == null || correction.disqualified() == null || correction.expectedRevision() == null || correction.expectedRevision() < 0)
            throw new BusinessRuleException("A DSQ status and current revision are required");
        if (!Objects.equals(epoch.managementGeneration(), correction.generation()))
            throw new BusinessRuleException("This management form is no longer current; reload before saving DSQ");
        requireReason(correction.reason());
        locks.lockRace(raceId);
        var race = findRace(raceId); var result = findResult(race, resultId);
        requireCorrectable(race, result);
        var history = consistentHistory(result);
        int current = history.isEmpty() ? 0 : history.getLast().getRevisionNumber();
        if (current != correction.expectedRevision()) throw new BusinessRuleException("DSQ history changed; reload before saving another correction");
        var snapshot = scoring.calculateRaceScoreSnapshot(race, race.getHomeTeam().getId());
        if (!Objects.equals(RacePenaltyService.fingerprint(race, snapshot), correction.fingerprint()))
            throw new BusinessRuleException("Race results changed; reload before saving DSQ");
        var row = append(result, history, correction.disqualified(),
                correction.disqualified() && result.isDsqKeepsPoints(), correction.reason(), actor, correction.fingerprint());
        scoring.aggregateMatchScores(race);
        return row.getRevisionNumber();
    }

    /** A changed DSQ status from the results editor; {@code keepsPoints} as in {@link RaceResult#isDsqKeepsPoints()}. */
    public record Change(UUID driverId, boolean disqualified, boolean keepsPoints, String reason) {}

    /** Writes the permanent history of changes the results editor saves; the caller holds the race lock and has flushed the results. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(Race race, List<Change> changes, String actor) {
        requireActor(actor);
        for (var change : changes) {
            requireReason(change.reason());
            String reason = (change.keepsPoints() ? KEEPS_POINTS : "") + change.reason().strip();
            requireReason(reason);
            // Looked up here because the flush replaced results that were new.
            var result = race.getResults().stream().filter(row -> row.getDriver().getId().equals(change.driverId())).findFirst().orElseThrow();
            requireCorrectable(race, result);
            var fingerprint = RacePenaltyService.fingerprint(race, scoring.calculateRaceScoreSnapshot(race, race.getHomeTeam().getId()));
            append(result, consistentHistory(result), change.disqualified(), change.keepsPoints(), reason, actor, fingerprint);
        }
    }

    private static void requireActor(String actor) {
        if (actor == null || actor.isBlank() || actor.length() > 200) throw new BusinessRuleException("A trusted manager identity is required");
    }

    private static void requireReason(String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 2000)
            throw new BusinessRuleException("A DSQ reason of 1 to 2000 characters is required");
    }

    private static void requireCorrectable(Race race, RaceResult result) {
        if (!result.shownOutcome().isPlaced()) throw new BusinessRuleException("A driver who did not start cannot be disqualified");
        if (!RaceDisqualificationHistory.played(race)) throw new BusinessRuleException("DSQ corrections require a played race with driver results");
        PlayoffDecisionGuard.requireOpen(race);
        if (!RaceClassification.hasUniqueFinishingPositions(race.getResults()))
            throw new BusinessRuleException("DSQ corrections require unique finishing positions between 1 and 12; correct the original classification first");
        if (race.getMatchday().getPhase().getRaceScoring() == null || !race.getMatchday().getPhase().getRaceScoring().canParse())
            throw new BusinessRuleException("DSQ corrections require a valid phase race scoring");
        var contextProblems = RacePenaltyHistory.contextProblems(race);
        if (!contextProblems.isEmpty()) throw new BusinessRuleException("DSQ race context is inconsistent; review its recorded pairing");
    }

    private List<RaceDisqualificationRevision> consistentHistory(RaceResult result) {
        var history = revisions.findResultHistoryForUpdate(result.getId());
        var problems = RaceDisqualificationHistory.problems(RaceDisqualificationHistory.identity(result), result.isDisqualified(),
                history.stream().map(RaceDisqualificationHistory::entry).toList());
        if (!problems.isEmpty()) throw new BusinessRuleException(String.join("; ", problems));
        if (history.size() >= RaceDisqualificationHistory.MAX_REVISIONS) throw new BusinessRuleException("DSQ history reached its revision budget");
        if (!new HashSet<>(history.stream().map(RaceDisqualificationRevision::getId).toList()).equals(
                new HashSet<>(result.getDisqualificationRevisions().stream().map(RaceDisqualificationRevision::getId).toList())))
            throw new BusinessRuleException("DSQ history changed; reload before saving");
        return history;
    }

    private RaceDisqualificationRevision append(RaceResult result, List<RaceDisqualificationRevision> history, boolean disqualified,
                                                boolean keepsPoints, String reason, String actor, String fingerprint) {
        var race = result.getRace();
        int current = history.isEmpty() ? 0 : history.getLast().getRevisionNumber();
        if (current == 0 && !disqualified) throw new BusinessRuleException("The driver has no DSQ to clear");
        var row = new RaceDisqualificationRevision(result, current + 1, result.isDisqualified(), disqualified, reason.trim(), actor, fingerprint);
        result.setDisqualified(disqualified);
        result.setDsqKeepsPoints(keepsPoints);
        // Recalculate the complete classification before any SQL flush can enforce zero DSQ race points.
        scoring.calculatePoints(race.getResults(), race.getMatchday().getPhase().getRaceScoring());
        revisions.saveAndFlush(row);
        result.getDisqualificationRevisions().add(row);
        return row;
    }

    private Race findRace(UUID id) { return races.findById(id).orElseThrow(() -> new EntityNotFoundException("Race", id)); }
    private static RaceResult findResult(Race race, UUID id) {
        return race.getResults().stream().filter(r -> Objects.equals(r.getId(), id)).findFirst()
                .orElseThrow(() -> new EntityNotFoundException("Race result", id));
    }
}
