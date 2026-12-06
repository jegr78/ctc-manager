package org.ctc.racecast;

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
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.service.PlaywrightScreenshotter;
import org.ctc.admin.service.ProvisionalScoresGraphicService;
import org.ctc.backup.event.BackupImportSucceededEvent;
import org.ctc.backup.lock.ImportLockService;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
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
    private final PlaywrightScreenshotter screenshotter;
    private final RacecastGraphicFiles files;
    private final TransactionTemplate readOnly;
    private static final Duration RESTORE_PAUSE = Duration.ofMillis(250);

    private final ImportLockService imports;
    private final Map<UUID, Integer> pending = new ConcurrentHashMap<>();
    private final ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();

    public RacecastResultGraphics(RacecastResultDraftRepository drafts, RacecastResultService results, RaceRepository races,
                                  RaceLineupRepository lineups, DriverRepository drivers,
                                  ProvisionalScoresGraphicService graphics, PlaywrightScreenshotter screenshotter,
                                  RacecastGraphicFiles files, ImportLockService imports,
                                  PlatformTransactionManager transactions) {
        this.imports = imports;
        this.drafts = drafts;
        this.results = results;
        this.races = races;
        this.lineups = lineups;
        this.drivers = drivers;
        this.graphics = graphics;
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
        renderMissing();
    }

    @TransactionalEventListener
    public void afterRestore(BackupImportSucceededEvent event) {
        renderMissing();
    }

    /** Queues every open draft whose current revision has no graphic file, e.g. after a restart or a restore. */
    public void renderMissing() {
        var missing = readOnly.execute(status -> drafts.findByStatusOrderByReceivedAtDesc(RacecastDraftStatus.OPEN).stream()
                .filter(draft -> files.find(draft.getId(), draft.getRevision()).isEmpty())
                .map(draft -> Map.entry(draft.getId(), draft.getRevision())).toList());
        Objects.requireNonNull(missing).forEach(entry -> request(entry.getKey(), entry.getValue()));
    }

    /**
     * Renders and stores the graphic of one draft revision; does nothing when the draft moved on or is incomplete.
     *
     * @return {@code false} when a restore refused the write and the revision must be rendered again later
     */
    public boolean render(UUID draftId, int revision) {
        try {
            var html = readOnly.execute(status -> draftHtml(draftId, revision));
            if (html == null) return true;
            var png = screenshotter.apply(html);
            if (!imports.tryEnterWriter()) return false;
            try {
                files.store(draftId, revision, png);
                files.deleteOlder(draftId, revision);
            } finally {
                imports.exitWriter();
            }
        } catch (RuntimeException e) {
            log.warn("racecast graphic for draft {} revision {} failed: {}", draftId, revision, e.getClass().getSimpleName());
        }
        return true;
    }

    public Optional<Path> graphic(UUID draftId, int revision) {
        return files.find(draftId, revision);
    }

    private void request(UUID draftId, int revision) {
        pending.merge(draftId, revision, Math::max);
        executor.execute(this::drain);
    }

    private void drain() {
        while (!pending.isEmpty()) {
            if (imports.isLocked()) {
                if (!pauseWhileRestoring()) return;
                continue;
            }
            for (var entry : List.copyOf(pending.entrySet())) {
                if (pending.remove(entry.getKey(), entry.getValue()) && !render(entry.getKey(), entry.getValue())) {
                    pending.merge(entry.getKey(), entry.getValue(), Math::max);
                }
            }
            if (!pending.isEmpty() && !pauseWhileRestoring()) return;
        }
    }

    private boolean pauseWhileRestoring() {
        try {
            Thread.sleep(RESTORE_PAUSE);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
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
