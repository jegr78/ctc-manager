package org.ctc.admin.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Removes the unfinished race graphics that stay when the application is killed while it writes one. */
@Slf4j
@Component
class RenderLeftovers {

	private static final Duration ABANDONED_AFTER = Duration.ofHours(1);

	private final Path races;

	RenderLeftovers(@Value("${app.upload-dir:uploads}") String uploadDir) {
		this.races = Path.of(uploadDir).toAbsolutePath().normalize().resolve("races");
	}

	@EventListener(ApplicationReadyEvent.class)
	void remove() {
		if (!Files.isDirectory(races)) return;
		var limit = Instant.now().minus(ABANDONED_AFTER);
		try (var files = Files.find(races, 2, (file, attributes) -> attributes.isRegularFile()
				&& attributes.lastModifiedTime().toInstant().isBefore(limit)
				&& SandboxedHtmlRenderer.TEMPORARY_FILE.matcher(String.valueOf(file.getFileName())).matches())) {
			for (var file : files.toList()) {
				Files.deleteIfExists(file);
				log.info("Removed the unfinished graphic {}", file);
			}
		} catch (IOException | UncheckedIOException e) {
			log.warn("Unfinished race graphics could not be removed: {}", e.toString());
		}
	}
}
