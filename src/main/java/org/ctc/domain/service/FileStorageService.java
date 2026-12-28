package org.ctc.domain.service;

import static org.ctc.util.LogSanitizer.sanitize;
import static org.springframework.util.StringUtils.hasText;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.integration.ImageDownloadClient;
import org.ctc.integration.OutboundPolicy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.FileSystemUtils;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.Arrays;

@Slf4j
@Service
public class FileStorageService {

	private static final Set<String> IMAGE_EXTENSIONS = Set.of(".png", ".jpg", ".jpeg", ".webp", ".avif", ".gif");
	private static final String IMAGE_TYPES = "PNG, JPG, WebP, AVIF, GIF";
	private static final String GIF = ".gif";
	private static final String PDF = ".pdf";
	private static final String PDF_SIGNATURE = "%PDF-";

	private static final long MAX_FILE_SIZE = 10 * 1024 * 1024; // 10 MB

	private final OutboundPolicy outboundPolicy;
	private final ImageDownloadClient downloads;
	private final Path uploadDir;

	@Autowired
	public FileStorageService(OutboundPolicy outboundPolicy, ImageDownloadClient downloads, @Value("${app.upload-dir:uploads}") String uploadDir) {
		this.outboundPolicy = outboundPolicy;
		this.downloads = downloads;
		this.uploadDir = Paths.get(uploadDir).toAbsolutePath().normalize();
	}

	public String store(UUID raceId, MultipartFile file) throws IOException {
		validate(file, true);

		Path raceDir = uploadDir.resolve("races").resolve(raceId.toString());
		Files.createDirectories(raceDir);

		String filename = UUID.randomUUID().toString().substring(0, 8) + "_" + sanitizeFilename(file.getOriginalFilename());
		Path target = raceDir.resolve(filename);
		validatePathWithinUploadDir(target);
		file.transferTo(target);

		log.info("Stored file: {} ({} bytes)", target, file.getSize());
		return "/uploads/races/" + raceId + "/" + filename;
	}

	/** Resolves an {@code /uploads/} URL to its file inside the upload directory. */
	public Path resolve(String url) {
		if (url == null || !url.startsWith("/uploads/")) throw new IllegalArgumentException("Not an upload URL");
		Path file = uploadDir.resolve(url.substring("/uploads/".length())).normalize();
		if (!file.startsWith(uploadDir)) throw new IllegalArgumentException("Upload URL leaves the upload directory");
		return file;
	}

	/** Whether an {@code /uploads/} URL names a stored regular file inside the upload directory. */
	public boolean exists(String url) {
		if (url == null || !url.startsWith("/uploads/")) return false;
		Path file = uploadDir.resolve(url.substring("/uploads/".length())).normalize();
		return file.startsWith(uploadDir) && Files.isRegularFile(file);
	}

	public void delete(String url) {
		if (url == null || !url.startsWith("/uploads/")) {
			return;
		}

		Path file = uploadDir.resolve(url.substring("/uploads/".length())).normalize();
		if (!file.startsWith(uploadDir)) {
			log.warn("Attempted path traversal in delete: {}", url);
			return;
		}
		try {
			Files.deleteIfExists(file);
			log.info("Deleted file: {}", file);
		} catch (IOException e) {
			log.warn("Failed to delete file: {}", file, e);
		}
	}

	private void validate(MultipartFile file, boolean pdfAllowed) throws IOException {
		if (file.isEmpty()) {
			throw new BusinessRuleException("File is empty");
		}
		if (file.getSize() > MAX_FILE_SIZE) {
			throw new BusinessRuleException("File too large (max 10 MB)");
		}
		String name = file.getOriginalFilename();
		if (!hasText(name)) {
			throw new BusinessRuleException("Filename is required");
		}
		String ext = name.contains(".") ? name.substring(name.lastIndexOf('.')).toLowerCase(Locale.ROOT) : "";
		if (!IMAGE_EXTENSIONS.contains(ext) && !(pdfAllowed && PDF.equals(ext))) {
			throw new BusinessRuleException("File extension not allowed. Allowed: " + IMAGE_TYPES + (pdfAllowed ? ", PDF" : ""));
		}
		validateNoPathTraversal(name);
		validateContent(name.replaceAll("\\p{Cntrl}", ""), ext, file);
	}

	/** Files are judged by their bytes, because browsers send no or a generic type for some formats. */
	private static void validateContent(String name, String ext, MultipartFile file) throws IOException {
		byte[] data = file.getBytes();
		var format = ImageContent.detect(data);
		if (format != null) {
			ImageContent.requireMatchingExtension(name, format);
		} else if (ImageContent.isGif(data)) {
			if (!GIF.equals(ext)) {
				throw new BusinessRuleException(name + " is a GIF image; its file extension must be " + GIF);
			}
		} else if (PDF.equals(ext)) {
			if (!isPdf(data)) throw new BusinessRuleException(name + " is not a PDF file");
		} else {
			throw new BusinessRuleException(name + " is not a PNG, JPEG, WebP, AVIF or GIF image");
		}
		String problem = ImagePixels.problem(data);
		if (problem != null) throw new BusinessRuleException(name + ": " + problem);
	}

	private static boolean isPdf(byte[] data) {
		return new String(data, 0, Math.min(data.length, PDF_SIGNATURE.length()), StandardCharsets.US_ASCII).equals(PDF_SIGNATURE);
	}

