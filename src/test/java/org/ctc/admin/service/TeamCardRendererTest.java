package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;

import com.microsoft.playwright.PlaywrightException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.ctc.domain.exception.GraphicRenderException;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.stubbing.Answer;

class TeamCardRendererTest {

	private static final byte[] PNG = {1, 2, 3};

	private final TeamCardRenderer renderer = new TeamCardRenderer();

	@Test
	void givenBrowserThatFailsToCaptureOnce_whenRender_thenTheSecondAttemptCounts() throws IOException {
		// given
		try (var sandbox = mockStatic(SandboxedHtmlRenderer.class)) {
			var drawn = drawing(sandbox, failure("Protocol error (Page.captureScreenshot): Unable to capture screenshot"));

			// when
			byte[] card = renderer.render("<p>Card</p>");

			// then
			assertThat(card).isEqualTo(PNG);
			sandbox.verify(drawn, times(2));
		}
	}

	@Test
	void givenDeadBrowser_whenRender_thenNoSecondAttemptProlongsTheWait() {
		// given
		var dead = failure("Target page, context or browser has been closed");
		try (var sandbox = mockStatic(SandboxedHtmlRenderer.class)) {
			var drawn = drawing(sandbox, dead);

			// when / then
			assertThatThrownBy(() -> renderer.render("<p>Card</p>")).isSameAs(dead);
			sandbox.verify(drawn, times(1));
		}
	}

	private static MockedStatic.Verification drawing(MockedStatic<SandboxedHtmlRenderer> sandbox, GraphicRenderException first) {
		MockedStatic.Verification drawn = () -> SandboxedHtmlRenderer.screenshot(any(), anyInt(), anyInt(), anyBoolean(), any());
		Answer<Object> writes = call -> Files.write(call.<Path>getArgument(4), PNG);
		sandbox.when(drawn).thenThrow(first).thenAnswer(writes);
		return drawn;
	}

	private static GraphicRenderException failure(String cause) {
		return new GraphicRenderException("The browser could not draw the graphic. Try again.", new PlaywrightException(cause));
	}
}
