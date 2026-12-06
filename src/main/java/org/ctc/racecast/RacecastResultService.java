package org.ctc.racecast;

import static org.ctc.util.LogSanitizer.sanitize;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.dto.RaceResultForm;
import org.ctc.dataimport.DriverMatchingService;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.service.RaceService;
import org.ctc.racecast.api.ResultBody;
import org.ctc.racecast.api.ResultStatus;
import org.ctc.racecast.model.RacecastDraftStatus;
import org.ctc.racecast.model.RacecastResultDraft;
import org.ctc.racecast.repository.RacecastResultDraftRepository;
import org.ctc.racecast.web.UnknownReferenceException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps racecast's final classification of a leg as a draft. Nothing reaches the race until an admin
 * reviews the draft in the leg's results editor and saves it through {@link RaceService#saveResults}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RacecastResultService {

    static final int MAX_ENTRIES = 64;
    static final int MESSAGE_MAX = 200;
    static final int NAME_MAX = 60;
    static final int FIELD_MAX = 128;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final RacecastEventService events;
    private final RacecastResultDraftRepository drafts;
    private final DriverMatchingService driverMatching;
    private final RacecastQualifyingMemory qualifying;
    private final RaceService raceService;
    private final RacecastGraphicFiles graphicFiles;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    /** Published when a draft revision is stored; its graphic is rendered after the commit. */
    public record DraftReceived(UUID draftId, int revision) { }

    /** Published when a draft is discarded; its graphics are deleted after the commit. */
    public record DraftDiscarded(UUID draftId) { }

    private record StoredRow(int pos, String entry, String driver) { }

    private record Stored(List<StoredRow> entries, String fastest) { }

    /** One classified row as the review sees it: an exact match, else a similar driver, else nothing. */
    public record Line(int pos, String entry, String name, UUID exactDriverId, String similarPsnId) { }

    /** The open draft of a leg, matched against today's drivers and aliases. */
    public record DraftReview(UUID draftId, int revision, List<Line> lines, String fastest, Map<UUID, Integer> grid) {

        public DraftReview {
            lines = List.copyOf(lines);
            grid = Map.copyOf(grid);
        }

        /** Fills the editor rows from the classification and returns what the admin must look at. */
        public List<String> applyTo(List<RaceResultForm> rows) {
            var notes = new ArrayList<String>();
            var byDriver = rows.stream().filter(row -> row.getDriverId() != null)
                    .collect(Collectors.toMap(RaceResultForm::getDriverId, Function.identity(), (first, second) -> first));
            var placed = new HashSet<UUID>();
            for (var line : lines) {
                var name = RacecastText.limit(line.name(), NAME_MAX);
                if (line.exactDriverId() == null) {
                    notes.add(line.similarPsnId() == null
                            ? "P%d %s matches no driver. Add the name as an alias and reload.".formatted(line.pos(), name)
                            : "P%d %s matches no driver. Similar: %s. Add the name as an alias and reload."
                                    .formatted(line.pos(), name, line.similarPsnId()));
                    continue;
                }
                var row = byDriver.get(line.exactDriverId());
                if (row == null) {
                    notes.add("P%d %s is not in this leg's lineup.".formatted(line.pos(), name));
                    continue;
                }
                row.setPosition(line.pos());
                row.setFastestLap(fastest != null && fastest.equals(line.entry()));
                placed.add(row.getDriverId());
            }
            if (grid.isEmpty()) notes.add("racecast sent no qualifying order for this leg. Enter the qualifying positions.");
            for (var row : rows) {
                if (row.getDriverId() == null) continue;
                if (!grid.isEmpty()) row.setQualiPosition(grid.getOrDefault(row.getDriverId(), 0));
                if (!placed.contains(row.getDriverId())) {
                    row.setPosition(0);
                    row.setFastestLap(false);
                    notes.add("%s has no position in the classification.".formatted(row.getDriverPsnId()));
                }
            }
            return notes;
        }
    }

    public record OpenDraft(UUID draftId, UUID raceId, String reference, int revision, Instant receivedAt) { }

    @Transactional
    public ResultStatus receive(ResultBody body) {
        validate(body);
        var pairing = events.pairing(body.ref()).orElseThrow(UnknownReferenceException::new);
        var leg = pairing.legs().stream().filter(race -> race.getId().toString().equals(body.race())).findFirst()
                .orElseThrow(UnknownReferenceException::new);
        var reference = pairing.reference().value();
        var rows = body.entries().stream().filter(Objects::nonNull)
                .filter(row -> row.pos() != null && row.pos() >= 1 && row.driver() != null)
                .sorted(Comparator.comparing(ResultBody.Row::pos))
                .map(row -> new StoredRow(row.pos(), row.entry(), row.driver())).toList();
        var grid = new HashMap<String, Integer>();
        qualifying.positions(reference, leg.getId()).forEach((driver, pos) -> grid.put(driver.toString(), pos));
        var draft = drafts.findByRaceIdForUpdate(leg.getId()).orElseGet(() -> new RacecastResultDraft(leg.getId(), reference));
        draft.replace(write(new Stored(rows, body.fastest() == null ? null : body.fastest().entry())), write(grid),
                clock.instant());
        drafts.save(draft);
        eventPublisher.publishEvent(new DraftReceived(draft.getId(), draft.getRevision()));
        log.info("racecast result draft {} revision {} received for race {}", draft.getId(), draft.getRevision(),
                sanitize(leg.getId().toString()));
        return statusOf(draft);
    }

    @Transactional(readOnly = true)
    public Optional<ResultStatus> status(String ref, String race) {
        var reference = RacecastReference.parse(ref);
        var raceId = parseUuid(race);
        if (reference.isEmpty() || raceId.isEmpty()) return Optional.empty();
        return drafts.findByRaceId(raceId.get()).filter(draft -> draft.getReference().equals(reference.get().value()))
                .map(this::statusOf);
    }

    @Transactional(readOnly = true)
    public Optional<DraftReview> review(UUID raceId) {
        return drafts.findByRaceId(raceId).filter(draft -> draft.getStatus() == RacecastDraftStatus.OPEN).map(draft -> {
            var stored = read(draft.getClassification(), new TypeReference<Stored>() { });
            Map<String, Integer> grid = read(draft.getQualifying(), new TypeReference<Map<String, Integer>>() { });
            var lines = stored.entries().stream().map(row -> {
                var exact = driverMatching.findExactDriver(row.driver()).map(Driver::getId).orElse(null);
                var similar = exact != null ? null : driverMatching.findDriver(row.driver()).driver();
                return new Line(row.pos(), row.entry(), row.driver(), exact, similar == null ? null : similar.getPsnId());
            }).toList();
            var positions = grid.entrySet().stream()
                    .collect(Collectors.toMap(entry -> UUID.fromString(entry.getKey()), Map.Entry::getValue));
            return new DraftReview(draft.getId(), draft.getRevision(), lines, stored.fastest(), positions);
        });
    }

    /** Saves the reviewed rows and marks the draft confirmed, both or neither. */
    @Transactional
    public String confirm(UUID raceId, UUID draftId, int reviewedRevision, List<RaceService.RaceResultData> results) {
        var draft = drafts.findByIdForUpdate(draftId).filter(found -> found.getRaceId().equals(raceId))
                .orElseThrow(() -> new BusinessRuleException("The racecast draft no longer exists. Reload the results."));
        if (draft.getStatus() != RacecastDraftStatus.OPEN || draft.getRevision() != reviewedRevision) {
            throw new BusinessRuleException("The racecast draft changed since the review was opened. Reload the review.");
        }
        var message = raceService.saveResults(raceId, results);
        draft.decide(RacecastDraftStatus.CONFIRMED, clock.instant());
        log.info("racecast result draft {} confirmed for race {}", draftId, raceId);
        return message;
    }

    @Transactional
    public void discard(UUID draftId) {
        drafts.findByIdForUpdate(draftId).filter(draft -> draft.getStatus() == RacecastDraftStatus.OPEN)
                .ifPresent(draft -> {
                    draft.decide(RacecastDraftStatus.DISCARDED, clock.instant());
                    eventPublisher.publishEvent(new DraftDiscarded(draftId));
                    log.info("racecast result draft {} discarded", draftId);
                });
    }

    @Transactional(readOnly = true)
    public List<OpenDraft> openDrafts() {
        return drafts.findByStatusOrderByReceivedAtDesc(RacecastDraftStatus.OPEN).stream()
                .map(draft -> new OpenDraft(draft.getId(), draft.getRaceId(), draft.getReference(), draft.getRevision(),
                        draft.getReceivedAt()))
                .toList();
    }

    private ResultStatus statusOf(RacecastResultDraft draft) {
        var status = statusWithoutGraphic(draft);
        if (draft.getStatus() == RacecastDraftStatus.DISCARDED) return status;
        return graphicFiles.find(draft.getId(), draft.getRevision())
                .map(found -> status.withGraphicUrl(RacecastGraphicFiles.url(draft.getId(), draft.getRevision())))
                .orElse(status);
    }

    private ResultStatus statusWithoutGraphic(RacecastResultDraft draft) {
        return switch (draft.getStatus()) {
            case CONFIRMED -> new ResultStatus(1, "stored", "Stored in CTC Manager", null);
            case DISCARDED -> new ResultStatus(1, "pending", "Discarded in CTC Manager", null);
            case OPEN -> new ResultStatus(1, "pending", openMessage(draft),
                    "/admin/races/" + draft.getRaceId() + "/results?draft=" + draft.getId());
        };
    }

    private String openMessage(RacecastResultDraft draft) {
        var stored = read(draft.getClassification(), new TypeReference<Stored>() { });
        var unmatched = stored.entries().stream().map(StoredRow::driver)
                .filter(name -> driverMatching.findExactDriver(name).isEmpty()).toList();
        if (unmatched.isEmpty()) return "Waiting for review";
        var noun = unmatched.size() == 1 ? "driver" : "drivers";
        return RacecastText.limit(unmatched.size() + " " + noun + " not matched: " + String.join(", ", unmatched), MESSAGE_MAX);
    }

    private static void validate(ResultBody body) {
        if (body.v() == null || body.v() != 1) throw new InvalidRacecastRequestException("v must be 1");
        if (body.ref() == null || body.race() == null) throw new InvalidRacecastRequestException("ref and race are required");
        if (body.entries() == null) throw new InvalidRacecastRequestException("entries is required");
        if (body.entries().size() > MAX_ENTRIES)
            throw new InvalidRacecastRequestException("entries must hold at most " + MAX_ENTRIES + " rows");
        var fastest = body.fastest() == null ? null : body.fastest().entry();
        if (!fits(fastest) || body.entries().stream().anyMatch(row -> row != null && !(fits(row.driver()) && fits(row.entry()))))
            throw new InvalidRacecastRequestException("driver and entry must hold at most " + FIELD_MAX + " characters");
    }

    static boolean fits(String text) {
        return text == null || text.length() <= FIELD_MAX;
    }

    private static Optional<UUID> parseUuid(String text) {
        if (text == null) return Optional.empty();
        try {
            return Optional.of(UUID.fromString(text));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static String write(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("racecast draft could not be written", e);
        }
    }

    private static <T> T read(String json, TypeReference<T> type) {
        try {
            return JSON.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("racecast draft could not be read", e);
        }
    }
}