	/**
	 * Downloads an image through {@link ImageDownloadClient} and stores it; the filename extension names the expected
	 * image type. The caller removes the file again when its transaction rolls back.
	 */
	public String storeFromUrl(String subDir, UUID entityId, String sourceUrl, String filename) throws IOException {
		validatePathWithinUploadDir(uploadDir.resolve(subDir).resolve(entityId.toString()).resolve(sanitizeFilename(filename)));
		return storeBytes(subDir, entityId, filename, downloadImage(sourceUrl, filename));
	}

	/** Downloads an image of the type the filename extension declares, without storing it. */
	public byte[] downloadImage(String sourceUrl, String filename) throws IOException {
		outboundPolicy.requireEnabled();
		return downloads.download(sourceUrl, ImageContent.Format.ofFilename(filename));
	}

	/** Downloads a GT-Engine track layout map as PNG, without storing it. */
	public byte[] downloadTrackMap(String sourceUrl) throws IOException {
		outboundPolicy.requireEnabled();
		return downloads.downloadTrackMap(sourceUrl);
	}

	/** Stores bytes under a fresh name in the entity's folder and returns its {@code /uploads/} URL. */
	public String storeBytes(String subDir, UUID entityId, String filename, byte[] data) throws IOException {
		Path dir = uploadDir.resolve(subDir).resolve(entityId.toString());
		validatePathWithinUploadDir(dir);
		String safeName = UUID.randomUUID().toString().substring(0, 8) + "_" + sanitizeFilename(filename);
		Path target = dir.resolve(safeName);
		validatePathWithinUploadDir(target);
		Files.createDirectories(dir);
		try {
			Files.write(target, data);
		} catch (IOException | RuntimeException failure) {
			Files.deleteIfExists(target);
			throw failure;
		}
		log.info("Stored file: {} ({} bytes)", target, data.length);
		return "/uploads/" + subDir + "/" + entityId + "/" + safeName;
	}

	/** Copies a stored file into another entity's folder and returns the new URL; a rollback removes the copy. */
	public String copy(String url, String subDir, UUID entityId, String filename) throws IOException {
		String copy = storeBytes(subDir, entityId, filename, Files.readAllBytes(resolve(url)));
		deleteOnRollback(copy);
		return copy;
	}

	/** Whether the stored file of an {@code /uploads/} URL holds exactly these bytes. */
	public boolean hasContent(String url, byte[] data) {
		if (!exists(url)) return false;
		try {
			return Arrays.equals(Files.readAllBytes(uploadDir.resolve(url.substring("/uploads/".length())).normalize()), data);
		} catch (IOException unreadable) {
			return false;
		}
	}

	public String storeImage(String subDir, UUID entityId, MultipartFile file) throws IOException {
		validate(file, false);
		Path dir = uploadDir.resolve(subDir).resolve(entityId.toString());
		Files.createDirectories(dir);
		String safeName = UUID.randomUUID().toString().substring(0, 8) + "_" + sanitizeFilename(file.getOriginalFilename());
		Path target = dir.resolve(safeName);
		validatePathWithinUploadDir(target);
		String url = "/uploads/" + subDir + "/" + entityId + "/" + safeName;
        try {
            file.transferTo(target);
        } catch (IOException | RuntimeException failure) {
            delete(url);
            throw failure;
        }
        deleteOnRollback(url);
		log.info("Stored image: {} ({} bytes)", target, file.getSize());
		return url;
	}

    /** Removes the file when the current transaction rolls back; an unknown outcome keeps it. */
    public void deleteOnRollback(String url) {
        if (url == null || !TransactionSynchronizationManager.isSynchronizationActive()) return;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) delete(url);
            }
        });
    }

    public void deleteAfterCommit(String url) {
        if (url != null) afterCommit(() -> delete(url));
    }

    /** Removes a folder below the upload directory, such as {@code races/<id>}, once the current transaction committed. */
    public void deleteFolderAfterCommit(String folder) {
        afterCommit(() -> deleteFolder(folder));
    }

    private void deleteFolder(String folder) {
        Path dir = uploadDir.resolve(folder).normalize();
        if (!dir.startsWith(uploadDir) || dir.equals(uploadDir)) {
            log.warn("Attempted path traversal in folder delete: {}", folder);
            return;
        }
        try {
            if (FileSystemUtils.deleteRecursively(dir)) log.info("Deleted folder: {}", dir);
        } catch (IOException e) {
            log.warn("Failed to delete folder: {}", dir, e);
        }
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }

	private String sanitizeFilename(String filename) {
		if (filename == null) {
			return "file";
		}
		return filename.replaceAll("[^a-zA-Z0-9._-]", "_");
	}

	// PATH_TRAVERSAL defense: toAbsolutePath().normalize().startsWith() check.
	// find-sec-bugs detects unresolved path usage at call sites before this validation is
	// invoked. See config/spotbugs-exclude.xml FileStorageService PATH_TRAVERSAL_IN entry
	// for the corresponding suppression rationale.
	private void validatePathWithinUploadDir(Path target) {
		Path normalized = target.toAbsolutePath().normalize();
		if (!normalized.startsWith(uploadDir)) {
			log.warn("Attempted path traversal: {}", target);
			throw new IllegalArgumentException("Path traversal detected: " + target);
		}
	}

	private void validateNoPathTraversal(String filename) {
		if (filename != null && (filename.contains("..") || filename.startsWith("/"))) {
			log.warn("Attempted path traversal in filename: {}", sanitize(filename));
			throw new BusinessRuleException("Path traversal detected in filename: " + filename);
		}
	}
}
