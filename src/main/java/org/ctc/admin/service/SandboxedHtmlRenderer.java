package org.ctc.admin.service;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.ServiceWorkerPolicy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.GraphicRenderException;
import org.ctc.util.LogSanitizer;

/**
 * Screenshots graphics HTML in a Chromium context without JavaScript and without network access.
 * Images and fonts must be embedded as {@code data:} URIs; every other request is aborted, and
 * Chromium itself starts with an unreachable proxy and no host resolution.
 */
@Slf4j
public final class SandboxedHtmlRenderer {

	private static final List<String> NO_NETWORK_ARGS = List.of(
			"--proxy-server=http://127.0.0.1:9",
			"--proxy-bypass-list=<-loopback>",
			"--host-resolver-rules=MAP * ~NOTFOUND");

	/** Below the 50 s MariaDB waits for a row lock, because race graphics are drawn while their season is locked. */
	private static final Duration LIMIT = Duration.ofSeconds(45);

	private SandboxedHtmlRenderer() {
	}

	/**
	 * Replaces the file only by a finished image.
	 *
	 * @throws GraphicRenderException when the browser fails or does not finish within 45 seconds
	 */
	public static void screenshot(String html, int width, int height, boolean omitBackground, Path outputFile) throws IOException {
		screenshot(html, width, height, omitBackground, outputFile, LIMIT);
	}

	static void screenshot(String html, int width, int height, boolean omitBackground, Path outputFile, Duration limit) throws IOException {
		byte[] png;
		try {
			png = inSandbox(width, height, new BrowserType.LaunchOptions(), limit, page -> {
				page.setContent(html);
				return page.screenshot(new Page.ScreenshotOptions().setFullPage(false).setOmitBackground(omitBackground));
			});
		} catch (RuntimeException failure) {
			log.warn("The browser could not draw a graphic: {}", LogSanitizer.sanitize(failure.getMessage()));
			throw new GraphicRenderException("The browser could not draw the graphic. Try again.", failure);
		}
		replace(outputFile.toAbsolutePath(), png);
	}

	private static void replace(Path file, byte[] png) throws IOException {
		Path temporary = file.resolveSibling("." + file.getFileName() + "-" + UUID.randomUUID() + ".tmp");
		try {
			Files.write(temporary, png);
			Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} finally {
			Files.deleteIfExists(temporary);
		}
	}

	/**
	 * Runs the action on an empty page of the sandbox and ends the browser afterwards. After the limit it interrupts this
	 * thread; the action must not call this method again.
	 */
	static <T> T inSandbox(int width, int height, BrowserType.LaunchOptions launch, Duration limit, Function<Page, T> action) {
		try (var deadline = RenderDeadline.after(limit)) {
			return inSandbox(width, height, launch, action);
		}
	}

	private static <T> T inSandbox(int width, int height, BrowserType.LaunchOptions launch, Function<Page, T> action) {
		try (Playwright pw = Playwright.create(new Playwright.CreateOptions()
				.setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")));
		     Browser browser = pw.chromium().launch(launch
				     .setHeadless(true)
				     .setArgs(NO_NETWORK_ARGS));
		     BrowserContext context = browser.newContext(new Browser.NewContextOptions()
				     .setJavaScriptEnabled(false)
				     .setOffline(true)
				     .setServiceWorkers(ServiceWorkerPolicy.BLOCK)
				     .setViewportSize(width, height))) {
			context.route("**/*", Route::abort);
			return action.apply(context.newPage());
		}
	}
}
