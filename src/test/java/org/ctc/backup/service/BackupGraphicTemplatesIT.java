package org.ctc.backup.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.ctc.admin.service.TemplateManageable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:ctc_template_backup;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
@ActiveProfiles("dev")
@Tag("integration")
class BackupGraphicTemplatesIT {

	@TempDir
	static Path root;

	@DynamicPropertySource
	static void directories(DynamicPropertyRegistry registry) {
		registry.add("app.upload-dir", () -> root.resolve("uploads").toString());
		registry.add("app.backup.staging-dir", () -> root.resolve("staging").toString());
		registry.add("app.backup.import-backups-dir", () -> root.resolve("import-backups").toString());
	}

	@Autowired
	BackupArchiveService archives;

	@Autowired
	BackupImportService imports;

	@Autowired
	BackupExportService exports;

	@Autowired
	List<TemplateManageable> templates;

	@AfterEach
	void resetTemplates() throws IOException {
		for (var template : templates) {
			template.resetTemplate();
		}
	}

	@Test
	void givenACustomTemplateOfEveryType_whenListingTheUploads_thenEachIsPartOfTheBackup() throws IOException {
		// given
		for (var template : templates) {
			template.saveTemplate("<html>custom</html>");
		}

		// when
		var uploads = exports.enumerateReferencedUploads();

		// then
		assertThat(templates).as("template types").hasSizeGreaterThanOrEqualTo(17);
		assertThat(uploads).extracting(UploadEntry::relativePath).as("exported files")
				.containsAll(templates.stream().map(TemplateManageable::customTemplateFile).toList());
	}

	@Test
	void givenCustomTemplate_whenItsBackupIsImportedAfterAReset_thenTheTemplateIsBack() throws Exception {
		// given
		var template = templates.getFirst();
		template.saveTemplate("<html>before the backup</html>");
		var zip = new ByteArrayOutputStream();
		archives.writeZip(zip, Instant.now());
		template.resetTemplate();

		// when
		imports.execute(imports.receive(new ByteArrayInputStream(zip.toByteArray()), "templates.zip"));

		// then
		assertThat(root.resolve("uploads").resolve(template.customTemplateFile())).as("restored template")
				.hasContent("<html>before the backup</html>");
	}

	@Test
	void givenOnlyDefaultTemplates_whenListingTheUploads_thenNoTemplateIsListed() {
		// when
		var uploads = exports.enumerateReferencedUploads();

		// then
		assertThat(uploads).extracting(UploadEntry::relativePath).as("exported files")
				.doesNotContainAnyElementsOf(templates.stream().map(TemplateManageable::customTemplateFile).toList());
	}
}
