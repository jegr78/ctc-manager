package org.ctc.backup.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Predicate;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Startup safety net that reaps orphaned staging files left by a previous JVM that died
 * between upload and import confirmation.
 *
 * <p>On {@link ApplicationReadyEvent}, walks {@code app.backup.staging-dir} and deletes
 * every {@code upload-*.zip} and {@code upload-*.zip.meta} file.
 *
 * <p>Each new upload also removes files older than a day, because an abandoned archive can take gigabytes.
 */
@Component
@Slf4j
public class BackupStagingCleanup {

    private static final Duration ABANDONED_AFTER = Duration.ofDays(1);

    private final Path stagingDir;

    BackupStagingCleanup(@Value("${app.backup.staging-dir}") Path stagingDir) {
        this.stagingDir = stagingDir;
    }

    @EventListener(ApplicationReadyEvent.class)
    void sweepStagingDir() {
        sweep(file -> true);
    }

    /** Keeps younger files, because their import may still be open in another tab. */
    public void removeAbandoned() {
        var limit = FileTime.from(Instant.now().minus(ABANDONED_AFTER));
        sweep(file -> {
            try {
                return Files.getLastModifiedTime(file).compareTo(limit) < 0;
            } catch (IOException removed) {
                return false;
            }
        });
    }

    private void sweep(Predicate<Path> stale) {
        if (!Files.isDirectory(stagingDir)) {
            return;
        }
        try (Stream<Path> stream = Files.list(stagingDir)) {
            long deleted = stream
                    .filter(p -> {
                        String name = p.getFileName().toString();
                        return name.startsWith("upload-")
                            && (name.endsWith(".zip") || name.endsWith(".zip.meta"));
                    })
                    .filter(stale)
                    .mapToInt(this::deleteOrLog)
                    .sum();
            log.info("Cleared {} stale staging files", deleted);
        } catch (IOException e) {
            log.warn("Failed to sweep staging directory {}: {}", stagingDir, e.getMessage());
        }
    }

    private int deleteOrLog(Path p) {
        try {
            Files.delete(p);
            return 1;
        } catch (IOException e) {
            log.warn("Failed to delete stale staging file {}: {}", p, e.getMessage());
            return 0;
        }
    }
}
