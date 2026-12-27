package org.ctc.admin.service;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.ServiceWorkerPolicy;
import java.nio.file.Path;
import java.util.Base64;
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

	/** Decodes every pixel; {@code img.decode()} also accepts damaged images that paint nothing. */
	private static final String DECODED_SIZE =
			"() => createImageBitmap(document.images[0]).then(bitmap => [bitmap.width, bitmap.height], () => null)";

	private SandboxedHtmlRenderer() {
	}

	public static void screenshot(String html, int width, int height, boolean omitBackground, Path outputFile) {
		render(html, width, height, page -> page.screenshot(new Page.ScreenshotOptions()
				.setPath(outputFile)
				.setFullPage(false)
				.setOmitBackground(omitBackground)));
	}

	/**
	 * Decodes one image and returns it as PNG in its own size, with its transparency.
	 *
	 * @throws IllegalArgumentException when Chromium cannot decode the image or it has more than {@code maxPixels}
	 */
	static byte[] imageToPng(byte[] image, String mediaType, long maxPixels) {
		String html = """
				<!DOCTYPE html>
				<html><head><style>
				html, body { margin: 0; background: transparent; }
				img { display: block; width: 100vw; height: 100vh; }
				</style></head><body><img src="data:%s;base64,%s"></body></html>
				""".formatted(mediaType, Base64.getEncoder().encodeToString(image));
		return render(html, 1, 1, page -> {
			if (!(page.evaluate(DECODED_SIZE) instanceof List<?> size)) {
				throw new IllegalArgumentException("The image cannot be decoded");
			}
			int width = ((Number) size.get(0)).intValue();
			int height = ((Number) size.get(1)).intValue();
			if ((long) width * height > maxPixels) throw new IllegalArgumentException("The image is too large");
			page.setViewportSize(width, height);
			return page.screenshot(new Page.ScreenshotOptions().setOmitBackground(true));
		});
	}

	private static <T> T render(String html, int width, int height, Function<Page, T> action) {
		try (Playwright pw = Playwright.create(new Playwright.CreateOptions()
				.setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")));
		     Browser browser = pw.chromium().launch(new BrowserType.LaunchOptions()
				     .setHeadless(true)
				     .setArgs(NO_NETWORK_ARGS));
		     BrowserContext context = browser.newContext(new Browser.NewContextOptions()
				     .setJavaScriptEnabled(false)
				     .setOffline(true)
				     .setServiceWorkers(ServiceWorkerPolicy.BLOCK)
				     .setViewportSize(width, height))) {
			context.route("**/*", Route::abort);
			Page page = context.newPage();
			page.setContent(html);
			return action.apply(page);
		}
	}
}
