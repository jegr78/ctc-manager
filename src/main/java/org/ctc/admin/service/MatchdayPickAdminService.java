package org.ctc.admin.service;

import static org.ctc.admin.dto.MatchdayPickView.DEADLINE_PASSED;

import java.security.Principal;
import java.time.Clock;
import java.time.ZoneId;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.MatchdayPickView.*;
import org.ctc.admin.dto.PickReviewForm;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.*;
import org.ctc.domain.picks.ManagementPickActor;
import org.ctc.domain.repository.*;
import org.ctc.domain.service.*;
import org.ctc.domain.service.MatchGroupService;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MatchdayPickAdminService {
    private final SeasonRepository seasons;
    private final MatchdayRepository matchdays;
    private final MatchRepository matches;
    private final RaceRepository races;
    private final MatchdayPickRepository picks;
    private final MatchdayPickRevisionRepository revisions;
    private final MatchdayPickDecisionRepository decisions;
    private final CarRepository cars;
    private final TrackRepository tracks;
    private final SeasonCarPoolEntryRepository entries;
    private final PickTargetService targets;
    private final PickReviewService reviews;
    private final PickDeadlinePolicy deadlines;
    private final Clock clock;
    private final Environment environment;
    private final PickSessionEpoch epoch;
    private final PickPublicationAdminService publication;
    private final MatchGroupService matchGroups;

    @Transactional(readOnly = true)
    public Overview overview(UUID seasonId, UUID matchdayId, PickState state) {
        if (matchdayId != null) {
            var day = matchdays.findById(matchdayId).orElseThrow(MatchdayPickAdminService::unavailable);
            if (seasonId != null && !seasonId.equals(day.getSeason().getId())) throw unavailable();
            seasonId = day.getSeason().getId();
        }
        if (seasonId != null && !seasons.existsById(seasonId)) throw unavailable();
        var seasonChoices = seasons.findAll().stream().sorted(Comparator.comparing(Season::getDisplayLabel))
                .map(season -> new Choice(season.getId(), season.getDisplayLabel())).toList();
        var days = seasonId == null ? matchdays.findAll() : matchdays.findBySeasonIdOrderBySortIndexAsc(seasonId);
        var dayChoices = MatchdayGroup.of(days).stream().map(group -> new DayGroup(group.label(),
                group.choices().stream().map(choice -> new Choice(choice.matchday().getId(), choice.label())).toList())).toList();
        var candidates = seasonId == null ? races.findAll() : races.findByMatchdaySeasonId(seasonId);
        var listedRaces = candidates.stream().filter(race -> race.getMatchday() != null && race.getHomeTeam() != null)
                .filter(race -> matchdayId == null || matchdayId.equals(race.getMatchday().getId())).toList();
        var groups = matchGroups.raceGroupNames(listedRaces);
        var picksByRace = picks.findSnapshotsByRaceIdIn(listedRaces.stream().map(Race::getId).toList()).stream()
                .collect(Collectors.toMap(pick -> pick.getRace().getId(), Function.identity()));
        loadEligibilityData(listedRaces.stream()
                .filter(race -> race.getMatchday().isPicksOpen() || picksByRace.containsKey(race.getId())).toList());
        var rows = listedRaces.stream().map(race -> new Listed(race, picksByRace.get(race.getId())))
                .filter(listed -> listed.pick() != null || listed.race().getMatchday().isPicksOpen() && targets.isEligible(listed.race()))
                .map(listed -> row(listed.race(), candidates, listed.pick(), groups.get(listed.race().getId())))
                .filter(row -> state == null || row.state() == state).sorted(Comparator.comparing(Row::label).thenComparing(Row::raceId)).toList();
        return new Overview(seasonId, matchdayId, state, seasonChoices, dayChoices, rows);
    }

    /** The active season, or null when none is active. */
    @Transactional(readOnly = true)
    public UUID defaultSeasonId() {
        return seasons.findByActiveTrue().map(Season::getId).orElse(null);
    }

    /** Loads the results of the races and of the other legs of their matches, which decide whether a race is finished. */
    private void loadEligibilityData(List<Race> candidates) {
        var pairings = candidates.stream().map(Race::getMatch).filter(Objects::nonNull).distinct().toList();
        matches.findWithRacesByIdIn(pairings.stream().map(Match::getId).toList());
        races.findWithResultsByIdIn(Stream.concat(candidates.stream(), pairings.stream().flatMap(match -> match.getRaces().stream()))
                .map(Race::getId).collect(Collectors.toSet()));
    }

    @Transactional(readOnly = true)
    public Detail detail(UUID raceId) {
        String generation = epoch.managementGeneration();
        var race = race(raceId);
        var pick = picks.findSnapshotByRaceId(raceId).orElse(null);
        var row = row(race, races.findByMatchdaySeasonId(race.getMatchday().getSeason().getId()), pick,
                matchGroups.raceGroupNames(List.of(race)).get(raceId));
        var history = pick == null ? List.<MatchdayPickRevision>of() : revisions.findByPickIdOrderByRevisionNumberDesc(pick.getId());
        var decisionHistory = pick == null ? List.<MatchdayPickDecision>of() : decisions.findByPickIdOrderByAggregateVersionDesc(pick.getId());
        var latest = history.stream().filter(revision -> Objects.equals(revision.getRevisionNumber(), row.revisionNumber())).findFirst().orElse(null);
        if (row.revisionNumber() != null && latest == null) throw new BusinessRuleException("Pick history is incomplete");
        var existing = PickSetupSnapshot.from(race);
        var distance = race.getMatchday().getSeason().getRaceDistanceUnit();
        var proposed = latest == null ? null : latest.getPayload();
        var currentValues = values(existing, distance);
        var proposedValues = proposed == null ? List.<Value>of() : values(proposed, distance);
        var comparison = new ArrayList<Comparison>();
        for (int i = 0; i < currentValues.size(); i++) {
            var current = currentValues.get(i); var submitted = proposed == null ? null : proposedValues.get(i);
            boolean changed = submitted != null && !current.value().equals(submitted.value());
            if (proposed != null) changed = switch (current.label()) {
                case "Track" -> !Objects.equals(existing.trackId(), proposed.trackId());
                case "Car" -> !Objects.equals(existing.carId(), proposed.carId());
                case "Pool entry" -> !Objects.equals(existing.entryId(), proposed.carPoolEntryId());
                default -> changed;
            };
            comparison.add(new Comparison(current.label(), current.value(), submitted == null ? "No submission" : submitted.value(), changed));
        }
        var returnReason = stateReturnReason(pick, decisionHistory);
        boolean replacement = row.state() != PickState.APPROVED && proposed != null && existing.configured() && !existing.matches(proposed) && !reviews.holdsApproved(pick, existing);
        return new Detail(row, existing.fingerprint(), replacement, returnReason, comparison,
                history.stream().map(revision -> new Revision(revision.getRevisionNumber(), revision.getReceiptVersion(), revision.getSubmitterId(),
                        revision.getConfirmedAt(), values(revision.getPayload(), distance))).toList(),
                decisionHistory.stream().map(decision -> new Decision(decision.getKind(), decision.getAggregateVersion(), decision.getActorId(),
                        decision.getReason(), decision.getDecidedAt(), decision.getCorrectionPayload() == null ? List.of() : values(decision.getCorrectionPayload(), distance))).toList(), generation, publication.status(race));
    }

    public PickReviewForm reviewForm(Detail detail) {
        var form = new PickReviewForm(); form.setExpectedVersion(detail.row().version()); form.setRevisionNumber(detail.row().revisionNumber());
        form.setSettingsFingerprint(detail.fingerprint());
        form.setExpectedGeneration(detail.generation());
        if (!detail.row().actions().isEmpty()) form.setAction(detail.row().actions().getFirst());
        return form;
    }

    public void decide(UUID raceId, PickReviewForm form, Principal principal) {
        requireForm(form.getExpectedVersion(), form.getSettingsFingerprint(), form.getExpectedGeneration());
        var actor = actor(principal, form.getExpectedGeneration());
        if (form.getAction() == null) throw new BusinessRuleException("Choose a review decision");
        switch (form.getAction()) {
            case OPEN_MISSING -> throw new BusinessRuleException("Open picks centrally in the matchday settings");
            case RETURN -> reviews.returnForCorrection(raceId, form.getExpectedVersion(), actor, form.getReason());
            case CLOSE -> throw new BusinessRuleException("Close picks centrally in the matchday settings");
            case APPROVE -> {
                if (form.getRevisionNumber() == null) throw new BusinessRuleException("Choose the exact current revision");
                reviews.approve(raceId, form.getExpectedVersion(), form.getRevisionNumber(), actor, form.getReason(),
                        form.isReplaceExisting(), form.getSettingsFingerprint());
            }
        }
    }

    private ManagementPickActor actor(Principal principal, String generation) {
        String name = principal == null ? null : principal.getName();
        if (name != null && !name.isBlank() && name.length() <= 128) {
            return new ManagementPickActor(name, generation);
        }
        if (principal == null && environment.acceptsProfiles(Profiles.of("dev", "local"))) return new ManagementPickActor("development-manager", generation);
        throw new BusinessRuleException("An authenticated management actor is required");
    }

    private static void requireForm(Long version, String fingerprint, String generation) {
        if (version == null || version < 0 || generation == null || !generation.matches("[0-9a-f-]{36}:[0-9]+") || fingerprint == null || !fingerprint.matches("[0-9a-f]{64}")) {
            throw new BusinessRuleException("Reload the current review before applying a decision");
        }
    }

    private Row row(Race race, List<Race> seasonRaces, MatchdayPick pick, String groupName) {
        var day = race.getMatchday(); var season = day.getSeason(); var state = pick == null ? PickState.MISSING : pick.getState();
        boolean identity = pick == null || pick.matchesTarget(race); boolean eligible = identity && targets.isEligible(race);
        var actions = new ArrayList<PickReviewForm.Action>();
        if (eligible && pick != null && pick.getLatestRevisionNumber() != null) {
            if (state != PickState.APPROVED) actions.add(PickReviewForm.Action.APPROVE);
            actions.add(PickReviewForm.Action.RETURN);
        }
        var decision = deadlines.assess(new PickDeadlinePolicy.Context(eligible,
                day.isPicksOpen(), state == PickState.APPROVED, pick != null && pick.isManualClosed(), MatchdayPickWindowRules.deadline(race)));
        String deadline = "Not configured"; String deadlineState = "No pick deadline";
        var effectiveDeadline = MatchdayPickWindowRules.deadline(race);
        if (effectiveDeadline != null) {
            deadline = effectiveDeadline + " Europe/Berlin";
            try {
                var cutoff = deadlines.resolveDeadline(effectiveDeadline);
                deadline += " " + cutoff.atZone(ZoneId.of("Europe/Berlin")).getOffset();
                deadlineState = clock.instant().isBefore(cutoff) ? "Before deadline" : DEADLINE_PASSED;
            } catch (BusinessRuleException ambiguous) { deadlineState = "Deadline requires management review"; }
        }
        return new Row(race.getId(), season.getId(), day.getId(), PickTargetService.label(season, race, seasonRaces, groupName), season.getDisplayLabel(), day.getLabel(),
                state, pick == null ? 0 : pick.getVersion(), pick == null ? null : pick.getLatestRevisionNumber(),
                pick == null ? null : pick.getApprovedRevisionNumber(), deadline, deadlineState,
                day.isPicksOpen(), pick != null && pick.isManualClosed(), identity ? decision.reason()
                        : pick.isOfAwayTeam(race) ? "Home and away were swapped after this pick" : "Target identity changed; resolve before review",
                identity, actions, pick != null && pick.hasSubmissionAfterApproval(),
                race.getPlayoffMatchup() != null ? "/admin/pick-windows/playoffs/" + race.getPlayoffMatchup().getId()
                        : race.getMatch() != null ? "/admin/pick-windows/matches/" + race.getMatch().getId() : null);
    }

    private Race race(UUID id) {
        var race = races.findById(id).orElseThrow(MatchdayPickAdminService::unavailable);
        if (race.getMatchday() == null || race.getHomeTeam() == null) throw unavailable();
        return race;
    }
    private List<Value> values(PickPayload payload, RaceDistanceUnit distance) {
        return values(new PickSetupSnapshot(payload.trackId(), payload.carId(), payload.carPoolEntryId(), RaceSettingsValues.from(payload), payload.lobbyRulesProfile()), distance);
    }
    private List<Value> values(PickSetupSnapshot snapshot, RaceDistanceUnit distance) {
        var v = snapshot.settings();
        var car = snapshot.carId() == null ? null : cars.findById(snapshot.carId()).orElseThrow();
        return List.of(new Value("Season rules", snapshot.lobbyRulesProfile().getLabel()),
                new Value("Start type", v.startType() == null ? "Not set" : v.startType().getLabel()),
                new Value("Race slipstream", v.slipstream() == null ? "Not set" : v.slipstream().getLabel()),
                new Value("Track", snapshot.trackId() == null ? "Not set" : tracks.findById(snapshot.trackId()).orElseThrow().getName()),
                new Value("Car", car == null ? "Not set" : car.getDisplayName()),
                new Value("Filter by Category", org.ctc.domain.service.RaceCarPresentation.lobbyCategory(car)),
                new Value("Pool entry", snapshot.entryId() == null ? "None" : entries.findById(snapshot.entryId()).orElseThrow().getLabel()),
                new Value(distance.getLabel(), text(distance.value(v.laps()))), new Value("Tyre wear", text(v.tyreWear())), new Value("Fuel consumption", text(v.fuelConsumption())),
                new Value("Refuelling litres/second", text(v.refuelingSpeed())), new Value("Initial fuel", text(v.initialFuel())),
                new Value("Required pit stops", text(v.requiredPitStops())), new Value("Time progression", v.timeProgressionMode() == TimeProgressionMode.EQUAL_CONDITIONS
                        ? "Equal Conditions" : v.timeProgressionMultiplier() == null ? "Not set" : v.timeProgressionMultiplier() + "x"),
                new Value("Weather", text(v.weather())), new Value("Time of day", text(v.timeOfDay())), new Value("Available tyres", text(v.availableTyres())),
                new Value("Mandatory tyres", text(v.mandatoryTyres())));
    }
    private static String text(Object value) { return value == null || value.toString().isBlank() ? "Not set" : value.toString(); }
    private static String stateReturnReason(MatchdayPick pick, List<MatchdayPickDecision> history) {
        if (pick == null || pick.getState() != PickState.RETURNED) return null;
        return history.stream().filter(decision -> decision.getKind() == PickDecisionKind.RETURN).findFirst()
                .orElseThrow(() -> new BusinessRuleException("Return history is incomplete")).getReason();
    }
    private static BusinessRuleException unavailable() { return new BusinessRuleException("Pick review target or filter is unavailable"); }
    private record Listed(Race race, MatchdayPick pick) { }
}
