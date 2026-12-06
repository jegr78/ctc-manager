package org.ctc.racecast;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** The provisional scores graphics of racecast drafts, one PNG per draft revision in the upload directory. */
@Component
public class RacecastGraphicFiles {

    private final Path directory;

    public RacecastGraphicFiles(@Value("${app.upload-dir:uploads}") String uploadDir) {
        this.directory = Path.of(uploadDir).toAbsolutePath().normalize().resolve("racecast");
    }

    public Path store(UUID draftId, int revision, byte[] png) {
        try {
            Files.createDirectories(directory);
            var target = path(draftId, revision);
            var temporary = Files.createTempFile(directory, ".graphic-", ".png");
            Files.write(temporary, png);
            return Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException("racecast graphic could not be stored", e);
        }
    }

    public Optional<Path> find(UUID draftId, int revision) {
        var path = path(draftId, revision);
        return Files.isRegularFile(path) ? Optional.of(path) : Optional.empty();
    }

    public static String url(UUID draftId, int revision) {
        return "/racecast/v1/graphic/" + draftId + "/" + revision + ".png";
    }

    private Path path(UUID draftId, int revision) {
        return directory.resolve(draftId + "-r" + revision + ".png");
    }
}
