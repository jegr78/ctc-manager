package org.ctc.admin.service;

import com.microsoft.playwright.PlaywrightException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import lombok.extern.slf4j.Slf4j;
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

	// Resource-race defense: under heavy parallel-fork load, Chromium occasionally aborts the
	// screenshot capture with "Protocol error (Page.captureScreenshot): Unable to capture screenshot".
	// The root mitigation lives in surefire/failsafe (DevDataSeeder skipped via
	// app.seed-on-startup=false); this retry is the safety-net for the remaining tail.
	private void screenshotWithRetry(String html, Path outputFile) {
		try {
			SandboxedHtmlRenderer.screenshot(html, 1080, 1920, false, outputFile);
		} catch (PlaywrightException e) {
			if (!isChromiumCaptureRace(e)) {
				throw e;
			}
			log.warn("Chromium capture-screenshot race on first attempt ({}) — retrying after 500ms",
					e.getMessage().lines().findFirst().orElse(""));
			try {
				Thread.sleep(500);
			} catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
				throw e;
			}
			SandboxedHtmlRenderer.screenshot(html, 1080, 1920, false, outputFile);
		}
	}

	private static boolean isChromiumCaptureRace(PlaywrightException e) {
		String msg = e.getMessage();
		return msg != null && msg.contains("Protocol error (Page.captureScreenshot)");
	}
}
