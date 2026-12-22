package org.ctc.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.ctc.backup.service.BackupArchiveService;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "app.backup.max-archive-size=20MB")
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
class BackupUploadIT {

	@TempDir
	static Path staging;

	@DynamicPropertySource
	static void stagingDir(DynamicPropertyRegistry registry) {
		registry.add("app.backup.staging-dir", staging::toString);
	}

	@Autowired
	MockMvc mvc;

	@Autowired
	BackupArchiveService archives;

	@Test
	void givenExportedArchive_whenUploadedAsBody_thenThePreviewShowsIt() throws Exception {
		// given
		var zip = new ByteArrayOutputStream();
		archives.writeZip(zip, Instant.now());

		// when
		var id = mvc.perform(post("/admin/backup/import-upload").param("name", "league.zip")
						.contentType("application/zip").content(zip.toByteArray()))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

		// then
		mvc.perform(get("/admin/backup/import-preview/{id}", id))
				.andExpect(view().name("admin/backup-preview"))
				.andExpect(content().string(org.hamcrest.Matchers.containsString("league.zip")));
	}

	@Test
	void givenBodyAboveTheLimit_whenUploaded_thenItIsRejectedAndNothingStays() throws Exception {
		// given
		byte[] body = new byte[(int) archives.maxUploadBytes() + 1];
		System.arraycopy(new byte[] {'P', 'K', 3, 4}, 0, body, 0, 4);
		var before = staged();

		// when
		mvc.perform(post("/admin/backup/import-upload").param("name", "large.zip").contentType("application/zip").content(body))
				.andExpect(status().isUnprocessableContent())
				.andExpect(flash().attribute("errorMessage", org.hamcrest.Matchers.containsString("safety checks")));

		// then
		assertThat(staged()).as("staged files").isEqualTo(before);
	}

	@Test
	void givenAbandonedArchive_whenAnotherIsUploaded_thenOnlyTheOldOneIsRemoved() throws Exception {
		// given
		var old = Files.write(staging.resolve("upload-" + UUID.randomUUID() + ".zip"), new byte[4]);
		Files.setLastModifiedTime(old, java.nio.file.attribute.FileTime.from(Instant.now().minus(java.time.Duration.ofDays(2))));
		var recent = Files.write(staging.resolve("upload-" + UUID.randomUUID() + ".zip"), new byte[4]);

		// when
		mvc.perform(post("/admin/backup/import-upload").param("name", "next.zip").contentType("application/zip")
				.content(Arrays.copyOf(new byte[] {'P', 'K', 3, 4}, 100))).andExpect(status().isUnprocessableContent());

		// then
		assertThat(old).as("abandoned archive").doesNotExist();
		assertThat(recent).as("archive of an open import").exists();
	}

	@Test
	void givenBrokenArchive_whenUploaded_thenItIsRejectedAndNothingStays() throws Exception {
		// given
		var before = staged();

		// when
		mvc.perform(post("/admin/backup/import-upload").param("name", "broken.zip")
						.contentType("application/zip").content(Arrays.copyOf(new byte[] {'P', 'K', 3, 4}, 100)))
				.andExpect(status().isUnprocessableContent());

		// then
		assertThat(staged()).as("staged files").isEqualTo(before);
	}

	@Test
	void givenUnknownArchive_whenPreviewing_thenTheBackupPageShowsTheReason() throws Exception {
		// when / then
		mvc.perform(get("/admin/backup/import-preview/{id}", UUID.randomUUID()))
				.andExpect(redirectedUrl("/admin/backup")).andExpect(flash().attributeExists("errorMessage"));
	}

	private static List<String> staged() throws IOException {
		try (var files = Files.list(staging)) {
			return files.map(file -> file.getFileName().toString()).sorted().toList();
		}
	}
}
