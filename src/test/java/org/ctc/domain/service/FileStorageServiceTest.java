package org.ctc.domain.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.ctc.domain.exception.BusinessRuleException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.*;

class FileStorageServiceTest {

	@TempDir
	Path tempDir;

	private FileStorageService fileStorageService;

	@BeforeEach
	void setUp() {
		fileStorageService = new FileStorageService(org.ctc.TestHelper.enabledOutboundPolicy(), new org.ctc.integration.ImageDownloadClient(), tempDir.toString());
	}

	@Test
	void givenUploadUrl_whenResolve_thenPathInsideUploadDir() {
		// when
		Path resolved = fileStorageService.resolve("/uploads/music/a/song.mp3");

		// then
		assertEquals(tempDir.toAbsolutePath().normalize().resolve("music/a/song.mp3"), resolved);
	}

	@Test
	void givenTraversalUrl_whenResolve_thenRejected() {
		// when / then
		assertThrows(IllegalArgumentException.class, () -> fileStorageService.resolve("/uploads/../outside.mp3"));
		assertThrows(IllegalArgumentException.class, () -> fileStorageService.resolve("https://example.com/a.mp3"));
	}

	@Test
	void givenFolderOutsideOrUploadRoot_whenDeleteFolderAfterCommit_thenNothingIsDeleted() throws IOException {
		// given
		Path uploads = Files.createDirectories(tempDir.resolve("uploads"));
		Path kept = Files.createFile(uploads.resolve("kept.png"));
		Path outside = Files.createFile(Files.createDirectories(tempDir.resolve("outside")).resolve("kept.png"));
		var service = new FileStorageService(org.ctc.TestHelper.enabledOutboundPolicy(), new org.ctc.integration.ImageDownloadClient(), uploads.toString());

		// when
		service.deleteFolderAfterCommit("../outside");
		service.deleteFolderAfterCommit("");
		service.deleteFolderAfterCommit("races/..");

		// then
		assertThat(outside).as("a folder outside the uploads").exists();
		assertThat(kept).as("the upload directory itself").exists();
	}

	@Test
	void givenValidFile_whenStore_thenFileStoredAndUrlReturned() throws IOException {
		// given
		var file = new MockMultipartFile("file", "test.png", "image/png", new byte[]{1, 2, 3});
		var raceId = UUID.randomUUID();

		// when
		String url = fileStorageService.store(raceId, file);

		// then
		assertTrue(url.startsWith("/uploads/races/" + raceId + "/"));
		assertTrue(url.endsWith("_test.png"));

		// Verify file exists on disk
		Path storedFile = tempDir.resolve(url.substring("/uploads/".length()));
		assertTrue(Files.exists(storedFile));
		assertEquals(3, Files.size(storedFile));
	}

	@Test
	void givenEmptyFile_whenStore_thenThrowsException() {
		// given
		var file = new MockMultipartFile("file", "empty.png", "image/png", new byte[0]);

		// when / then
		assertThrows(BusinessRuleException.class,
				() -> fileStorageService.store(UUID.randomUUID(), file));
	}

	@Test
	void givenOversizedFile_whenStore_thenThrowsException() {
		// given
		byte[] bigContent = new byte[11 * 1024 * 1024]; // 11 MB
		var file = new MockMultipartFile("file", "big.png", "image/png", bigContent);

		// when / then
		var ex = assertThrows(BusinessRuleException.class,
				() -> fileStorageService.store(UUID.randomUUID(), file));
		assertTrue(ex.getMessage().contains("max 10 MB"));
	}

	@Test
	void givenDisallowedContentType_whenStore_thenThrowsException() {
		// given
		var file = new MockMultipartFile("file", "script.js", "application/javascript", new byte[]{1});

		// when / then
		var ex = assertThrows(BusinessRuleException.class,
				() -> fileStorageService.store(UUID.randomUUID(), file));
		assertTrue(ex.getMessage().contains("not allowed"));
	}

