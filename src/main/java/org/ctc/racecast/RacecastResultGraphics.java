package org.ctc.racecast;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import jakarta.annotation.PreDestroy;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.service.PlaywrightScreenshotter;
import org.ctc.admin.service.ProvisionalScoresGraphicService;
import org.ctc.admin.service.TeamCardService;
import org.ctc.backup.event.BackupImportSucceededEvent;
import org.ctc.backup.lock.ImportLockService;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.service.PickSessionEpoch;
import org.ctc.racecast.model.RacecastDraftStatus;
import org.ctc.racecast.repository.RacecastResultDraftRepository;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Renders the provisional scores graphic of a racecast draft once its revision is committed. A draft with an
 * unmatched name or a driver outside the leg's lineup gets no graphic, so nothing incomplete goes on air.
 * Requests are coalesced to the latest revision per draft, so a burst of results never rejects one.
 */
@Slf4j
@Component
public class RacecastResultGraphics {

    private final RacecastResultDraftRepository drafts;
    private final RacecastResultService results;
    private final RaceRepository races;
    private final RaceLineupRepository lineups;
    private final DriverRepository drivers;
    private final ProvisionalScoresGraphicService graphics;
    private final TeamCardService teamCards;
    private final PlaywrightScreenshotter screenshotter;
    private final RacecastGraphicFiles files;
    private final TransactionTemplate readOnly;
    private static final Duration RETRY_PAUSE = Duration.ofMillis(250);

    private final ImportLockService imports;
    private final PickSessionEpoch epoch;
    private final AtomicBoolean rescan = new AtomicBoolean();
    private final Map<UUID, Integer> pending = new ConcurrentHashMap<>();
    private final ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();

