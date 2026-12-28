package org.ctc.admin.service;

import com.microsoft.playwright.BrowserType;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;

public final class SandboxedRenders {

	private SandboxedRenders() {
	}

	public static void screenshot(String html, int width, int height, Path outputFile, Duration limit) throws IOException {
		SandboxedHtmlRenderer.screenshot(html, width, height, false, outputFile, limit);
	}

	/** Draws without the translation of failures and reports when the page is open. */
	public static byte[] draw(String html, int width, int height, Duration limit, Runnable pageOpen) {
		return SandboxedHtmlRenderer.inSandbox(width, height, new BrowserType.LaunchOptions(), limit, page -> {
			pageOpen.run();
			page.setContent(html);
			return page.screenshot();
		});
	}
}
