package org.ctc.admin.service;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.ServiceWorkerPolicy;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Screenshots graphics HTML in a Chromium context without JavaScript and without network access.
 * Images and fonts must be embedded as {@code data:} URIs; every other request is aborted, and
 * Chromium itself starts with an unreachable proxy and no host resolution.
 */
public final class SandboxedHtmlRenderer {

	private static final List<String> NO_NETWORK_ARGS = List.of(
			"--proxy-server=http://127.0.0.1:9",
			"--proxy-bypass-list=<-loopback>",
			"--host-resolver-rules=MAP * ~NOTFOUND");

	private SandboxedHtmlRenderer() {
	}

	public static void screenshot(String html, int width, int height, boolean omitBackground, Path outputFile) {
		inSandbox(width, height, new BrowserType.LaunchOptions(), page -> {
			page.setContent(html);
			return page.screenshot(new Page.ScreenshotOptions()
					.setPath(outputFile)
					.setFullPage(false)
					.setOmitBackground(omitBackground));
		});
	}

	/** Runs the action on an empty page of the sandbox and ends the browser afterwards. */
	static <T> T inSandbox(int width, int height, BrowserType.LaunchOptions launch, Function<Page, T> action) {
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