    @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "The collaborators are shared Spring singletons by design.")
    public RacecastResultGraphics(RacecastResultDraftRepository drafts, RacecastResultService results, RaceRepository races,
                                  RaceLineupRepository lineups, DriverRepository drivers,
                                  ProvisionalScoresGraphicService graphics, TeamCardService teamCards, PlaywrightScreenshotter screenshotter,
                                  RacecastGraphicFiles files, ImportLockService imports, PickSessionEpoch epoch,
                                  PlatformTransactionManager transactions) {
        this.imports = imports;
        this.epoch = epoch;
        this.drafts = drafts;
        this.results = results;
        this.races = races;
        this.lineups = lineups;
        this.drivers = drivers;
        this.graphics = graphics;
        this.teamCards = teamCards;
        this.screenshotter = screenshotter;
        this.files = files;
        this.readOnly = new TransactionTemplate(transactions);
        this.readOnly.setReadOnly(true);
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(1);
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.DiscardPolicy());
        executor.setThreadNamePrefix("racecast-graphic-");
        executor.initialize();
    }

    @PreDestroy
    void stop() {
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.shutdown();
    }

    @TransactionalEventListener
    public void onDraftReceived(RacecastResultService.DraftReceived received) {
        request(received.draftId(), received.revision());
    }

    @TransactionalEventListener
    public void onDraftDiscarded(RacecastResultService.DraftDiscarded discarded) {
        pending.remove(discarded.draftId());
        try {
            files.deleteOlder(discarded.draftId(), -1);
        } catch (RuntimeException e) {
            log.warn("racecast graphics of discarded draft {} could not be removed: {}", discarded.draftId(),
                    e.getClass().getSimpleName());
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void afterStart() {
        try {
            renderMissing();
        } catch (RuntimeException e) {
            log.warn("racecast graphics could not be checked at startup: {}", e.getClass().getSimpleName());
        }
    }

    /** The restore still holds its lock and swaps the upload tree after this; the worker scans once it is released. */
    @TransactionalEventListener
    public void afterRestore(BackupImportSucceededEvent event) {
        rescan.set(true);
        executor.execute(this::drain);
    }

    /** Queues every open draft whose current revision has no graphic file, e.g. after a restart or a restore. */
    public void renderMissing() {
        var missing = readOnly.execute(status -> drafts.findByStatusOrderByReceivedAtDesc(RacecastDraftStatus.OPEN).stream()
                .filter(draft -> files.find(draft.getId(), draft.getRevision()).isEmpty())
                .map(draft -> Map.entry(draft.getId(), draft.getRevision())).toList());
        Objects.requireNonNull(missing).forEach(entry -> request(entry.getKey(), entry.getValue()));
    }

    /**
     * Renders and stores the graphic of one draft revision and removes older ones; stores nothing when the draft moved
     * on, was discarded or is incomplete.
     *
     * @return {@code false} when a restore refused the write or happened meanwhile, so the revision must be rendered again
     */
    public boolean render(UUID draftId, int revision) {
        long generation = epoch.getAsLong();
        try {
            var raceIds = readOnly.execute(status -> drafts.findById(draftId).stream().map(draft -> draft.getRaceId()).toList());
            teamCards.renderAhead(Objects.requireNonNull(raceIds), false);
            var html = readOnly.execute(status -> draftHtml(draftId, revision));
            var png = html == null ? null : screenshotter.apply(html);
            if (!imports.tryEnterWriter()) return false;
            try {
                if (generation != epoch.getAsLong()) return false;
                files.deleteOlder(draftId, revision);
                if (png == null) return true;
                files.store(draftId, revision, png);
                if (!Boolean.TRUE.equals(readOnly.execute(status -> current(draftId, revision)))) {
                    files.deleteOlder(draftId, revision + 1);
                }
            } finally {
                imports.exitWriter();
            }
        } catch (RuntimeException e) {
            log.warn("racecast graphic for draft {} revision {} failed: {}", draftId, revision, e.getClass().getSimpleName());
        }
        return true;
    }

    /** True when no render is queued or running. */
    public boolean idle() {
        return pending.isEmpty() && !rescan.get() && executor.getActiveCount() == 0 && executor.getQueueSize() == 0;
    }

    public Optional<Path> graphic(UUID draftId, int revision) {
        return files.find(draftId, revision);
    }

    private void request(UUID draftId, int revision) {
        pending.merge(draftId, revision, Math::max);
        executor.execute(this::drain);
    }

    private void drain() {
        while (!pending.isEmpty() || rescan.get()) {
            if (imports.isLocked()) {
                if (!pause()) return;
                continue;
            }
            if (rescan.getAndSet(false)) renderMissing();
            boolean refused = false;
            for (var entry : List.copyOf(pending.entrySet())) {
                if (pending.remove(entry.getKey(), entry.getValue()) && !render(entry.getKey(), entry.getValue())) {
                    pending.merge(entry.getKey(), entry.getValue(), Math::max);
                    refused = true;
                }
            }
            if (refused && !pause()) return;
        }
    }

    private boolean pause() {
        try {
            Thread.sleep(RETRY_PAUSE);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private boolean current(UUID draftId, int revision) {
        return drafts.findById(draftId)
                .filter(draft -> draft.getStatus() == RacecastDraftStatus.OPEN && draft.getRevision() == revision).isPresent();
    }

    private String draftHtml(UUID draftId, int revision) {
        var draft = drafts.findById(draftId).orElse(null);
        if (draft == null || draft.getStatus() != RacecastDraftStatus.OPEN || draft.getRevision() != revision) return null;
        var review = results.review(draft.getRaceId()).filter(found -> found.revision() == revision).orElse(null);
        var leg = races.findById(draft.getRaceId()).orElse(null);
        if (review == null || leg == null || review.lines().isEmpty()) return null;
        var lineup = new HashSet<UUID>();
        lineups.findByRaceId(leg.getId()).stream().map(RaceLineup::getDriver).forEach(driver -> lineup.add(driver.getId()));
        if (review.lines().stream().anyMatch(line -> line.exactDriverId() == null || !lineup.contains(line.exactDriverId()))) {
            log.info("racecast draft {} revision {} has unmatched drivers; no graphic", draftId, revision);
            return null;
        }
        List<RaceResult> rows = review.lines().stream().map(line -> new RaceResult(leg,
                drivers.findById(line.exactDriverId()).orElseThrow(), line.pos(),
                review.grid().getOrDefault(line.exactDriverId(), 0),
                Objects.equals(review.fastest(), line.entry()))).toList();
        return graphics.draftHtml(leg, rows);
    }
}
