package org.ctc.testsupport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** The logo files of the seeded teams, which only the first context start writes. */
record SeededLogos(Map<Path, byte[]> contents) {

    private static final String URL_PREFIX = "/uploads/";

    static final SeededLogos NONE = new SeededLogos(Map.of());

    static SeededLogos read(Path uploads, SharedDatabaseSnapshot seed) {
        Map<Path, byte[]> contents = new TreeMap<>();
        seed.tables().getOrDefault("TEAMS", Map.of()).values().stream()
                .map(team -> team.values().get(team.columns().indexOf("LOGO_URL")))
                .filter(Objects::nonNull).filter(url -> url.startsWith(URL_PREFIX))
                .map(url -> uploads.resolve(url.substring(URL_PREFIX.length())).toAbsolutePath().normalize())
                .filter(Files::isRegularFile).forEach(file -> contents.put(file, content(file)));
        return new SeededLogos(contents);
    }

    /** Writes the lost files again, so that the guard also names the next class that loses them. */
    List<Path> restoreLost() {
        List<Path> lost = contents.keySet().stream()
                .filter(file -> !Files.isRegularFile(file) || !Arrays.equals(content(file), contents.get(file))).toList();
        try {
            for (Path file : lost) {
                Files.createDirectories(file.getParent());
                Files.write(file, contents.get(file));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return lost;
    }

    private static byte[] content(Path file) {
        try {
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
