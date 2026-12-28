package org.ctc.admin.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.InfoGraphic;
import org.ctc.domain.model.InfoGraphicContent;
import org.ctc.domain.service.InfoGraphicDeletedEvent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.util.FileSystemUtils;

/**
 * PNG files of info graphics below {@code uploads/broadcast/info-graphics/<graphic>/}, named by a hash of
 * year, content and template, so an edited graphic or template never serves an outdated file.
 */
@Slf4j
@Service
public class InfoGraphicImageService {
    private final InfoGraphicGraphicService renderer;
    private final Path directory;

    public InfoGraphicImageService(InfoGraphicGraphicService renderer, @Value("${app.upload-dir:uploads}") String uploadDir) {
        this.renderer = renderer;
        this.directory = Path.of(uploadDir).toAbsolutePath().normalize().resolve("broadcast").resolve("info-graphics");
    }

    /** The stored PNG of the graphic's current content, rendered first when it is missing. */
    public Path png(InfoGraphic graphic) throws IOException {
        var stored = stored(graphic);
        if (stored.isPresent()) return stored.get();
        Path target = target(graphic);
        Path folder = folder(graphic);
        byte[] png = renderer.render(graphic.getSeason().getYear(), graphic.content());
        Files.createDirectories(folder);
        Path temporary = Files.createTempFile(folder, ".info-", ".tmp");
        try {
            Files.write(temporary, png);
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
        try (var files = Files.list(folder)) {
            files.filter(file -> !file.equals(target) && String.valueOf(file.getFileName()).endsWith(".png"))
                    .forEach(InfoGraphicImageService::deleteQuietly);
        }
        log.info("Rendered info graphic {}", graphic.getId());
        return target;
    }

    /** The stored PNG of the graphic's current content, without drawing it. */
    public Optional<Path> stored(InfoGraphic graphic) throws IOException {
        Path target = target(graphic);
        return Files.isRegularFile(target) ? Optional.of(target) : Optional.empty();
    }

    Path target(InfoGraphic graphic) throws IOException {
        String name = hash(graphic.getSeason().getYear(), graphic.content(), renderer.loadTemplate()) + ".png";
        return folder(graphic).resolve(name);
    }

    private Path folder(InfoGraphic graphic) {
        return directory.resolve(graphic.getId().toString());
    }

    public byte[] bytes(InfoGraphic graphic) throws IOException {
        return Files.readAllBytes(png(graphic));
    }

    /** Renders unsaved content for a preview without storing it. */
    public byte[] preview(int year, InfoGraphicContent content) throws IOException {
        return renderer.render(year, content);
    }

    @TransactionalEventListener
    public void onDeleted(InfoGraphicDeletedEvent event) {
        remove(event.graphicId());
    }

    void remove(UUID graphicId) {
        try {
            FileSystemUtils.deleteRecursively(directory.resolve(graphicId.toString()));
        } catch (IOException e) {
            log.warn("Could not remove the files of info graphic {}", graphicId, e);
        }
    }

    static String hash(int year, InfoGraphicContent content, String template) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (String part : new String[]{String.valueOf(year), content.titleLine1(), content.titleLine2(),
                    content.footer(), content.bulletText(), template}) {
                digest.update(String.valueOf(part).getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
            }
            return HexFormat.of().formatHex(digest.digest()).substring(0, 32);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
