package org.ctc.admin.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** The broadcast graphics of matchdays, playoff rounds and seasons, one file each below {@code uploads/broadcast}. */
@Component
public class BroadcastGraphicStore {

    public enum Kind { MATCHUPS, SCHEDULE }

    private final Path directory;

    public BroadcastGraphicStore(@Value("${app.upload-dir:uploads}") String uploadDir) {
        this.directory = Path.of(uploadDir).toAbsolutePath().normalize().resolve("broadcast");
    }

    public void storeMatchday(UUID matchdayId, Kind kind, byte[] png) {
        store(matchdayFile(matchdayId, kind), png);
    }

    public Optional<Path> matchday(UUID matchdayId, Kind kind) {
        return existing(matchdayFile(matchdayId, kind));
    }

    public void storeRound(UUID roundId, Kind kind, byte[] png) {
        store(roundFile(roundId, kind), png);
    }

    public Optional<Path> round(UUID roundId, Kind kind) {
        return existing(roundFile(roundId, kind));
    }

    public void storePowerRankings(UUID standId, byte[] png) {
        store(powerRankingsFile(standId), png);
    }

    public void deletePowerRankings(UUID standId) {
        try {
            Files.deleteIfExists(powerRankingsFile(standId));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public Optional<Path> powerRankings(UUID standId) {
        return existing(powerRankingsFile(standId));
    }

    public void storeStandings(UUID seasonId, byte[] png) {
        store(standingsFile(seasonId), png);
    }

    public Optional<Path> standings(UUID seasonId) {
        return existing(standingsFile(seasonId));
    }

    private Path matchdayFile(UUID matchdayId, Kind kind) {
        return directory.resolve("matchdays").resolve(matchdayId.toString()).resolve(fileName(kind));
    }

    private Path roundFile(UUID roundId, Kind kind) {
        return directory.resolve("playoff-rounds").resolve(roundId.toString()).resolve(fileName(kind));
    }

    private Path powerRankingsFile(UUID standId) {
        return directory.resolve("power-rankings").resolve(standId + ".png");
    }

    private Path standingsFile(UUID seasonId) {
        return directory.resolve("seasons").resolve(seasonId.toString()).resolve("standings.png");
    }

    private static String fileName(Kind kind) {
        return kind.name().toLowerCase(Locale.ROOT) + ".png";
    }

    private static Optional<Path> existing(Path file) {
        return Files.isRegularFile(file) ? Optional.of(file) : Optional.empty();
    }

    // A reader sees the old or the new file, never a partly written one.
    private static void store(Path target, byte[] png) {
        try {
            var directory = Objects.requireNonNull(target.getParent());
            Files.createDirectories(directory);
            var temporary = Files.createTempFile(directory, ".broadcast-", ".tmp");
            try {
                Files.write(temporary, png);
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("broadcast graphic could not be stored", e);
        }
    }
}
