package org.ctc.racecast;

import static org.ctc.util.LogSanitizer.sanitize;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.dataimport.DriverMatchingService;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.service.RaceService;
import org.ctc.racecast.api.ResultBody;
import org.ctc.racecast.api.ResultStatus;
import org.ctc.racecast.model.RacecastDraftStatus;
import org.ctc.racecast.model.RacecastResultDraft;
import org.ctc.racecast.repository.RacecastResultDraftRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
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
    static final int FIELD_MAX = 128;
    private final RacecastEventService events;
    private final RacecastResultDraftRepository drafts;
    private final DriverMatchingService driverMatching;
    private final RacecastQualifyingMemory qualifying;
    private final RaceService raceService;
    private final RacecastGraphicFiles graphicFiles;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final ObjectMapper json;

    /** Published when a draft revision is stored; its graphic is rendered after the commit. */
    public record DraftReceived(UUID draftId, int revision) { }

    /** Published when a draft is discarded; its graphics are deleted after the commit. */
    public record DraftDiscarded(UUID draftId) { }

    private static final TypeReference<Map<String, Integer>> GRID = new TypeReference<>() { };

    private record StoredRow(int pos, String entry, String driver) { }

    private record Stored(List<StoredRow> entries, String fastest) { }

    /** One classified row as the review sees it: an exact match, else a similar driver, else nothing. */
    public record Line(int pos, String entry, String name, UUID exactDriverId, String similarPsnId) { }

    /** The open draft of a leg, matched against today's drivers and aliases; {@code grid} is qualifying by driver id. */
    public record DraftReview(UUID draftId, int revision, List<Line> lines, String fastest, Map<UUID, Integer> grid) {

        public DraftReview {
            lines = List.copyOf(lines);
            grid = Map.copyOf(grid);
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
        var draft = drafts.findByRaceIdForUpdate(leg.getId()).orElseGet(() -> new RacecastResultDraft(leg.getId(), reference));
        var grid = new HashMap<String, Integer>();
        qualifying.positions(reference, leg.getId()).forEach((driver, pos) -> grid.put(driver.toString(), pos));
        if (grid.isEmpty() && draft.getQualifying() != null) grid.putAll(read(draft.getQualifying(), GRID));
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
            Map<String, Integer> grid = read(draft.getQualifying(), GRID);
            var known = driverMatching.findExactDrivers(stored.entries().stream().map(StoredRow::driver).toList());
            var lines = stored.entries().stream().map(row -> {
                var exact = Optional.ofNullable(known.get(row.driver())).map(Driver::getId).orElse(null);
                var similar = exact != null ? null : driverMatching.findDriver(row.driver()).driver();
                return new Line(row.pos(), row.entry(), row.driver(), exact, similar == null ? null : similar.getPsnId());
            }).toList();
            var positions = grid.entrySet().stream()
                    .collect(Collectors.toMap(entry -> UUID.fromString(entry.getKey()), Map.Entry::getValue));
            return new DraftReview(draft.getId(), draft.getRevision(), lines, stored.fastest(), positions);
        });
    }

    /** Saves the reviewed rows and marks the draft confirmed, both or neither. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public String confirm(UUID raceId, UUID draftId, int reviewedRevision, List<RaceService.RaceResultData> results, String manager) {
        var draft = drafts.findByIdForUpdate(draftId).filter(found -> found.getRaceId().equals(raceId))
                .orElseThrow(() -> new BusinessRuleException("The racecast draft no longer exists. Reload the results."));
        if (draft.getStatus() != RacecastDraftStatus.OPEN || draft.getRevision() != reviewedRevision) {
            throw new BusinessRuleException("The racecast draft changed since the review was opened. Reload the review.");
        }
        var message = raceService.saveResults(raceId, results, manager);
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
        var names = stored.entries().stream().map(StoredRow::driver).toList();
        var known = driverMatching.findExactDrivers(names);
        var unmatched = names.stream().filter(name -> !known.containsKey(name)).toList();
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

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("racecast draft could not be written", e);
        }
    }

    private <T> T read(String text, TypeReference<T> type) {
        try {
            return json.readValue(text, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("racecast draft could not be read", e);
        }
    }
}
