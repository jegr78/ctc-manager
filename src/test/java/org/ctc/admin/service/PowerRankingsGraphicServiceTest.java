package org.ctc.admin.service;

import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class PowerRankingsGraphicServiceTest {

	@TempDir
	Path tempDir;
	private PowerRankingsGraphicService service;

	@BeforeEach
	void setUp() {
		service = new PowerRankingsGraphicService(null, tempDir.toString());
	}

	@Test
	void givenNoCustomTemplate_whenHasCustomTemplate_thenReturnsFalse() {
		// when / then
		assertThat(service.hasCustomTemplate()).isFalse();
	}

	@Test
	void givenNoCustomTemplate_whenSaveTemplate_thenCustomTemplateExists() throws IOException {
		// when
		service.saveTemplate("<html>custom</html>");

		// then
		assertThat(service.hasCustomTemplate()).isTrue();
		assertThat(service.loadTemplate()).isEqualTo("<html>custom</html>");
	}

	@Test
	void givenSavedCustomTemplate_whenResetTemplate_thenNoCustomTemplate() throws IOException {
		// given
		service.saveTemplate("<html>custom</html>");

		// when
		service.resetTemplate();

		// then
		assertThat(service.hasCustomTemplate()).isFalse();
	}

	@Test
	void whenLoadDefaultTemplate_thenReturnsNonEmptyHtml() throws IOException {
		// when
		String template = service.loadDefaultTemplate();

		// then
		assertThat(template).isNotEmpty();
		assertThat(template).contains("1920px");
		assertThat(template).contains("data.title");
	}

}
