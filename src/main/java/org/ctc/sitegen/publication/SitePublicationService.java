package org.ctc.sitegen.publication;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.ctc.integration.OutboundPolicy;
import org.slf4j.event.Level;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class SitePublicationService {
    private static final Pattern FONT_URL = Pattern.compile("url\\(\\s*(['\"]?)([^()'\"?\\r\\n]+\\.(?:woff2?|ttf))(?:\\?v=[0-9a-f]{10})?\\1\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Set<String> EXTENSIONS = Set.of("html", "css", "js", "json", "png", "jpg", "jpeg", "webp", "avif", "gif", "svg", "ico", "woff", "woff2", "ttf");
    private static final Set<String> FINISHED = Set.of("published", "no-change", "cancelled");
    private static final Set<String> LIVE = Set.of("published", "no-change");
    private static final Set<String> STAGES = Set.of("preparing", "checking", "deploying", "published", "no-change", "cancelled", "failed");
    private static final long MAX_FILE = 32L * 1024 * 1024;
    private static final long MAX_SITE = 512L * 1024 * 1024;
    private final Path root;
    private final String version;
    private final boolean enabled;
    private final Environment environment;
    private final OutboundPolicy policy;
    private final ObjectMapper mapper;
    private boolean storageReady = true;

    public SitePublicationService(
            @Value("${ctc.site.publication.directory:${app.upload-dir:data/dev/uploads}-site-publication}") String directory,
            @Value("${app.version:unknown}") String version,
            @Value("${ctc.site.publication.enabled:false}") boolean enabled,
            Environment environment, OutboundPolicy policy, ObjectMapper mapper) {
        this.root = Path.of(directory).toAbsolutePath().normalize();
        this.version = version;
        this.enabled = enabled;
        this.environment = environment;
        this.policy = policy;
        this.mapper = mapper.copy();
    }

    public synchronized Snapshot capture(Path source) throws IOException {
        source = source.toAbsolutePath().normalize();
        if (source.startsWith(root) || root.startsWith(source) || Files.isSymbolicLink(source)) {
            throw new IOException("Snapshot source overlaps private publication storage");
        }
        ensureDirectory(root);
        Path snapshots = ensureDirectory(root.resolve("snapshots"));
        deleteLeftovers(snapshots);
        String id = UUID.randomUUID().toString();
        Path partial = Files.createDirectory(snapshots.resolve(".partial-" + id));
        privateDirectory(partial);
        Path site = ensureDirectory(partial.resolve("site"));
        var files = new TreeMap<String, Artifact>();
        long[] bytes = {0};
        Path sourceRoot = source;
        try {
            Files.walkFileTree(sourceRoot, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) throws IOException {
                    if (attributes.isSymbolicLink()) throw new IOException("Linked snapshot directory");
                    return FileVisitResult.CONTINUE;
                }
                @Override
                public FileVisitResult visitFile(Path path, BasicFileAttributes attributes) throws IOException {
                    String name = sourceRoot.relativize(path).toString().replace('\\', '/');
                    validateName(name);
                    regular(path);
                    bytes[0] += attributes.size();
                    if (attributes.size() > MAX_FILE || bytes[0] > MAX_SITE || files.size() >= 100_000) {
                        throw new IOException("Snapshot exceeds its file or byte limit");
                    }
                    Path destination = site.resolve(name);
                    ensureDirectory(Objects.requireNonNull(destination.getParent()));
                    Files.copy(path, destination, LinkOption.NOFOLLOW_LINKS);
                    regular(destination);
                    privateFile(destination);
                    String digest = hash(destination);
                    if (Files.size(path) != attributes.size() || !sameHash(hash(path), digest)) {
                        throw new IOException("Site changed during snapshot capture");
                    }
                    files.put(name, new Artifact(Files.size(destination), digest));
                    return FileVisitResult.CONTINUE;
                }
            });
            if (!files.containsKey("index.html")) throw new IOException("A snapshot needs an index page");
            var manifest = new Manifest(1, id, Instant.now().toString(), version, files);
            write(partial.resolve("manifest.json"), manifest);
            move(partial, snapshots.resolve(id));
            var captured = snapshot(id);
            pruneSnapshots(snapshots);
            return captured;
        } finally {
            if (Files.exists(partial, LinkOption.NOFOLLOW_LINKS)) deletePartial(partial);
        }
    }

    /** Removes the directories an interrupted capture or deletion left behind. */
    private static void deleteLeftovers(Path snapshots) {
        try (var paths = Files.list(snapshots)) {
            for (Path path : paths.filter(path -> name(path).startsWith(".")).toList()) deleteOrWarn(path);
        } catch (IOException | UncheckedIOException error) {
            log.warn("Could not list leftovers in {}", snapshots, error);
        }
    }

    /** Keeps the three newest snapshots, the requested one and the published one; a failure never affects the finished capture. */
    private void pruneSnapshots(Path snapshots) {
        Request current;
        String published;
        try {
            current = request();
            published = publishedId();
        } catch (IOException | RuntimeException error) {
            log.warn("Keeping all site snapshots, because the publication state is unreadable", error);
            return;
        }
        for (Snapshot candidate : stored(snapshots, Level.WARN).stream().skip(3).toList()) {
            if (current != null && candidate.id().equals(current.snapshotId()) || candidate.id().equals(published)) continue;
            // The dot name marks a deletion as started, so an interrupted one is never read as a snapshot.
            Path deleted = snapshots.resolve(".deleted-" + candidate.id());
            try {
                move(snapshots.resolve(candidate.id()), deleted);
            } catch (IOException error) {
                log.warn("Could not retire site snapshot {}", candidate.id(), error);
                continue;
            }
            deleteOrWarn(deleted);
        }
    }

    /** The readable snapshots, newest first. */
    private List<Snapshot> stored(Path snapshots, Level unreadableLevel) {
        var stored = new java.util.ArrayList<Snapshot>();
        try (var paths = Files.list(snapshots)) {
            for (Path path : paths.filter(path -> !name(path).startsWith(".")).toList()) {
                try {
                    stored.add(snapshot(name(path)));
                } catch (IOException | RuntimeException unreadable) {
                    log.atLevel(unreadableLevel).setCause(unreadable).log("Skipping unreadable site snapshot {}", path);
                }
            }
        } catch (IOException | UncheckedIOException error) {
            log.warn("Could not list site snapshots in {}", snapshots, error);
            return List.of();
        }
        stored.sort(java.util.Comparator.comparing((Snapshot snapshot) -> Instant.parse(snapshot.createdAt())).reversed());
        return stored;
    }

    /**
     * The stored snapshots and the one to review: the requested one, otherwise that of an unfinished publication,
     * otherwise the newest. A requested snapshot that cannot be read is never replaced by another one.
     */
    public synchronized SnapshotSelection select(String requestedId) {
        Path snapshots = root.resolve("snapshots");
        var stored = Files.isDirectory(snapshots, LinkOption.NOFOLLOW_LINKS) ? stored(snapshots, Level.DEBUG) : List.<Snapshot>of();
        String unfinished = unfinishedId();
        String published = publishedIdOrNull();
        var choices = stored.stream().map(snapshot -> new SnapshotChoice(snapshot.id(),
                (snapshot.id().equals(published) ? "Published: " : snapshot.id().equals(unfinished) ? "Requested: " : "")
                        + snapshot.createdLabel() + ", version " + snapshot.appVersion())).toList();
        String wanted = requestedId != null && !requestedId.isBlank() ? requestedId : unfinished;
        var shown = wanted == null ? stored.stream().findFirst() : stored.stream().filter(snapshot -> snapshot.id().equals(wanted)).findFirst();
        String problem = wanted == null || shown.isPresent() ? null
                : (wanted.equals(requestedId) ? "This snapshot" : "The snapshot of the unfinished publication") + " is no longer stored or cannot be read.";
        return new SnapshotSelection(shown.orElse(null), choices, problem);
    }

    private String unfinishedId() {
        try {
            Publication current = publication();
            return current.snapshotId() == null || FINISHED.contains(current.stage()) ? null : current.snapshotId();
        } catch (IOException | RuntimeException error) {
            return null;
        }
    }

    /** The snapshot of the last completed publication; it stays public while a newer request runs or after it failed. */
    private String publishedId() throws IOException {
        Publication current = publication();
        if (LIVE.contains(current.stage())) return current.snapshotId();
        Path file = root.resolve("published.json");
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return null;
        Published published = read(file, Published.class);
        if (published.format() != 1) throw new IOException("Invalid published snapshot");
        canonicalId(published.snapshotId());
        return published.snapshotId();
    }

    private String publishedIdOrNull() {
        try {
            return publishedId();
        } catch (IOException | RuntimeException error) {
            log.debug("The published snapshot is unknown", error);
            return null;
        }
    }

    private static void deleteOrWarn(Path path) {
        try {
            deletePartial(path);
        } catch (IOException error) {
            log.warn("Could not delete {}", path, error);
        }
    }

    private static String name(Path path) {
        return Objects.requireNonNull(path.getFileName()).toString();
    }

    public synchronized Snapshot snapshot(String id) throws IOException {
        Manifest manifest = manifest(id);
        long bytes = manifest.files().values().stream().mapToLong(Artifact::bytes).sum();
        return new Snapshot(id, hash(snapshotPath(id).resolve("manifest.json")), manifest.createdAt(), manifest.appVersion(), manifest.files().size(), bytes);
    }

    public synchronized Path asset(String id, String name) throws IOException {
        validateName(name);
        Manifest manifest = manifest(id);
        Artifact expected = manifest.files().get(name);
        if (expected == null) throw new IOException("File is not part of this snapshot");
        Path file = snapshotPath(id).resolve("site").resolve(name).normalize();
        plain(file);
        regular(file);
        if (Files.size(file) != expected.bytes() || !sameHash(hash(file), expected.sha256())) {
            throw new IOException("Snapshot file changed");
        }
        return file;
    }

    public synchronized Resource previewAsset(String id, String name) throws IOException {
        Path file = asset(id, name);
        if (!name.toLowerCase(java.util.Locale.ENGLISH).endsWith(".css")) return new FileSystemResource(file);
        String css = Files.readString(file);
        Matcher fonts = FONT_URL.matcher(css);
        var rendered = new StringBuilder();
        Path parent = Path.of(name).getParent();
        while (fonts.find()) {
            String reference = fonts.group(2).strip();
            if (reference.contains(":") || reference.startsWith("/")) continue;
            String relative = (parent == null ? Path.of("") : parent).resolve(reference).normalize().toString().replace('\\', '/');
            Path font = asset(id, relative);
            String extension = relative.substring(relative.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.ENGLISH);
            String data = "data:font/" + extension + ";base64," + Base64.getEncoder().encodeToString(Files.readAllBytes(font));
            fonts.appendReplacement(rendered, Matcher.quoteReplacement("url('" + data + "')"));
            if (rendered.length() > MAX_FILE) throw new IOException("Preview stylesheet exceeds its byte limit");
        }
        fonts.appendTail(rendered);
        byte[] bytes = rendered.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_FILE) throw new IOException("Preview stylesheet exceeds its byte limit");
        return new ByteArrayResource(bytes) {
            @Override public String getFilename() { return name; }
        };
    }

    public synchronized boolean isPublicationEnabled() {
        return storageReady && enabled && environment.matchesProfiles("prod", "docker") && policy.isEnabled();
    }

    public synchronized Request submit(String id, String expectedHash) throws IOException {
        if (!isPublicationEnabled()) throw new IllegalStateException("Publication is disabled for this installation");
        Snapshot snapshot = snapshot(id);
        if (!sameHash(snapshot.manifestSha256(), expectedHash)) throw new IllegalArgumentException("Snapshot approval does not match its manifest");
        Manifest manifest = manifest(id);
        for (String name : manifest.files().keySet()) asset(id, name);
        try (var paths = Files.walk(snapshotPath(id).resolve("site"))) {
            long count = paths.filter(path -> !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)).count();
            if (count != manifest.files().size()) throw new IOException("Snapshot contains unlisted files");
        }
        Request current = request();
        int attempt = 1;
        String requestId = UUID.randomUUID().toString();
        String createdAt = Instant.now().toString();
        if (current != null) {
            Publication state = publication();
            if (LIVE.contains(state.stage())) write(root.resolve("published.json"), new Published(1, current.snapshotId()));
            boolean same = current.snapshotId().equals(id) && sameHash(current.manifestSha256(), expectedHash);
            if (!FINISHED.contains(state.stage())) {
                if (!same) throw new IllegalStateException("The previous publication needs to finish or be reconciled first");
                if (current.approved() && !state.stage().equals("failed")) return current;
                requestId = current.id();
                attempt = Math.addExact(current.attempt(), 1);
                createdAt = current.createdAt();
            }
        }
        var request = new Request(1, requestId, id, expectedHash, attempt, true, createdAt, Instant.now().toString());
        write(root.resolve("request.json"), request);
        return request;
    }

    @PostConstruct
    public synchronized void suspendPending() {
        storageReady = false;
        try {
            Request current = request();
            if (current != null && current.approved()) {
                write(root.resolve("request.json"), new Request(1, current.id(), current.snapshotId(), current.manifestSha256(),
                        current.attempt(), false, current.createdAt(), current.approvedAt()));
            }
            storageReady = true;
            write(root.resolve("runtime.json"), new RuntimeState(1, UUID.randomUUID().toString(), Instant.now().toString(), isPublicationEnabled()));
        } catch (IOException | RuntimeException error) {
            storageReady = false;
        }
    }

    public synchronized Publication publication() throws IOException {
        Request request = request();
        if (request == null) return new Publication("none", null, null, 0, "", null, null);
        if (request.approved()) return acknowledged(request);
        try {
            Publication previous = acknowledged(request);
            if (FINISHED.contains(previous.stage())) return previous;
            return suspended(request, previous.pr(), previous.runId());
        } catch (IOException | RuntimeException error) {
            return suspended(request, null, null);
        }
    }

    private static Publication suspended(Request request, Long pr, Long runId) {
        return new Publication("suspended", request.id(), request.snapshotId(), request.attempt(),
                "Review the requested snapshot and approve it again before continuing.", pr, runId);
    }

    private Publication acknowledged(Request request) throws IOException {
        Path file = root.resolve("status.json");
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return queued(request);
        Status status = read(file, Status.class);
        if (status.format() != 1 || status.stage() == null || !STAGES.contains(status.stage())) throw new IOException("Invalid publication status");
        if (!request.id().equals(status.requestId()) || !request.snapshotId().equals(status.snapshotId())
                || !sameHash(request.manifestSha256(), status.manifestSha256()) || request.attempt() != status.attempt()) return queued(request);
        if ((status.pr() != null && status.pr() < 1) || (status.runId() != null && status.runId() < 1)) throw new IOException("Invalid publication reference");
        String detail = status.detail() == null ? "" : status.detail();
        if (detail.length() > 1000) throw new IOException("Publication detail exceeds limit");
        return new Publication(status.stage(), request.id(), request.snapshotId(), request.attempt(), detail, status.pr(), status.runId());
    }

    private static Publication queued(Request request) {
        return new Publication("queued", request.id(), request.snapshotId(), request.attempt(), "Waiting for the host publisher.", null, null);
    }

    private Request request() throws IOException {
        Path file = root.resolve("request.json");
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return null;
        Request value = read(file, Request.class);
        canonicalId(value.id());
        canonicalId(value.snapshotId());
        if (value.format() != 1 || value.attempt() < 1 || value.attempt() > 1000
                || value.manifestSha256() == null || !value.manifestSha256().matches("[a-f0-9]{64}")) throw new IOException("Invalid publication request");
        return value;
    }

    private Manifest manifest(String id) throws IOException {
        Manifest value = read(snapshotPath(id).resolve("manifest.json"), Manifest.class);
        if (value.format() != 1 || !id.equals(value.id()) || value.files() == null || value.files().isEmpty()
                || value.files().size() > 100_000 || !value.files().containsKey("index.html")) throw new IOException("Invalid snapshot manifest");
        try {
            Instant.parse(Objects.requireNonNullElse(value.createdAt(), ""));
        } catch (DateTimeParseException invalid) {
            throw new IOException("Invalid snapshot time", invalid);
        }
        if (value.appVersion() == null || value.appVersion().length() > 128) throw new IOException("Invalid snapshot version");
        long total = 0;
        for (var entry : value.files().entrySet()) {
            validateName(entry.getKey());
            Artifact artifact = entry.getValue();
            if (artifact == null || artifact.bytes() < 0 || artifact.bytes() > MAX_FILE
                    || artifact.sha256() == null || !artifact.sha256().matches("[a-f0-9]{64}")) throw new IOException("Invalid snapshot artifact");
            total += artifact.bytes();
        }
        if (total > MAX_SITE) throw new IOException("Snapshot exceeds byte limit");
        return value;
    }

    private Path snapshotPath(String id) throws IOException {
        canonicalId(id);
        Path path = root.resolve("snapshots").resolve(id);
        plain(path);
        return path;
    }

    private static void canonicalId(String value) {
        if (value == null || !UUID.fromString(value).toString().equals(value)) throw new IllegalArgumentException("Invalid snapshot identity");
    }

    private static void validateName(String value) throws IOException {
        if (value == null || value.isEmpty() || value.contains("\\") || value.chars().anyMatch(c -> c < 32 || c == 127)) throw new IOException("Invalid snapshot path");
        Path path = Path.of(value);
        if (path.isAbsolute() || !path.normalize().toString().replace('\\', '/').equals(value)) throw new IOException("Invalid snapshot path");
        for (Path part : path) {
            if (part.toString().startsWith(".") && !value.equals(".nojekyll")) throw new IOException("Private files cannot enter a snapshot");
        }
        String filename = Objects.requireNonNull(path.getFileName()).toString();
        int dot = filename.lastIndexOf('.');
        if (!value.equals(".nojekyll") && (dot < 0 || !EXTENSIONS.contains(filename.substring(dot + 1).toLowerCase(java.util.Locale.ENGLISH)))) {
            throw new IOException("File type is not part of the public website");
        }
    }

    private void plain(Path path) throws IOException {
        if (!path.toAbsolutePath().normalize().startsWith(root)) throw new IOException("Path leaves publication storage");
        for (Path part = path; part != null && part.startsWith(root); part = part.getParent()) {
            if (Files.isSymbolicLink(part)) throw new IOException("Linked publication path");
        }
    }

    private Path ensureDirectory(Path path) throws IOException {
        plain(path);
        Files.createDirectories(path);
        privateDirectory(path);
        return path;
    }

    private static void regular(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || ((Number) Files.getAttribute(path, "unix:nlink", LinkOption.NOFOLLOW_LINKS)).longValue() != 1) throw new IOException("Snapshot requires plain files");
    }

    private <T> T read(Path file, Class<T> type) throws IOException {
        plain(file);
        regular(file);
        if (Files.size(file) > 4 * 1024 * 1024) throw new IOException("Publication metadata exceeds limit");
        T value = mapper.readValue(file.toFile(), type);
        if (value == null) throw new IOException("Publication metadata is empty");
        return value;
    }

    private void write(Path file, Object value) throws IOException {
        Path parent = Objects.requireNonNull(file.getParent());
        ensureDirectory(parent);
        plain(file);
        Path temporary = Files.createTempFile(parent, ".writing-", ".json");
        try {
            privateFile(temporary);
            mapper.writeValue(temporary.toFile(), value);
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) { channel.force(true); }
            move(temporary, file);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void move(Path source, Path target) throws IOException {
        Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        try (var channel = FileChannel.open(Objects.requireNonNull(target.getParent()), StandardOpenOption.READ)) { channel.force(true); }
    }

    private static boolean sameHash(String first, String second) {
        return first != null && second != null && MessageDigest.isEqual(
                first.getBytes(StandardCharsets.UTF_8), second.getBytes(StandardCharsets.UTF_8));
    }

    private static String hash(Path path) throws IOException {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            try (var input = Files.newInputStream(path)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static void privateDirectory(Path path) throws IOException { Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------")); }
    private static void privateFile(Path path) throws IOException { Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------")); }
    private static void deletePartial(Path path) throws IOException {
        Files.walkFileTree(path, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException { Files.delete(file); return FileVisitResult.CONTINUE; }
            @Override public FileVisitResult postVisitDirectory(Path directory, IOException error) throws IOException { Files.delete(directory); return FileVisitResult.CONTINUE; }
        });
    }

    public record RuntimeState(int format, String bootId, String startedAt, boolean enabled) { }
    public record Artifact(long bytes, String sha256) { }
    public record Manifest(int format, String id, String createdAt, String appVersion, Map<String, Artifact> files) {
        public Manifest { files = Map.copyOf(files); }
    }
    public record Snapshot(String id, String manifestSha256, String createdAt, String appVersion, int fileCount, long bytes) {
        private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss XXX").withZone(ZoneId.of("Europe/Berlin"));

        public String createdLabel() {
            return TIME.format(Instant.parse(createdAt));
        }
    }
    public record SnapshotChoice(String id, String label) { }
    /** {@code shown} is null when nothing is stored or the requested snapshot is gone; {@code problem} then names the reason. */
    public record SnapshotSelection(Snapshot shown, List<SnapshotChoice> choices, String problem) {
        public SnapshotSelection {
            choices = List.copyOf(choices);
        }
    }
    public record Published(int format, String snapshotId) { }
    public record Request(int format, String id, String snapshotId, String manifestSha256, int attempt, boolean approved, String createdAt, String approvedAt) { }
    public record Status(int format, String requestId, String snapshotId, String manifestSha256, int attempt, String stage, String detail, String branch, String headSha, Long pr, String mergeSha, Long runId, String updatedAt) { }
    public record Publication(String stage, String requestId, String snapshotId, int attempt, String detail, Long pr, Long runId) {
        public String prUrl() { return pr == null ? null : "https://github.com/jegr78/ctc-manager/pull/" + pr; }
        public String runUrl() { return runId == null ? null : "https://github.com/jegr78/ctc-manager/actions/runs/" + runId; }
    }
}
