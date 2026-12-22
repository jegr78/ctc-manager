package org.ctc.backup;

import java.io.OutputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.ctc.backup.dto.BackupImportPreview;
import org.ctc.backup.dto.BackupImportResult;
import org.ctc.backup.exception.BackupArchiveException;
import org.ctc.backup.exception.BackupArchiveException.Reason;
import org.ctc.backup.exception.BackupImportException;
import org.ctc.backup.exception.UploadsPreflightFailedException;
import org.ctc.backup.exception.UploadsRestoreException;
import org.ctc.backup.exception.UploadsSwapPreflightException;
import org.ctc.backup.service.BackupArchiveService;
import org.ctc.backup.service.BackupImportCoordinator;
import org.ctc.backup.service.BackupImportService;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * MockMvc unit tests for {@link BackupController}.
 * Boots the {@code dev} profile (no security filters via {@code OpenSecurityConfig})
 * with the archive and import services mocked out via {@link MockitoBean}.
 */
@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("dev")
class BackupControllerTest {

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private BackupArchiveService backupArchiveService;

	@MockitoBean
	private BackupImportService backupImportService;

	@MockitoBean
	private BackupImportCoordinator backupImportCoordinator;

	@Test
	void givenAuthenticatedUser_whenGetBackup_thenViewIsAdminBackupAndModelHasTitle() throws Exception {
		// when / then
		mockMvc.perform(get("/admin/backup"))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/backup"))
				.andExpect(model().attribute("title", "Backup"));
	}

