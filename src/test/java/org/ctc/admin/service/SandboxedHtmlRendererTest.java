package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.PlaywrightException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.ctc.domain.exception.GraphicRenderException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.stubbing.Answer;

class SandboxedHtmlRendererTest {

	private static final byte[] PNG = {1, 2, 3};
	private static final Answer<Object> WAITS_FOREVER = call -> {
		try {
			if (new CountDownLatch(1).await(5, TimeUnit.SECONDS)) throw new IllegalStateException("The latch opened");
		} catch (InterruptedException interrupted) {
			throw new PlaywrightException("Failed to read message", interrupted);
		}
		throw new AssertionError("Nothing ended the wait");
	};

	@TempDir
	private Path directory;

	private final Playwright playwright = mock(Playwright.class);
	private final Browser browser = mock(Browser.class);
	private final BrowserContext context = mock(BrowserContext.class);
	private final Page page = mock(Page.class);
	private final AtomicReference<Playwright.CreateOptions> options = new AtomicReference<>();
	private Path graphic;

	@BeforeEach
	void setUp() throws IOException {
		var type = mock(BrowserType.class);
		when(playwright.chromium()).thenReturn(type);
		when(type.launch(any(BrowserType.LaunchOptions.class))).thenReturn(browser);
		when(browser.newContext(any(Browser.NewContextOptions.class))).thenReturn(context);
		when(context.newPage()).thenReturn(page);
		when(page.screenshot(any())).thenReturn(PNG);
		graphic = Files.writeString(directory.resolve("lineup.png"), "previous");
	}

	@Test
	void whenRenderingLocalGraphic_thenDriverCannotInstallBrowsersFromNetwork() throws IOException {
		// when
		draw(Duration.ofSeconds(30));

		// then
		assertThat(options.get()).as("local rendering must control driver installation").isNotNull();
		assertThat(options.get().env).containsEntry("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1");
	}

	@Test
	void givenEarlierGraphic_whenDrawnAgain_thenItIsReplacedAndNothingElseStays() throws IOException {
		// when
		draw(Duration.ofSeconds(30));

		// then
		assertThat(graphic).hasBinaryContent(PNG);
		assertThat(filesInDirectory()).containsExactly("lineup.png");
	}

	@Test
	void givenBrowserThatDiesWhileThePageOpens_whenTheLimitHasPassed_thenTheOldGraphicStaysAndTheNextRenderWorks() throws IOException {
		// given
		when(context.newPage()).thenAnswer(WAITS_FOREVER).thenReturn(page);
		doAnswer(WAITS_FOREVER).doNothing().when(browser).close();

		// when / then
		assertThatThrownBy(() -> draw(Duration.ofSeconds(1))).isInstanceOf(GraphicRenderException.class)
				.hasMessage("The browser could not draw the graphic. Try again.");
		assertThat(Thread.currentThread().isInterrupted()).as("the thread is free for other work").isFalse();
		assertThat(graphic).hasContent("previous");
		assertThat(filesInDirectory()).containsExactly("lineup.png");

		draw(Duration.ofSeconds(30));
		assertThat(graphic).hasBinaryContent(PNG);
	}

	@Test
	void givenBrowserThatReportsItsEnd_whenDrawn_thenTheAdminGetsAMessageAndTheOldGraphicStays() {
		// given
		var closed = new PlaywrightException("Target page, context or browser has been closed");
		when(page.screenshot(any())).thenThrow(closed);

		// when / then
		assertThatThrownBy(() -> draw(Duration.ofSeconds(30))).isInstanceOf(GraphicRenderException.class)
				.hasMessage("The browser could not draw the graphic. Try again.").hasCause(closed);
		assertThat(graphic).hasContent("previous");
	}

	@Test
	void givenDriverThatDoesNotStart_whenDrawn_thenTheAdminGetsTheSameMessage() {
		// given
		var noDriver = new RuntimeException("Failed to create driver");
		try (var factory = mockStatic(Playwright.class)) {
			factory.when(() -> Playwright.create(any(Playwright.CreateOptions.class))).thenThrow(noDriver);

			// when / then
			assertThatThrownBy(() -> SandboxedHtmlRenderer.png("<p>Local graphic</p>", 100, 100, false)).isInstanceOf(GraphicRenderException.class)
					.hasMessage("The browser could not draw the graphic. Try again.").hasCause(noDriver);
		}
	}

	private void draw(Duration limit) throws IOException {
		try (var factory = mockStatic(Playwright.class)) {
			factory.when(() -> Playwright.create(any(Playwright.CreateOptions.class))).thenAnswer(call -> {
				options.set(call.getArgument(0));
				return playwright;
			});
			SandboxedHtmlRenderer.screenshot("<p>Local graphic</p>", 100, 100, false, graphic, limit);
		}
	}

	private List<String> filesInDirectory() throws IOException {
		try (var files = Files.list(directory)) {
			return files.map(file -> String.valueOf(file.getFileName())).toList();
		}
	}
}
