package org.ctc.domain.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.testsupport.TestAvif;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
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

	@ParameterizedTest
	@ValueSource(strings = {"screen.gif", "frame.gif", "photo.png", "photo.jpg", "photo.webp", "photo.avif"})
	void givenImageThatStatesTooManyPixels_whenStoring_thenRejectedAndNothingStored(String name) {
		// given
		byte[] data = switch (name) {
			case "screen.gif" -> TestImages.gif(60_000, 60_000, 1, 1);
			case "frame.gif" -> TestImages.gif(1, 1, 60_000, 60_000);
			case "photo.png" -> TestImages.png(60_000, 60_000);
			case "photo.jpg" -> TestImages.jpeg(60_000, 60_000);
			case "photo.webp" -> TestImages.webpExtended(60_000, 60_000);
			default -> TestImages.concat(TestImages.ftyp("avif"), TestImages.ispe(60_000, 60_000));
		};
		var file = new MockMultipartFile("file", name, null, data);

		// when / then
		assertThatThrownBy(() -> fileStorageService.storeImage("cars", UUID.randomUUID(), file))
				.isInstanceOf(BusinessRuleException.class).hasMessage(name + ": The image is larger than 40 megapixels; make it smaller");
		assertThatThrownBy(() -> fileStorageService.store(UUID.randomUUID(), file))
				.isInstanceOf(BusinessRuleException.class).hasMessage(name + ": The image is larger than 40 megapixels; make it smaller");
		assertThat(tempDir).isEmptyDirectory();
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
		var file = new MockMultipartFile("file", "test.png", "image/png", TestImages.png(64, 48));
		var raceId = UUID.randomUUID();

		// when
		String url = fileStorageService.store(raceId, file);

		// then
		assertTrue(url.startsWith("/uploads/races/" + raceId + "/"));
		assertTrue(url.endsWith("_test.png"));

		// Verify file exists on disk
		Path storedFile = tempDir.resolve(url.substring("/uploads/".length()));
		assertTrue(Files.exists(storedFile));
		assertThat(storedFile).hasBinaryContent(TestImages.png(64, 48));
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

	@ParameterizedTest
	@ValueSource(strings = {"<html></html>", "%PDF", " %PDF-1.7"})
	void givenOtherContentNamedAsPdf_whenStore_thenRejectedWithTheFileName(String content) {
		// given
		var file = new MockMultipartFile("file", "report.pdf", "application/pdf", content.getBytes());

		// when / then
		assertThatThrownBy(() -> fileStorageService.store(UUID.randomUUID(), file))
				.isInstanceOf(BusinessRuleException.class).hasMessage("report.pdf is not a PDF file");
		assertThat(tempDir).as("nothing is written").isEmptyDirectory();
	}

	@ParameterizedTest
	@CsvSource(nullValues = "none", value = {"none", "application/octet-stream", "text/html"})
	void givenPdfWithoutItsDeclaredType_whenStore_thenAccepted(String type) throws IOException {
		// given
		byte[] data = "%PDF-1.7".getBytes();
		var file = new MockMultipartFile("file", "report.PDF", type, data);

		// when
		String attachment = fileStorageService.store(UUID.randomUUID(), file);

		// then
		assertThat(fileStorageService.resolve(attachment)).hasBinaryContent(data);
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
		var file = new MockMultipartFile("file", "delete-me.png", "image/png", TestImages.png(64, 48));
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
		var file = new MockMultipartFile("file", "my file (1).png", "image/png", TestImages.png(64, 48));

		// when
		String url = fileStorageService.store(UUID.randomUUID(), file);

		// then
		// Spaces and parentheses should be replaced with underscores
		assertTrue(url.contains("my_file__1_.png"));
	}

	@Test
	void givenValidImageFile_whenStoreImage_thenFileStoredAndUrlReturned() throws IOException {
		// given
		var file = new MockMultipartFile("file", "logo.png", "image/png", TestImages.png(64, 48));
		var entityId = UUID.randomUUID();

		// when
		String url = fileStorageService.storeImage("season-teams", entityId, file);

		// then
		assertTrue(url.startsWith("/uploads/season-teams/" + entityId + "/"));
		assertTrue(url.endsWith("_logo.png"));

		Path storedFile = tempDir.resolve(url.substring("/uploads/".length()));
		assertTrue(Files.exists(storedFile));
		assertThat(storedFile).hasBinaryContent(TestImages.png(64, 48));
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
            var file = new MockMultipartFile("image", "test.png", "image/png", TestImages.png(64, 48));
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

	@ParameterizedTest
	@CsvSource(nullValues = "none", value = {"opaque.avif, image/avif", "alpha.avif, none", "opaque.avif, application/octet-stream",
			"opaque.webp, image/webp", "alpha.webp, none", "alpha.webp, application/octet-stream"})
	void givenModernImage_whenStoring_thenBytesAndExtensionStayWhateverTypeTheClientDeclares(String name, String type) throws IOException {
		// given
		byte[] data = TestImages.fixture(name);
		var file = new MockMultipartFile("file", name, type, data);

		// when
		String image = fileStorageService.storeImage("teams", UUID.randomUUID(), file);
		String attachment = fileStorageService.store(UUID.randomUUID(), file);

		// then
		assertThat(image).endsWith("_" + name);
		assertThat(fileStorageService.resolve(image)).as("logo").hasBinaryContent(data);
		assertThat(attachment).endsWith("_" + name);
		assertThat(fileStorageService.resolve(attachment)).as("race attachment").hasBinaryContent(data);
	}

	@Test
	void givenImageNamedAsAnotherFormat_whenStoring_thenRejectedWithTheFileName() {
		// given
		var png = new MockMultipartFile("file", "logo.avif", "image/avif", TestImages.png(64, 48));
		var avif = new MockMultipartFile("file", "logo.png", "image/png", TestImages.fixture("opaque.avif"));
		var asPdf = new MockMultipartFile("file", "logo.pdf", "application/pdf", TestImages.png(64, 48));

		// when / then
		assertRejectedEverywhere(png, "logo.avif is a PNG image; its file extension must be .png");
		assertRejectedEverywhere(avif, "logo.png is an AVIF image; its file extension must be .avif");
		assertThatThrownBy(() -> fileStorageService.store(UUID.randomUUID(), asPdf))
				.isInstanceOf(BusinessRuleException.class).hasMessage("logo.pdf is a PNG image; its file extension must be .png");
		assertThat(tempDir).as("nothing is written").isEmptyDirectory();
	}

	@Test
	void givenAvifWithALargerPictureThanItStates_whenStoring_thenRejected() {
		// given
		byte[] data = TestAvif.with(TestAvif.picture(64, 48, 16_000, 16_000)).build();
		var file = new MockMultipartFile("file", "logo.avif", "image/avif", data);

		// when / then
		assertRejectedEverywhere(file, "logo.avif: The AVIF image holds a picture of another size than it states");
		assertThat(tempDir).as("nothing is written").isEmptyDirectory();
	}

	@ParameterizedTest
	@ValueSource(strings = {"logo.webp", "logo.avif", "logo.png", "logo.jpg", "logo.gif"})
	void givenTextNamedAsImage_whenStoring_thenRejectedWithTheFileName(String name) {
		// given
		var file = new MockMultipartFile("file", name, "image/webp", "<html></html>".getBytes());

		// when / then
		assertRejectedEverywhere(file, name + " is not a PNG, JPEG, WebP, AVIF or GIF image");
		assertThat(tempDir).as("nothing is written").isEmptyDirectory();
	}

	@Test
	void givenPdfNamedAsImage_whenStoring_thenRejected() {
		// given
		var file = new MockMultipartFile("file", "logo.png", "application/pdf", "%PDF-1.7".getBytes());

		// when / then
		assertRejectedEverywhere(file, "logo.png is not a PNG, JPEG, WebP, AVIF or GIF image");
	}

	@Test
	void givenGifNamedAsAnotherFormat_whenStoring_thenRejectedAsGif() {
		// given
		byte[] data = "GIF89a....".getBytes();
		var asPng = new MockMultipartFile("file", "logo.png", "image/png", data);
		var asPdf = new MockMultipartFile("file", "x.pdf", "application/pdf", data);

		// when / then
		assertRejectedEverywhere(asPng, "logo.png is a GIF image; its file extension must be .gif");
		assertThatThrownBy(() -> fileStorageService.store(UUID.randomUUID(), asPdf))
				.isInstanceOf(BusinessRuleException.class).hasMessage("x.pdf is a GIF image; its file extension must be .gif");
		assertThat(tempDir).as("nothing is written").isEmptyDirectory();
	}

	@Test
	void givenGif_whenStoring_thenItIsStillAccepted() throws IOException {
		// given
		byte[] data = TestImages.gif(64, 48, 64, 48);
		var file = new MockMultipartFile("file", "logo.gif", "image/gif", data);

		// when
		String image = fileStorageService.storeImage("teams", UUID.randomUUID(), file);
		String attachment = fileStorageService.store(UUID.randomUUID(), file);

		// then
		assertThat(fileStorageService.resolve(image)).hasBinaryContent(data);
		assertThat(fileStorageService.resolve(attachment)).hasBinaryContent(data);
	}

	@Test
	void givenPdf_whenStoring_thenOnlyRaceAttachmentsAcceptIt() throws IOException {
		// given
		byte[] data = "%PDF-1.7".getBytes();
		var file = new MockMultipartFile("file", "report.pdf", "application/pdf", data);

		// when
		String attachment = fileStorageService.store(UUID.randomUUID(), file);

		// then
		assertThat(fileStorageService.resolve(attachment)).hasBinaryContent(data);
		assertThatThrownBy(() -> fileStorageService.storeImage("teams", UUID.randomUUID(), file))
				.isInstanceOf(BusinessRuleException.class).hasMessage("File extension not allowed. Allowed: PNG, JPG, WebP, AVIF, GIF");
	}

	private void assertRejectedEverywhere(MockMultipartFile file, String message) {
		assertThatThrownBy(() -> fileStorageService.storeImage("teams", UUID.randomUUID(), file))
				.as("image").isInstanceOf(BusinessRuleException.class).hasMessage(message);
		assertThatThrownBy(() -> fileStorageService.store(UUID.randomUUID(), file))
				.as("race attachment").isInstanceOf(BusinessRuleException.class).hasMessage(message);
	}
}
