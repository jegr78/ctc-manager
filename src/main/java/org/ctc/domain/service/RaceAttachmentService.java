package org.ctc.domain.service;

import static org.springframework.util.StringUtils.hasText;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.AttachmentType;
import org.ctc.domain.model.RaceAttachment;
import org.ctc.domain.repository.RaceAttachmentRepository;
import org.ctc.domain.repository.RaceRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

@Slf4j
@Service
@RequiredArgsConstructor
public class RaceAttachmentService {
    private static final int IMAGE_HEADER_BYTES = 4096;

    private final org.ctc.domain.service.ScoreWriteLockService scoreLocks;
    private final RaceRepository raceRepository;
    private final RaceAttachmentRepository raceAttachmentRepository;
    private final FileStorageService fileStorageService;

    @Value("${app.upload-dir:uploads}")
    private String uploadDir;

    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public String uploadAttachment(UUID raceId, MultipartFile file) {
        String originalFilename = file.getOriginalFilename();
        if (!hasText(originalFilename)) {
            throw new IllegalArgumentException("Filename is required");
        }
        scoreLocks.lockRace(raceId);
        var race = raceRepository.findById(raceId).orElseThrow();
        try {
            String url = fileStorageService.store(raceId, file);
            fileStorageService.deleteOnRollback(url);
            var attachment = new RaceAttachment(race, AttachmentType.FILE, originalFilename, url);
            raceAttachmentRepository.save(attachment);
            return originalFilename;
        } catch (IOException e) {
            log.error("Upload failed for race {}", raceId, e);
            throw new RuntimeException(e.getMessage(), e);
        }
    }

    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public String addLink(UUID raceId, String name, String url) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw new IllegalArgumentException("Link must start with http:// or https://");
        }
        scoreLocks.lockRace(raceId);
        var race = raceRepository.findById(raceId).orElseThrow();
        var attachment = new RaceAttachment(race, AttachmentType.LINK, name, url);
        raceAttachmentRepository.save(attachment);
        return name;
    }

    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public UUID deleteAttachment(UUID attachmentId) {
        // A second submit waits at the lock and must not find the row the first one deletes.
        UUID raceId = raceAttachmentRepository.findRaceId(attachmentId).orElseThrow();
        scoreLocks.lockRace(raceId);
        var attachment = raceAttachmentRepository.findById(attachmentId).orElseThrow();
        var race = attachment.getRace();
        // The race cascades to its attachments and would store a deleted one again.
        race.getAttachments().removeIf(row -> attachmentId.equals(row.getId()));
        if (attachment.getType() == AttachmentType.FILE) {
            fileStorageService.deleteAfterCommit(attachment.getUrl());
        }
        raceAttachmentRepository.delete(attachment);
        return raceId;
    }

    public ResponseEntity<Resource> downloadAttachment(UUID attachmentId) {
        var attachment = raceAttachmentRepository.findById(attachmentId).orElseThrow();
        if (attachment.getType() != AttachmentType.FILE) {
            return ResponseEntity.badRequest().build();
        }

        // The stored URL must stay inside the upload directory.
        String url = attachment.getUrl();
        if (!url.startsWith("/uploads/")) {
            log.warn("Attachment URL has unexpected format, attachmentId={}", attachmentId);
            return ResponseEntity.badRequest().build();
        }
        Path uploadDirPath = Paths.get(uploadDir).toAbsolutePath().normalize();
        Path file = uploadDirPath.resolve(url.substring("/uploads/".length())).normalize();
        if (!file.startsWith(uploadDirPath)) {
            log.warn("Path traversal attempt in download, attachmentId={}", attachmentId);
            return ResponseEntity.badRequest().build();
        }

        if (!Files.exists(file)) {
            return ResponseEntity.notFound().build();
        }

        String contentType = null;
        try {
            contentType = contentType(file);
        } catch (IOException e) {
            log.debug("Could not read content type of {}", file, e);
        }
        if (contentType == null) contentType = MediaType.APPLICATION_OCTET_STREAM_VALUE;

        // Line breaks and quotes in the name could inject headers.
        String safeName = withExtension(attachment.getName(), file).replaceAll("[\\r\\n\";]", "_");

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(contentType))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + safeName + "\"")
                .body(new FileSystemResource(file));
    }

    private static String contentType(Path file) throws IOException {
        try (var in = Files.newInputStream(file)) {
            var image = ImageContent.detect(in.readNBytes(IMAGE_HEADER_BYTES));
            return image != null ? image.mediaType() : Files.probeContentType(file);
        }
    }

    /** Generated graphics are named without an extension; the stored file has it. */
    private static String withExtension(String name, Path file) {
        String extension = StringUtils.getFilenameExtension(file.toString());
        return extension == null || name.toLowerCase(Locale.ROOT).endsWith("." + extension.toLowerCase(Locale.ROOT))
                ? name : name + "." + extension;
    }

}