	@Test
	void givenDisallowedExtension_whenStore_thenThrowsException() {
		// given
		// Spoofed content type but wrong extension
		var file = new MockMultipartFile("file", "malicious.exe", "image/png", new byte[]{1});

		// when / then
		var ex = assertThrows(BusinessRuleException.class,
				() -> fileStorageService.store(UUID.randomUUID(), file));
		assertTrue(ex.getMessage().contains("extension not allowed"));
	}

	@Test
	void givenStoredFile_whenDelete_thenFileRemoved() throws IOException {
		// given
		var file = new MockMultipartFile("file", "delete-me.png", "image/png", new byte[]{1, 2});
		var raceId = UUID.randomUUID();
		String url = fileStorageService.store(raceId, file);

		Path storedFile = tempDir.resolve(url.substring("/uploads/".length()));
		assertTrue(Files.exists(storedFile));

		// when
		fileStorageService.delete(url);

		// then
		assertFalse(Files.exists(storedFile));
	}

	@Test
	void givenNonExistentPath_whenDelete_thenNoExceptionThrown() {
		// when / then
		assertDoesNotThrow(() -> fileStorageService.delete("/uploads/races/nonexistent/file.png"));
	}

	@Test
	void givenPathTraversalUrl_whenDelete_thenTraversalBlocked() throws IOException {
		// given
		// Create a file outside the upload dir
		Path outsideFile = tempDir.getParent().resolve("sensitive.txt");
		Files.writeString(outsideFile, "secret");

		// when
		fileStorageService.delete("/uploads/../sensitive.txt");

		// then
		// File should still exist — traversal was blocked
		assertTrue(Files.exists(outsideFile));
		Files.deleteIfExists(outsideFile);
	}

	@Test
	void givenFilenameWithSpecialChars_whenStore_thenFilenameIsSanitized() throws IOException {
		// given
		var file = new MockMultipartFile("file", "my file (1).png", "image/png", new byte[]{1});

		// when
		String url = fileStorageService.store(UUID.randomUUID(), file);

		// then
		// Spaces and parentheses should be replaced with underscores
		assertTrue(url.contains("my_file__1_.png"));
	}

	@Test
	void givenValidImageFile_whenStoreImage_thenFileStoredAndUrlReturned() throws IOException {
		// given
		var file = new MockMultipartFile("file", "logo.png", "image/png", new byte[]{1, 2, 3});
		var entityId = UUID.randomUUID();

		// when
		String url = fileStorageService.storeImage("season-teams", entityId, file);

		// then
		assertTrue(url.startsWith("/uploads/season-teams/" + entityId + "/"));
		assertTrue(url.endsWith("_logo.png"));

		Path storedFile = tempDir.resolve(url.substring("/uploads/".length()));
		assertTrue(Files.exists(storedFile));
		assertEquals(3, Files.size(storedFile));
	}

	@Test
	void givenNullFilename_whenStore_thenThrowsException() {
		// given
		var file = new MockMultipartFile("file", null, "image/png", new byte[]{1});

		// when / then
		assertThrows(BusinessRuleException.class,
				() -> fileStorageService.store(UUID.randomUUID(), file));
	}

	@Test
	void givenBlankFilename_whenStore_thenThrowsException() {
		// given
		var file = new MockMultipartFile("file", "   ", "image/png", new byte[]{1});

		// when / then
		var ex = assertThrows(BusinessRuleException.class,
				() -> fileStorageService.store(UUID.randomUUID(), file));
		assertTrue(ex.getMessage().contains("Filename is required"));
	}

	@Test
	void givenFilenameWithoutExtension_whenStore_thenThrowsException() {
		// given
		var file = new MockMultipartFile("file", "testfile", "image/png", new byte[]{1});

		// when / then
		var ex = assertThrows(BusinessRuleException.class,
				() -> fileStorageService.store(UUID.randomUUID(), file));
		assertTrue(ex.getMessage().contains("extension not allowed"));
	}

