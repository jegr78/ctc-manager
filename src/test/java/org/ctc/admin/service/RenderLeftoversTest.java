package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RenderLeftoversTest {

	@TempDir
	private Path uploads;

	@Test
	void givenFilesOfAKilledRender_whenStarted_thenOnlyOldFilesOfTheRendererGo() throws IOException {
		// given
		var hours = Duration.ofHours(2);
		var leftover = file("races/" + UUID.randomUUID() + "/.results.png-" + UUID.randomUUID() + ".tmp", hours);
		var fresh = file("races/" + UUID.randomUUID() + "/.lineup.png-" + UUID.randomUUID() + ".tmp", Duration.ZERO);
		var graphic = file("races/" + UUID.randomUUID() + "/results.png", hours);
		var attachment = file("races/" + UUID.randomUUID() + "/notes.png-" + UUID.randomUUID() + ".tmp", hours);
		var foreign = file("races/" + UUID.randomUUID() + "/.results.tmp", hours);
		var elsewhere = file("logos/.logo.png-" + UUID.randomUUID() + ".tmp", hours);

		// when
		new RenderLeftovers(uploads.toString()).remove();

		// then
		assertThat(leftover).doesNotExist();
		assertThat(fresh).exists();
		assertThat(graphic).exists();
		assertThat(attachment).exists();
		assertThat(foreign).exists();
		assertThat(elsewhere).exists();
	}

	@Test
	void givenNoRaceFolder_whenStarted_thenTheStartGoesOn() {
		assertThatCode(() -> new RenderLeftovers(uploads.toString()).remove()).doesNotThrowAnyException();
	}

	private Path file(String name, Duration age) throws IOException {
		Path file = uploads.resolve(name);
		Files.createDirectories(file.getParent());
		Files.writeString(file, "content");
		return Files.setLastModifiedTime(file, FileTime.from(Instant.now().minus(age)));
	}
}
