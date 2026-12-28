package org.ctc.admin.service;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;

public final class SandboxedRenders {

	private SandboxedRenders() {
	}

	public static void screenshot(String html, int width, int height, Path outputFile, Duration limit) throws IOException {
		SandboxedHtmlRenderer.screenshot(html, width, height, false, outputFile, limit);
	}
}