	@Test
	void givenFileUri_whenStoreFromUrl_thenRejectIt() throws IOException {
		// given
		Path sourceFile = tempDir.resolve("source-image.png");
		Files.write(sourceFile, new byte[]{10, 20, 30});
		var entityId = UUID.randomUUID();

		// when / then
		assertThatThrownBy(() -> fileStorageService.storeFromUrl("cars", entityId,
				sourceFile.toUri().toString(), "car-photo.png"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Only HTTPS URLs allowed");
	}

	@Test
	void givenHttpUrl_whenStoreFromUrl_thenThrowsIllegalArgument() {
		// when / then
		assertThatThrownBy(() -> fileStorageService.storeFromUrl("cars", UUID.randomUUID(),
				"http://example.com/image.png", "image.png"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Only HTTPS URLs allowed");
	}

	@Test
	void givenNullUrl_whenStoreFromUrl_thenThrowsIllegalArgument() {
		// when / then
		assertThatThrownBy(() -> fileStorageService.storeFromUrl("cars", UUID.randomUUID(),
				null, "image.png"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Only HTTPS URLs allowed");
	}

	@Test
	void givenFtpUrl_whenStoreFromUrl_thenThrowsIllegalArgument() {
		// when / then
		assertThatThrownBy(() -> fileStorageService.storeFromUrl("cars", UUID.randomUUID(),
				"ftp://example.com/file.png", "file.png"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Only HTTPS URLs allowed");
	}

	@Test
	void givenEmptyUrl_whenStoreFromUrl_thenThrowsIllegalArgument() {
		// when / then
		assertThatThrownBy(() -> fileStorageService.storeFromUrl("cars", UUID.randomUUID(),
				"", "image.png"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Only HTTPS URLs allowed");
	}


	@Test
	void givenLocalhostUrl_whenStoreFromUrl_thenThrowsIllegalArgument() {
		// when / then
		assertThatThrownBy(() -> fileStorageService.storeFromUrl("cars", UUID.randomUUID(),
				"https://localhost/image.png", "image.png"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("URL host not allowed");
	}

	@Test
	void givenLoopbackIpUrl_whenStoreFromUrl_thenThrowsIllegalArgument() {
		// when / then
		assertThatThrownBy(() -> fileStorageService.storeFromUrl("cars", UUID.randomUUID(),
				"https://127.0.0.1/image.png", "image.png"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("URL host not allowed");
	}

	@Test
	void givenPrivateIp10_whenStoreFromUrl_thenThrowsIllegalArgument() {
		// when / then
		assertThatThrownBy(() -> fileStorageService.storeFromUrl("cars", UUID.randomUUID(),
				"https://10.0.0.1/image.png", "image.png"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("URL host not allowed");
	}

	@Test
	void givenPrivateIp172_whenStoreFromUrl_thenThrowsIllegalArgument() {
		// when / then
		assertThatThrownBy(() -> fileStorageService.storeFromUrl("cars", UUID.randomUUID(),
				"https://172.16.0.1/image.png", "image.png"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("URL host not allowed");
	}

	@Test
	void givenPrivateIp192_whenStoreFromUrl_thenThrowsIllegalArgument() {
		// when / then
		assertThatThrownBy(() -> fileStorageService.storeFromUrl("cars", UUID.randomUUID(),
				"https://192.168.1.1/image.png", "image.png"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("URL host not allowed");
	}

	@Test
	void givenLinkLocalUrl_whenStoreFromUrl_thenThrowsIllegalArgument() {
		// when / then
		assertThatThrownBy(() -> fileStorageService.storeFromUrl("cars", UUID.randomUUID(),
				"https://169.254.169.254/latest/meta-data/", "metadata.png"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("URL host not allowed");
	}

	@Test
	void givenIpv6LoopbackUrl_whenStoreFromUrl_thenThrowsIllegalArgument() {
		// when / then
		assertThatThrownBy(() -> fileStorageService.storeFromUrl("cars", UUID.randomUUID(),
				"https://[::1]/image.png", "image.png"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("URL host not allowed");
	}

	@Test
	void givenHostOutsideTheAllowlist_whenStoreFromUrl_thenRejectBeforeAnyRequest() {
		// when / then
		assertThatThrownBy(() -> fileStorageService.storeFromUrl("cars", UUID.randomUUID(),
				"https://example.com/image.png", "image.png"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("URL host not allowed: example.com");
	}

	@Test
	void givenDownloadedPng_whenStoreFromUrl_thenWriteItBelowTheEntityAndCheckThePngType() throws IOException {
		// given
		var client = org.mockito.Mockito.mock(org.ctc.integration.ImageDownloadClient.class);
		var service = new FileStorageService(org.ctc.TestHelper.enabledOutboundPolicy(), client, tempDir.toString());
		byte[] png = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 1};
		org.mockito.Mockito.when(client.download("https://www.gran-turismo.com/a.png", org.ctc.domain.service.ImageContent.Format.PNG)).thenReturn(png);
		var entity = UUID.randomUUID();
		// when
		String url = service.storeFromUrl("cars", entity, "https://www.gran-turismo.com/a.png", "car1.png");
		// then
		assertThat(url).startsWith("/uploads/cars/" + entity + "/").endsWith("_car1.png");
		assertThat(java.nio.file.Files.readAllBytes(tempDir.resolve(url.substring("/uploads/".length())))).isEqualTo(png);
	}

	@Test
	void givenStoredBytes_whenComparingContent_thenMatchOnlyTheSameBytesInsideTheUploadDir() throws IOException {
		// given
		String url = fileStorageService.storeBytes("car-images", UUID.randomUUID(), "gt7_2_01.jpg", new byte[] {1, 2, 3});
		// when / then
		assertThat(url).endsWith("_gt7_2_01.jpg");
		assertThat(fileStorageService.hasContent(url, new byte[] {1, 2, 3})).isTrue();
		assertThat(fileStorageService.hasContent(url, new byte[] {1, 2})).isFalse();
		assertThat(fileStorageService.hasContent("/uploads/car-images/missing.jpg", new byte[] {1})).isFalse();
		assertThat(fileStorageService.hasContent("/uploads/../outside.jpg", new byte[] {1})).isFalse();
	}

	@Test
	void givenPathTraversalFilename_whenStore_thenThrowsBusinessRule() {
		// given
		var file = new MockMultipartFile("file", "../../../etc/passwd.png", "image/png", new byte[]{1});

		// when / then
		assertThatThrownBy(() -> fileStorageService.store(UUID.randomUUID(), file))
				.isInstanceOf(BusinessRuleException.class)
				.hasMessageContaining("Path traversal detected");
	}

	@Test
	void givenPathTraversalFilename_whenStoreImage_thenThrowsBusinessRule() {
		// given
		var file = new MockMultipartFile("file", "../../../etc/passwd.png", "image/png", new byte[]{1});

		// when / then
		assertThatThrownBy(() -> fileStorageService.storeImage("cars", UUID.randomUUID(), file))
				.isInstanceOf(BusinessRuleException.class)
				.hasMessageContaining("Path traversal detected");
	}

	@Test
	void givenAbsolutePathFilename_whenStore_thenThrowsBusinessRule() {
		// given
		var file = new MockMultipartFile("file", "/etc/passwd.png", "image/png", new byte[]{1});

		// when / then
		assertThatThrownBy(() -> fileStorageService.store(UUID.randomUUID(), file))
				.isInstanceOf(BusinessRuleException.class)
				.hasMessageContaining("Path traversal detected");
	}

	@Test
	void givenPathTraversalSubDir_whenStoreFromUrl_thenThrowsIllegalArgument() {
		// when / then
		assertThatThrownBy(() -> fileStorageService.storeFromUrl("../escape", UUID.randomUUID(),
				"https://example.com/image.png", "image.png"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Path traversal detected");
	}
    @Test
    void givenUnknownTransactionOutcome_whenCompletingAnImageUpload_thenRetainTheNewFile() throws IOException {
        // given
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            var file = new MockMultipartFile("image", "test.png", "image/png", new byte[]{1, 2, 3});
            String url = fileStorageService.storeImage("cars", UUID.randomUUID(), file);
            // when
            for (var synchronization : org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()) {
                synchronization.afterCompletion(org.springframework.transaction.support.TransactionSynchronization.STATUS_UNKNOWN);
            }
            // then
            assertTrue(Files.exists(tempDir.resolve(url.substring("/uploads/".length()))));
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
    }

}
