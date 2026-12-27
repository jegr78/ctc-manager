package org.ctc.domain.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.AttachmentType;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceAttachment;
import org.ctc.domain.repository.RaceAttachmentRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RaceAttachmentServiceTest {
    @Mock private org.ctc.domain.service.ScoreWriteLockService scoreLocks;

    @Mock private RaceRepository raceRepository;
    @Mock private RaceAttachmentRepository raceAttachmentRepository;
    @Mock private FileStorageService fileStorageService;

    @InjectMocks
    private RaceAttachmentService service;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "uploadDir", "uploads");
    }


    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"upload","link"})
    void givenIdentityLockFailure_whenRecordingEvidence_thenDoNotStoreOrAttachIt(String kind) {
        var raceId=UUID.randomUUID();
        doThrow(new org.ctc.domain.exception.BusinessRuleException("Test identity changed")).when(scoreLocks).lockRace(raceId);
        if(kind.equals("upload")) {
            var file=new org.springframework.mock.web.MockMultipartFile("file","Test.png","image/png",new byte[]{1});
            assertThatThrownBy(() -> service.uploadAttachment(raceId,file)).isInstanceOf(org.ctc.domain.exception.BusinessRuleException.class).hasMessageContaining("identity changed");
        } else assertThatThrownBy(() -> service.addLink(raceId,"Test proof","https://example.invalid/proof"))
                .isInstanceOf(org.ctc.domain.exception.BusinessRuleException.class).hasMessageContaining("identity changed");
        verifyNoInteractions(raceRepository,raceAttachmentRepository,fileStorageService);
    }

    @Test
    void givenValidUrl_whenAddLink_thenAttachmentSaved() {
        // given
        var raceId = UUID.randomUUID();
        var race = new Race();
        race.setId(raceId);

        when(raceRepository.findById(raceId)).thenReturn(Optional.of(race));

        // when
        var name = service.addLink(raceId, "Replay", "https://youtube.com/watch?v=123");

        // then
        assertThat(name).isEqualTo("Replay");
        verify(raceAttachmentRepository).save(any(RaceAttachment.class));
    }

    @Test
    void givenInvalidUrl_whenAddLink_thenThrowsException() {
        // when / then
        assertThatThrownBy(() -> service.addLink(UUID.randomUUID(), "Bad", "ftp://invalid"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("http");
    }


    @Test
    void givenFileAttachment_whenDeleteAttachment_thenDeletesFileAndRecord() {
        // given
        var attachmentId = UUID.randomUUID();
        var raceId = UUID.randomUUID();
        var race = new Race();
        race.setId(raceId);

        var attachment = new RaceAttachment(race, AttachmentType.FILE, "screenshot.png", "/uploads/test.png");
        attachment.setId(attachmentId);

        when(raceAttachmentRepository.findRaceId(attachmentId)).thenReturn(Optional.of(raceId));
        when(raceAttachmentRepository.findById(attachmentId)).thenReturn(Optional.of(attachment));

        // when
        var result = service.deleteAttachment(attachmentId);

        // then
        assertThat(result).isEqualTo(raceId);
        verify(fileStorageService).deleteAfterCommit("/uploads/test.png");
        verify(raceAttachmentRepository).delete(attachment);
    }

    @Test
    void givenAttachmentDeletedWhileWaitingForTheLock_whenDeleteAttachment_thenNothingElseIsDeleted() {
        // given
        var attachmentId = UUID.randomUUID();
        var raceId = UUID.randomUUID();
        when(raceAttachmentRepository.findRaceId(attachmentId)).thenReturn(Optional.of(raceId));
        when(raceAttachmentRepository.findById(attachmentId)).thenReturn(Optional.empty());

        // when / then
        assertThatThrownBy(() -> service.deleteAttachment(attachmentId)).isInstanceOf(NoSuchElementException.class);
        var order = inOrder(raceAttachmentRepository, scoreLocks);
        order.verify(raceAttachmentRepository).findRaceId(attachmentId);
        order.verify(scoreLocks).lockRace(raceId);
        order.verify(raceAttachmentRepository).findById(attachmentId);
        verify(raceAttachmentRepository, never()).delete(any());
        verify(fileStorageService, never()).deleteAfterCommit(any());
    }

    @Test
    void givenLinkAttachment_whenDeleteAttachment_thenDoesNotDeleteFile() {
        // given
        var attachmentId = UUID.randomUUID();
        var raceId = UUID.randomUUID();
        var race = new Race();
        race.setId(raceId);

        var attachment = new RaceAttachment(race, AttachmentType.LINK, "Replay", "https://youtube.com");
        attachment.setId(attachmentId);

        when(raceAttachmentRepository.findRaceId(attachmentId)).thenReturn(Optional.of(raceId));
        when(raceAttachmentRepository.findById(attachmentId)).thenReturn(Optional.of(attachment));

        // when
        service.deleteAttachment(attachmentId);

        // then
        verify(fileStorageService, never()).deleteAfterCommit(any());
        verify(raceAttachmentRepository).delete(attachment);
    }


    @Test
    void givenFile_whenUploadAttachment_thenStoresFileAndCreatesAttachment() throws Exception {
        // given
        var raceId = UUID.randomUUID();
        var race = new Race();
        race.setId(raceId);

        var file = mock(org.springframework.web.multipart.MultipartFile.class);
        when(file.getOriginalFilename()).thenReturn("screenshot.png");

        when(raceRepository.findById(raceId)).thenReturn(Optional.of(race));
        when(fileStorageService.store(eq(raceId), any())).thenReturn("/uploads/races/" + raceId + "/screenshot.png");

        // when
        var name = service.uploadAttachment(raceId, file);

        // then
        assertThat(name).isEqualTo("screenshot.png");
        verify(fileStorageService).store(eq(raceId), any());
        verify(raceAttachmentRepository).save(argThat(att ->
                "screenshot.png".equals(att.getName()) && att.getType() == AttachmentType.FILE));
    }

    @Test
    void givenNullFilename_whenUploadAttachment_thenThrowsIllegalArgument() {
        // given
        var raceId = UUID.randomUUID();
        var file = mock(org.springframework.web.multipart.MultipartFile.class);
        when(file.getOriginalFilename()).thenReturn(null);

        // when / then
        assertThatThrownBy(() -> service.uploadAttachment(raceId, file))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Filename");
    }

    @Test
    void givenBlankFilename_whenUploadAttachment_thenThrowsIllegalArgument() {
        // given
        var raceId = UUID.randomUUID();
        var file = mock(org.springframework.web.multipart.MultipartFile.class);
        when(file.getOriginalFilename()).thenReturn("   ");

        // when / then
        assertThatThrownBy(() -> service.uploadAttachment(raceId, file))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Filename");
    }


    @Test
    void givenLinkAttachment_whenDownloadAttachment_thenReturnsBadRequest() {
        // given
        var attachmentId = UUID.randomUUID();
        var race = new Race();
        race.setId(UUID.randomUUID());
        var attachment = new RaceAttachment(race, AttachmentType.LINK, "Replay", "https://youtube.com");
        attachment.setId(attachmentId);

        when(raceAttachmentRepository.findById(attachmentId)).thenReturn(Optional.of(attachment));

        // when
        var response = service.downloadAttachment(attachmentId);

        // then
        assertThat(response.getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void givenUnexpectedUrlFormat_whenDownloadAttachment_thenReturnsBadRequest() {
        // given
        var attachmentId = UUID.randomUUID();
        var race = new Race();
        race.setId(UUID.randomUUID());
        var attachment = new RaceAttachment(race, AttachmentType.FILE, "report.pdf", "data/races/1/report.pdf");
        attachment.setId(attachmentId);
        when(raceAttachmentRepository.findById(attachmentId)).thenReturn(Optional.of(attachment));

        // when
        var response = service.downloadAttachment(attachmentId);

        // then
        assertThat(response.getStatusCode().value()).isEqualTo(400);
    }


    @Test
    void givenPathTraversalUrl_whenDownloadAttachment_thenReturnsBadRequest() {
        // given
        var attachmentId = UUID.randomUUID();
        var race = new Race();
        race.setId(UUID.randomUUID());
        var attachment = new RaceAttachment(race, AttachmentType.FILE, "evil", "/uploads/../../etc/passwd");
        attachment.setId(attachmentId);
        when(raceAttachmentRepository.findById(attachmentId)).thenReturn(Optional.of(attachment));

        // when
        var response = service.downloadAttachment(attachmentId);

        // then
        assertThat(response.getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void givenNullProbeContentType_whenDownloadAttachment_thenUsesOctetStream(@TempDir Path tempDir) throws Exception {
        // given
        ReflectionTestUtils.setField(service, "uploadDir", tempDir.toString());
        Path racesDir = tempDir.resolve("races").resolve("test-race");
        Files.createDirectories(racesDir);
        Path testFile = racesDir.resolve("file.xyz");
        Files.writeString(testFile, "content");

        var attachmentId = UUID.randomUUID();
        var race = new Race();
        race.setId(UUID.randomUUID());
        var attachment = new RaceAttachment(race, AttachmentType.FILE, "report", "/uploads/races/test-race/file.xyz");
        attachment.setId(attachmentId);
        when(raceAttachmentRepository.findById(attachmentId)).thenReturn(Optional.of(attachment));

        try (MockedStatic<Files> mockedFiles = mockStatic(Files.class, CALLS_REAL_METHODS)) {
            mockedFiles.when(() -> Files.probeContentType(any(Path.class))).thenReturn(null);

            // when
            var response = service.downloadAttachment(attachmentId);

            // then
            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_OCTET_STREAM);
        }
    }

    @ParameterizedTest
    @CsvSource({"opaque.avif, image/avif", "opaque.webp, image/webp"})
    void givenSystemThatKnowsNoType_whenDownloadingImage_thenTheContentNamesIt(String name, String expected, @TempDir Path tempDir)
            throws Exception {
        // given
        ReflectionTestUtils.setField(service, "uploadDir", tempDir.toString());
        Files.write(Files.createDirectories(tempDir.resolve("races")).resolve(name), TestImages.fixture(name));
        var attachmentId = UUID.randomUUID();
        when(raceAttachmentRepository.findById(attachmentId)).thenReturn(
                Optional.of(new RaceAttachment(new Race(), AttachmentType.FILE, name, "/uploads/races/" + name)));

        try (MockedStatic<Files> mockedFiles = mockStatic(Files.class, CALLS_REAL_METHODS)) {
            mockedFiles.when(() -> Files.probeContentType(any(Path.class))).thenReturn(null);

            // when
            var response = service.downloadAttachment(attachmentId);

            // then
            assertThat(response.getHeaders().getContentType()).hasToString(expected);
        }
    }

    @ParameterizedTest
    @CsvSource({"MD 1-TCR-KCR-Settings, settings.png, MD 1-TCR-KCR-Settings.png", "Report.PDF, report.pdf, Report.PDF",
            "MD 1.5, lineup.png, MD 1.5.png", "notes, notes, notes"})
    void givenAttachmentName_whenDownloadAttachment_thenTheFileKeepsItsExtension(String name, String stored, String expected,
                                                                                 @TempDir Path tempDir) throws Exception {
        // given
        ReflectionTestUtils.setField(service, "uploadDir", tempDir.toString());
        Files.writeString(Files.createDirectories(tempDir.resolve("races")).resolve(stored), "content");
        var attachmentId = UUID.randomUUID();
        when(raceAttachmentRepository.findById(attachmentId)).thenReturn(
                Optional.of(new RaceAttachment(new Race(), AttachmentType.FILE, name, "/uploads/races/" + stored)));

        // when
        var response = service.downloadAttachment(attachmentId);

        // then
        assertThat(response.getHeaders().getContentDisposition().getFilename()).isEqualTo(expected);
    }

    @Test
    void givenFilenameWithInjectionChars_whenDownloadAttachment_thenHeaderIsSanitized(@TempDir Path tempDir) throws Exception {
        // given
        ReflectionTestUtils.setField(service, "uploadDir", tempDir.toString());
        Path racesDir = tempDir.resolve("races").resolve("test-race");
        Files.createDirectories(racesDir);
        Path testFile = racesDir.resolve("report.pdf");
        Files.writeString(testFile, "content");

        var attachmentId = UUID.randomUUID();
        var race = new Race();
        race.setId(UUID.randomUUID());
        var attachment = new RaceAttachment(race, AttachmentType.FILE,
                "evil\nX-Injected: header\"test;param", "/uploads/races/test-race/report.pdf");
        attachment.setId(attachmentId);
        when(raceAttachmentRepository.findById(attachmentId)).thenReturn(Optional.of(attachment));

        // when
        var response = service.downloadAttachment(attachmentId);

        // then
        String disposition = response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION);
        assertThat(disposition).isNotNull();
        assertThat(disposition).doesNotContain("\n");
        assertThat(disposition).doesNotContain("\r");
        assertThat(disposition).doesNotContain("header\"test"); // original " in name was sanitized
        assertThat(disposition).doesNotContain(";param");
        assertThat(disposition).contains("evil_X-Injected: header_test_param");
    }

    @Test
    void givenFilenameWithExtension_whenDownloadAttachment_thenContentDispositionHasNoDoubleExtension(@TempDir Path tempDir) throws Exception {
        // given
        ReflectionTestUtils.setField(service, "uploadDir", tempDir.toString());
        Path racesDir = tempDir.resolve("races").resolve("test-race");
        Files.createDirectories(racesDir);
        Path testFile = racesDir.resolve("screenshot.png");
        Files.writeString(testFile, "content");

        var attachmentId = UUID.randomUUID();
        var race = new Race();
        race.setId(UUID.randomUUID());
        var attachment = new RaceAttachment(race, AttachmentType.FILE, "screenshot.png", "/uploads/races/test-race/screenshot.png");
        attachment.setId(attachmentId);
        when(raceAttachmentRepository.findById(attachmentId)).thenReturn(Optional.of(attachment));

        // when
        var response = service.downloadAttachment(attachmentId);

        // then
        String disposition = response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION);
        assertThat(disposition).isNotNull();
        assertThat(disposition).contains("screenshot.png");
        assertThat(disposition).doesNotContain("screenshot.png.png");
    }

    @Test
    void givenNonExistentFile_whenDownloadAttachment_thenReturnsNotFound() {
        // given
        var attachmentId = UUID.randomUUID();
        var race = new Race();
        race.setId(UUID.randomUUID());
        var attachment = new RaceAttachment(race, AttachmentType.FILE, "missing", "/uploads/races/nonexistent/file.pdf");
        attachment.setId(attachmentId);
        when(raceAttachmentRepository.findById(attachmentId)).thenReturn(Optional.of(attachment));

        // when
        var response = service.downloadAttachment(attachmentId);

        // then
        assertThat(response.getStatusCode().value()).isEqualTo(404);
    }
}
