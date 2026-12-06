package org.ctc.racecast;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.service.ProvisionalScoresGraphicService;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.racecast.model.RacecastDraftStatus;
import org.ctc.racecast.repository.RacecastResultDraftRepository;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Renders the provisional scores graphic of a racecast draft once its revision is committed. A draft with an
 * unmatched name or a driver outside the leg's lineup gets no graphic, so nothing incomplete goes on air.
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
    private final RacecastGraphicFiles files;
    private final TransactionTemplate readOnly;
    private final ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();

    public RacecastResultGraphics(RacecastResultDraftRepository drafts, RacecastResultService results, RaceRepository races,
                                  RaceLineupRepository lineups, DriverRepository drivers,
                                  ProvisionalScoresGraphicService graphics, RacecastGraphicFiles files,
                                  PlatformTransactionManager transactions) {
        this.drafts = drafts;
        this.results = results;
        this.races = races;
        this.lineups = lineups;
        this.drivers = drivers;
        this.graphics = graphics;
        this.files = files;
        this.readOnly = new TransactionTemplate(transactions);
        this.readOnly.setReadOnly(true);
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(16);
        executor.setThreadNamePrefix("racecast-graphic-");
        executor.initialize();
    }

    @PreDestroy
    void stop() {
        executor.shutdown();
    }

    @TransactionalEventListener
    public void onDraftReceived(RacecastResultService.DraftReceived received) {
        executor.execute(() -> render(received.draftId(), received.revision()));
    }

    /** Renders and stores the graphic of one draft revision; does nothing when the draft moved on or is incomplete. */
    public void render(UUID draftId, int revision) {
        try {
            var png = readOnly.execute(status -> draftPng(draftId, revision));
            if (png != null) files.store(draftId, revision, png);
        } catch (RuntimeException e) {
            log.warn("racecast graphic for draft {} revision {} failed: {}", draftId, revision, e.getClass().getSimpleName());
        }
    }

    public Optional<Path> graphic(UUID draftId, int revision) {
        return files.find(draftId, revision);
    }

    private byte[] draftPng(UUID draftId, int revision) {
        var draft = drafts.findById(draftId).orElse(null);
        if (draft == null || draft.getStatus() != RacecastDraftStatus.OPEN || draft.getRevision() != revision) return null;
        var review = results.review(draft.getRaceId()).orElse(null);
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
        try {
            return graphics.generateDraft(leg, rows);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