	@Test
	void givenAuthenticatedUser_whenPostExport_thenResponseHasContentDispositionMatchingIsoFilename() throws Exception {
		MvcResult result = requestExport();
		mockMvc.perform(MockMvcRequestBuilders.asyncDispatch(result))
				.andExpect(status().isOk())
				.andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
						Matchers.matchesPattern("attachment; filename=\"?ctc-backup-\\d{8}T\\d{6}Z\\.zip\"?")))
				.andExpect(content().contentType(MediaType.APPLICATION_OCTET_STREAM_VALUE));
	}

	@Test
	void givenArchiveServiceWired_whenPostExport_thenWriteZipIsInvoked() throws Exception {
		MvcResult result = requestExport();
		mockMvc.perform(MockMvcRequestBuilders.asyncDispatch(result))
				.andExpect(status().isOk());

		// then
		verify(backupArchiveService).writeZip(any(OutputStream.class), any(Instant.class));
	}

	@Test
	void givenUploadsAboveTheLimit_whenPostExport_thenNoDownloadStartsAndTheReasonIsShown() throws Exception {
		// given
		doThrow(new BackupArchiveException(BackupArchiveException.Reason.TOTAL_TOO_LARGE, "the stored files are too large"))
				.when(backupArchiveService).requireImportableUploads();

		// when / then
		mockMvc.perform(post("/admin/backup/export"))
				.andExpect(redirectedUrl("/admin/backup"))
				.andExpect(flash().attribute("errorMessage", Matchers.containsString("the stored files are too large")));
		verify(backupArchiveService, never()).writeZip(any(OutputStream.class), any(Instant.class));
	}

	private MvcResult requestExport() throws Exception {
		CountDownLatch initialDispatchCompleted = new CountDownLatch(1);
		// MockMvc headers must not be committed by the streaming thread during the initial dispatch.
		doAnswer(invocation -> {
			if (!initialDispatchCompleted.await(5, TimeUnit.SECONDS)) {
				throw new IllegalStateException("Initial export dispatch did not complete");
			}
			return null;
		}).when(backupArchiveService).writeZip(any(OutputStream.class), any(Instant.class));
		try {
			return mockMvc.perform(post("/admin/backup/export"))
					.andExpect(request().asyncStarted())
					.andReturn();
		} finally {
			initialDispatchCompleted.countDown();
		}
	}

	@Test
	void givenValidConfirmForm_whenExecutePost_thenServiceExecuteCalledAndSuccessFlashRendered() throws Exception {
		// given — service returns a stubbed result (17042 rows across 24 tables)
		UUID stagingId = UUID.randomUUID();
		UUID auditUuid = UUID.randomUUID();
		BackupImportResult stubbed = new BackupImportResult(auditUuid, 17042L, 24);
		when(backupImportCoordinator.execute(stagingId)).thenReturn(stubbed);

		// when / then
		mockMvc.perform(post("/admin/backup/import-execute")
						.param("stagingId", stagingId.toString())
						.param("acknowledged", "true"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/backup"))
				.andExpect(flash().attribute("successMessage",
						"Import completed. 17042 rows restored across 24 tables."));

		verify(backupImportService).reparse(stagingId);
		verify(backupImportCoordinator).execute(stagingId);
	}

	@Test
	void givenServiceThrowsBackupImportException_whenExecutePost_thenFailureFlashWithAuditUuid() throws Exception {
		// given — service.execute() throws BackupImportException carrying a fixed audit UUID
		UUID stagingId = UUID.randomUUID();
		UUID specificAuditUuid = UUID.fromString("11111111-2222-3333-4444-555555555555");
		when(backupImportCoordinator.execute(stagingId))
				.thenThrow(new BackupImportException(specificAuditUuid, new RuntimeException("simulated")));

		// when / then — failure flash is rendered verbatim with the audit UUID
		String expected = String.format(
				"Import failed and was rolled back — see logs. Audit-id: %s.", specificAuditUuid);
		mockMvc.perform(post("/admin/backup/import-execute")
						.param("stagingId", stagingId.toString())
						.param("acknowledged", "true"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/backup"))
				.andExpect(flash().attribute("errorMessage", expected));

		verify(backupImportCoordinator).execute(stagingId);
	}

	@Test
	void givenUploadsNotReplacedAfterCommit_whenExecutePost_thenIncompleteFlashNamesTheRecoveryArchive() throws Exception {
		// given
		UUID stagingId = UUID.randomUUID();
		UUID auditUuid = UUID.fromString("22222222-3333-4444-5555-666666666666");
		Path recoveryDir = Path.of("/app/data/import-backups/2026-09-30T08-00-00Z");
		when(backupImportCoordinator.execute(stagingId))
				.thenThrow(new UploadsRestoreException(auditUuid, recoveryDir, "moving the current uploads aside failed"));

		// when / then
		mockMvc.perform(post("/admin/backup/import-execute")
						.param("stagingId", stagingId.toString())
						.param("acknowledged", "true"))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attributeCount(1))
				.andExpect(flash().attribute("errorMessage",
						"Import incomplete — the database was restored, but the uploads were not replaced: "
								+ "moving the current uploads aside failed. Database and uploads no longer match. "
								+ "To return to the state before the import, import "
								+ recoveryDir.resolve("auto-backup-before-import.zip") + ". Audit-id: " + auditUuid + "."));
	}

	@Test
	void givenUploadsPreflightRejects_whenExecutePost_thenAbortFlashSaysNoDatabaseChanges() throws Exception {
		// given
		UUID stagingId = UUID.randomUUID();
		UUID auditUuid = UUID.fromString("33333333-4444-5555-6666-777777777777");
		when(backupImportCoordinator.execute(stagingId)).thenThrow(new UploadsPreflightFailedException(auditUuid, true,
				new UploadsSwapPreflightException("/app/uploads is a mount point")));

		// when / then
		mockMvc.perform(post("/admin/backup/import-execute")
						.param("stagingId", stagingId.toString())
						.param("acknowledged", "true"))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attribute("errorMessage",
						"Import aborted — the uploads directory cannot be replaced: /app/uploads is a mount point. "
								+ "No database changes. Audit-id: " + auditUuid + "."));
	}

	@Test
	void givenDataMismatch_whenPreviewPost_thenFlashNamesTheMismatchedTables() throws Exception {
		// given
		String message = "Backup data does not match its manifest: cars: data file missing";
		when(backupImportService.stage(any())).thenThrow(new BackupArchiveException(Reason.DATA_MISMATCH, message));

		// when / then
		mockMvc.perform(MockMvcRequestBuilders.multipart("/admin/backup/import-preview")
						.file(new MockMultipartFile("file", "stripped.zip", "application/zip", new byte[]{1})))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/backup"))
				.andExpect(flash().attribute("errorMessage", message));
	}

	@Test
	void givenArchiveOfAnOlderSchema_whenPreviewed_thenItIsSupportedInsteadOfMatching() throws Exception {
		// given
		UUID stagingId = UUID.randomUUID();
		when(backupImportService.stage(any())).thenReturn(new BackupImportPreview(
				stagingId, "older.zip", 1024L, 5, 30, false, List.of(), 0, 0L));

		// when / then
		mockMvc.perform(MockMvcRequestBuilders.multipart("/admin/backup/import-preview")
						.file(new MockMultipartFile("file", "older.zip", "application/zip", new byte[]{1})))
				.andExpect(status().isOk())
				.andExpect(content().string(Matchers.matchesPattern(
						"(?s).*Schema version <span>5</span> is supported for import into the current schema\\..*")))
				.andExpect(content().string(Matchers.not(Matchers.containsString("matches."))));
	}

	@Test
	void givenInvalidConfirmForm_whenExecutePost_thenServiceNotCalledAndBindingErrorFlashed() throws Exception {
		// given — acknowledged is false; the @AssertTrue validator must reject.
		// The controller re-renders admin/backup-confirm.html (which expects a preview),
		// so stub reparse(...) to return a minimal but well-formed BackupImportPreview.
		UUID stagingId = UUID.randomUUID();
		BackupImportPreview stubPreview = new BackupImportPreview(
				stagingId,
				"unit-test.zip",
				1024L,
				1,
				1,
				true,
				List.of(),
				0,
				0L);
		when(backupImportService.reparse(stagingId)).thenReturn(stubPreview);

		// when — submit with acknowledged=false (binding error on @AssertTrue)
		mockMvc.perform(post("/admin/backup/import-execute")
						.param("stagingId", stagingId.toString())
						.param("acknowledged", "false"))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/backup-confirm"));

		// then — execute MUST NEVER be invoked when binding fails
		verify(backupImportCoordinator, never()).execute(any(UUID.class));
		verify(backupImportService, times(1)).reparse(stagingId);
	}
}
