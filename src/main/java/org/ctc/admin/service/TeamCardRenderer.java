package org.ctc.admin.service;

import java.io.IOException;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.GraphicRenderException;
import org.springframework.stereotype.Component;

/** Renders the HTML of a team card as a 1080×1920 PNG. */
@Slf4j
@Component
public class TeamCardRenderer {

	/** Tries again once, because Chromium sometimes refuses the capture while many browsers start at once. */
	public byte[] render(String html) throws IOException {
		try {
			return SandboxedHtmlRenderer.png(html, 1080, 1920, false);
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
			return SandboxedHtmlRenderer.png(html, 1080, 1920, false);
		}
	}

	private static boolean isChromiumCaptureRace(GraphicRenderException e) {
		String msg = e.getCause().getMessage();
		return msg != null && msg.contains("Protocol error (Page.captureScreenshot)");
	}
}
