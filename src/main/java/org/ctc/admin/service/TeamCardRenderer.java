package org.ctc.admin.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.GraphicRenderException;
import org.springframework.stereotype.Component;

/** Renders the HTML of a team card as a 1080×1920 PNG. */
@Slf4j
@Component
public class TeamCardRenderer {

	public byte[] render(String html) throws IOException {
		Path temporary = Files.createTempFile("team-card-", ".png");
		try {
			screenshotWithRetry(html, temporary);
			return Files.readAllBytes(temporary);
		} finally {
			Files.deleteIfExists(temporary);
		}
	}

	/** Chromium sometimes refuses the capture while many browsers start at once. */
	private void screenshotWithRetry(String html, Path outputFile) throws IOException {
		try {
			SandboxedHtmlRenderer.screenshot(html, 1080, 1920, false, outputFile);
		} catch (GraphicRenderException e) {
			if (!isChromiumCaptureRace(e)) {
				throw e;
			}
			log.warn("Chromium capture-screenshot race on first attempt ({}) — retrying after 500ms",
					e.getCause().getMessage().lines().findFirst().orElse(""));
			try {
				Thread.sleep(500);
			} catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
				throw e;
			}
			SandboxedHtmlRenderer.screenshot(html, 1080, 1920, false, outputFile);
		}
	}

	private static boolean isChromiumCaptureRace(GraphicRenderException e) {
		String msg = e.getCause().getMessage();
		return msg != null && msg.contains("Protocol error (Page.captureScreenshot)");
	}
}
