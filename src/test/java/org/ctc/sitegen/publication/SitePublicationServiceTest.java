package org.ctc.sitegen.publication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import org.ctc.integration.OutboundPolicy;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

class SitePublicationServiceTest {

    @TempDir
    Path temporary;

    private SitePublicationService service;
    private Path directory;
    private Path source;

    @BeforeEach
    void setUp() throws Exception {
        directory = temporary.resolve("publication");
        source = Files.createDirectory(temporary.resolve("site"));
        Files.writeString(source.resolve("index.html"), "<html><body>snapshot A</body></html>");
        Files.createDirectory(source.resolve("assets"));
        Files.writeString(source.resolve("assets/site.css"), "body { color: black; }");
        service = create(true, "prod", true);
    }

    private SitePublicationService create(boolean enabled, String profile, boolean outbound) {
        var environment = new MockEnvironment();
        environment.setActiveProfiles(profile);
        return new SitePublicationService(directory.toString(), "test-version", enabled,
                environment, new OutboundPolicy(outbound, environment), new ObjectMapper());
    }

    @Test
    void givenSnapshotA_whenBIsGenerated_thenAStaysImmutableAndCanBeApprovedExactly() throws Exception {
        var first = service.capture(source);
        assertThat(first).isNotNull();
        Files.writeString(source.resolve("index.html"), "<html><body>snapshot B</body></html>");
        var second = service.capture(source);

        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(service.asset(first.id(), "index.html")).hasContent("<html><body>snapshot A</body></html>");
        var request = service.submit(first.id(), first.manifestSha256());
        assertThat(request.snapshotId()).isEqualTo(first.id());
        assertThat(request.manifestSha256()).isEqualTo(first.manifestSha256());
        assertThat(request.approved()).isTrue();
    }

    @Test
    void givenChangedSnapshotBytes_whenPublished_thenNoRequestIsCreated() throws Exception {
        var snapshot = service.capture(source);
        assertThat(snapshot).isNotNull();
        Files.writeString(directory.resolve("snapshots").resolve(snapshot.id()).resolve("site/index.html"), "changed");

        assertThatThrownBy(() -> service.submit(snapshot.id(), snapshot.manifestSha256())).isInstanceOf(Exception.class);
        assertThat(directory.resolve("request.json")).doesNotExist();
    }

    @Test
    void givenPrivateFileOrLink_whenCaptured_thenNoSnapshotIsAccepted() throws Exception {
        Files.writeString(source.resolve(".env"), "PRIVATE=never-publish");
        assertThatThrownBy(() -> service.capture(source)).isInstanceOf(Exception.class);
        Files.delete(source.resolve(".env"));
        Files.createSymbolicLink(source.resolve("linked.html"), source.resolve("index.html"));
        assertThatThrownBy(() -> service.capture(source)).isInstanceOf(Exception.class);
    }

    @Test
    void givenAvifLogo_whenCaptured_thenTheSnapshotHoldsIt() throws Exception {
        // given
        byte[] avif = TestImages.fixture("opaque.avif");
        Files.write(source.resolve("assets/logo.avif"), avif);

        // when
        var snapshot = service.capture(source);

        // then
        assertThat(service.asset(snapshot.id(), "assets/logo.avif")).hasBinaryContent(avif);
    }

    @Test
    void givenSnapshot_whenPathEscapesOrIsNotListed_thenPreviewRefuses() throws Exception {
        var snapshot = service.capture(source);
        assertThat(snapshot).isNotNull();
        assertThatThrownBy(() -> service.asset(snapshot.id(), "../request.json")).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> service.asset(snapshot.id(), "not-generated.html")).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> service.asset("../../private", "index.html")).isInstanceOf(Exception.class);
    }

    @Test
    void givenDisabledDevOrRecovery_whenSubmitted_thenNoRealPublishCanBeQueued() throws Exception {
        var snapshot = service.capture(source);
        assertThat(snapshot).isNotNull();
        for (var blocked : new SitePublicationService[]{create(false, "prod", true), create(true, "dev", true),
                create(true, "prod", false), create(true, "recovery-check", true)}) {
            assertThat(blocked.isPublicationEnabled()).isFalse();
            assertThatThrownBy(() -> blocked.submit(snapshot.id(), snapshot.manifestSha256())).isInstanceOf(IllegalStateException.class);
        }
        assertThat(directory.resolve("request.json")).doesNotExist();
    }

    @Test
    void givenActiveRequest_whenClickedAgain_thenSameRequestIsReturnedAndBWaits() throws Exception {
        var snapshot = service.capture(source);
        assertThat(snapshot).isNotNull();
        var first = service.submit(snapshot.id(), snapshot.manifestSha256());
        var duplicate = service.submit(snapshot.id(), snapshot.manifestSha256());
        assertThat(duplicate.id()).isEqualTo(first.id());
        assertThat(duplicate.attempt()).isEqualTo(first.attempt());
        Files.writeString(source.resolve("index.html"), "newer snapshot");
        var newer = service.capture(source);
        assertThatThrownBy(() -> service.submit(newer.id(), newer.manifestSha256())).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void givenRestoredPendingApproval_whenStarted_thenItStaysSuspendedUntilExplicitSameSnapshotApproval() throws Exception {
        var snapshot = service.capture(source);
        assertThat(snapshot).isNotNull();
        var request = service.submit(snapshot.id(), snapshot.manifestSha256());
        var restored = create(true, "prod", true);
        restored.suspendPending();

        assertThat(restored.publication().stage()).isEqualTo("suspended");
        var reapproved = restored.submit(snapshot.id(), snapshot.manifestSha256());
        assertThat(reapproved.id()).isEqualTo(request.id());
        assertThat(reapproved.attempt()).isEqualTo(request.attempt() + 1);
        assertThat(reapproved.approved()).isTrue();
    }

    @Test
    void givenWrongManifestHash_whenSubmitted_thenNoRequestIsCreated() throws Exception {
        var snapshot = service.capture(source);
        assertThat(snapshot).isNotNull();
        assertThatThrownBy(() -> service.submit(snapshot.id(), "0".repeat(64))).isInstanceOf(IllegalArgumentException.class);
        assertThat(directory.resolve("request.json")).doesNotExist();
    }
    @Test
    void givenExtraSnapshotFile_whenApproved_thenNoRequestIsCreated() throws Exception {
        var snapshot = service.capture(source);
        Files.writeString(directory.resolve("snapshots").resolve(snapshot.id()).resolve("site/extra.html"), "unexpected");
        assertThatThrownBy(() -> service.submit(snapshot.id(), snapshot.manifestSha256())).isInstanceOf(java.io.IOException.class);
        assertThat(directory.resolve("request.json")).doesNotExist();
    }

    @Test
    void givenCorruptStatus_whenRestarted_thenApprovalIsRevokedWithoutBlockingApplicationStartup() throws Exception {
        var snapshot = service.capture(source);
        service.submit(snapshot.id(), snapshot.manifestSha256());
        Files.writeString(directory.resolve("status.json"), "invalid json");
        service.suspendPending();
        assertThat(service.publication().stage()).isEqualTo("suspended");
    }

    @Test
    void givenCorruptRequest_whenStarted_thenCoreStartupContinuesButPublisherIsDisabled() throws Exception {
        Files.createDirectories(directory);
        Files.writeString(directory.resolve("request.json"), "broken");
        service.suspendPending();
        assertThat(service.isPublicationEnabled()).isFalse();
        assertThat(directory.resolve("runtime.json")).doesNotExist();
    }

    @Test
    void givenManySnapshots_whenCaptured_thenRecentAndRequestedSnapshotsAreRetained() throws Exception {
        var first = service.capture(source);
        service.submit(first.id(), first.manifestSha256());
        for (int i = 0; i < 5; i++) service.capture(source);
        assertThat(service.snapshot(first.id()).id()).isEqualTo(first.id());
        try (var snapshots = Files.list(directory.resolve("snapshots"))) {
            assertThat(snapshots.count()).isEqualTo(4);
        }
    }

    @Test
    void givenCallerOwnedManifestMap_whenChanged_thenStoredManifestRemainsImmutable() {
        var files = new java.util.HashMap<String, SitePublicationService.Artifact>();
        files.put("index.html", new SitePublicationService.Artifact(1, "0".repeat(64)));
        var manifest = new SitePublicationService.Manifest(1, "fixture", "fixture", "fixture", files);
        files.put("extra.html", new SitePublicationService.Artifact(2, "1".repeat(64)));
        assertThat(manifest.files()).containsOnlyKeys("index.html");
        assertThatThrownBy(() -> manifest.files().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void givenCompletedPublication_whenRestarted_thenApprovalIsRevokedButCompletionDoesNotBlockNextSnapshot() throws Exception {
        var snapshot = service.capture(source);
        var request = service.submit(snapshot.id(), snapshot.manifestSha256());
        var status = new SitePublicationService.Status(1, request.id(), snapshot.id(), snapshot.manifestSha256(),
                request.attempt(), "published", "Completed", "site/test", "a".repeat(40), 12L, "b".repeat(40), 34L, "2026-11-01T10:00:00Z");
        new ObjectMapper().writeValue(directory.resolve("status.json").toFile(), status);
        service.suspendPending();
        assertThat(new ObjectMapper().readTree(directory.resolve("request.json").toFile()).get("approved").asBoolean()).isFalse();
        assertThat(service.publication().stage()).isEqualTo("published");
        assertThat(service.publication().pr()).isEqualTo(12L);
        Files.writeString(source.resolve("index.html"), "next site");
        var next = service.capture(source);
        assertThat(service.submit(next.id(), next.manifestSha256()).id()).isNotEqualTo(request.id());
    }

    @Test
    void givenStylesheetFont_whenPreviewed_thenFontIsEmbeddedAndSnapshotBytesStayUnchanged() throws Exception {
        Files.createDirectory(source.resolve("fonts"));
        Files.write(source.resolve("fonts/font.woff2"), new byte[]{1, 2, 3});
        String css = "@font-face{font-family:Test;src:url('../fonts/font.woff2')}";
        Files.writeString(source.resolve("assets/site.css"), css);
        var snapshot = service.capture(source);
        String preview;
        try (var input = service.previewAsset(snapshot.id(), "assets/site.css").getInputStream()) {
            preview = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        assertThat(preview).contains("url('data:font/woff2;base64,AQID')");
        assertThat(service.asset(snapshot.id(), "assets/site.css")).hasContent(css);
        assertThat(service.snapshot(snapshot.id()).manifestSha256()).isEqualTo(snapshot.manifestSha256());
    }

    @Test
    void givenVersionedStylesheetFont_whenPreviewed_thenFontIsEmbedded() throws Exception {
        // given
        Files.createDirectory(source.resolve("fonts"));
        Files.write(source.resolve("fonts/font.woff2"), new byte[]{1, 2, 3});
        Files.writeString(source.resolve("assets/site.css"), "@font-face{src:url('../fonts/font.woff2?v=0123456789')}");
        var snapshot = service.capture(source);

        // when
        String preview;
        try (var input = service.previewAsset(snapshot.id(), "assets/site.css").getInputStream()) {
            preview = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }

        // then
        assertThat(preview).isEqualTo("@font-face{src:url('data:font/woff2;base64,AQID')}");
    }

    @Test
    void givenUnlistedOrEscapingFont_whenPreviewed_thenNoFontBytesAreRead() throws Exception {
        Files.writeString(source.resolve("assets/site.css"), "@font-face{src:url('../../private.woff2')}");
        var snapshot = service.capture(source);
        assertThatThrownBy(() -> service.previewAsset(snapshot.id(), "assets/site.css")).isInstanceOf(java.io.IOException.class);
    }

    @Test
    void givenChangedFontBytes_whenPreviewed_thenEmbeddedContentIsRefused() throws Exception {
        Files.createDirectory(source.resolve("fonts"));
        Files.write(source.resolve("fonts/font.woff2"), new byte[]{1, 2, 3});
        Files.writeString(source.resolve("assets/site.css"), "@font-face{src:url('../fonts/font.woff2')}");
        var snapshot = service.capture(source);
        Files.write(directory.resolve("snapshots").resolve(snapshot.id()).resolve("site/fonts/font.woff2"), new byte[]{4, 5, 6});
        assertThatThrownBy(() -> service.previewAsset(snapshot.id(), "assets/site.css")).isInstanceOf(java.io.IOException.class);
    }

    @Test
    void givenFontWithinSnapshotLimit_whenEmbeddingExceedsPreviewLimit_thenPreviewIsRefused() throws Exception {
        Files.createDirectory(source.resolve("fonts"));
        try (var font = new java.io.RandomAccessFile(source.resolve("fonts/font.woff2").toFile(), "rw")) {
            font.setLength(32L * 1024 * 1024);
        }
        Files.writeString(source.resolve("assets/site.css"), "@font-face{src:url('../fonts/font.woff2')}");
        var snapshot = service.capture(source);
        assertThatThrownBy(() -> service.previewAsset(snapshot.id(), "assets/site.css")).isInstanceOf(java.io.IOException.class);
    }

    @Test
    void givenSnapshotWithoutManifest_whenCaptured_thenCaptureSucceedsAndPruningContinues() throws Exception {
        // given
        service.capture(source);
        var broken = directory.resolve("snapshots").resolve(java.util.UUID.randomUUID().toString());
        Files.createDirectories(broken.resolve("site"));
        Files.writeString(broken.resolve("site/index.html"), "half deleted");

        // when
        for (int i = 0; i < 4; i++) assertThat(service.capture(source)).isNotNull();

        // then
        assertThat(snapshotNames()).as("three readable snapshots stay next to the skipped one").hasSize(4)
                .contains(broken.getFileName().toString());
    }

    @Test
    void givenLeftoversOfInterruptedRuns_whenCaptured_thenTheyAreRemoved() throws Exception {
        // given
        for (String name : java.util.List.of(".partial-", ".deleted-")) {
            var leftover = directory.resolve("snapshots").resolve(name + java.util.UUID.randomUUID()).resolve("site");
            Files.createDirectories(leftover);
            Files.writeString(leftover.resolve("index.html"), "leftover");
        }

        // when
        var snapshot = service.capture(source);

        // then
        assertThat(snapshotNames()).as("only the new snapshot remains").containsExactly(snapshot.id());
    }

    @Test
    void givenOldSnapshotThatCannotBeDeleted_whenCaptured_thenCaptureSucceedsAndItIsNoSnapshotAnymore() throws Exception {
        // given
        var oldest = service.capture(source);
        var locked = directory.resolve("snapshots").resolve(oldest.id()).resolve("site");
        for (int i = 0; i < 2; i++) service.capture(source);
        Files.setPosixFilePermissions(locked, java.nio.file.attribute.PosixFilePermissions.fromString("r-x------"));

        // when
        var newest = service.capture(source);

        // then
        var retired = directory.resolve("snapshots").resolve(".deleted-" + oldest.id());
        assertThat(service.snapshot(newest.id())).isEqualTo(newest);
        assertThat(retired).as("the interrupted deletion left a dot directory").exists();
        assertThat(directory.resolve("snapshots").resolve(oldest.id())).doesNotExist();

        // when
        Files.setPosixFilePermissions(retired.resolve("site"), java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        service.capture(source);

        // then
        assertThat(retired).as("the next capture finishes the deletion").doesNotExist();
    }

    @Test
    void givenStoredSnapshots_whenNoneIsNamed_thenTheNewestIsShownAndUnreadableOnesAreLeftOut() throws Exception {
        // given
        assertThat(service.select(null)).as("nothing captured yet")
                .isEqualTo(new SitePublicationService.SnapshotSelection(null, java.util.List.of(), null));
        var first = service.capture(source);
        var second = service.capture(source);
        Files.createDirectories(directory.resolve("snapshots").resolve(java.util.UUID.randomUUID().toString()));

        // when
        var selection = service.select("");

        // then
        assertThat(selection.shown()).isEqualTo(second);
        assertThat(selection.problem()).isNull();
        assertThat(selection.choices()).extracting(SitePublicationService.SnapshotChoice::id).containsExactly(second.id(), first.id());
        assertThat(selection.choices().getFirst().label()).isEqualTo(second.createdLabel() + ", version " + second.appVersion());
        assertThat(service.select(first.id()).shown()).isEqualTo(first);
    }

    @Test
    void givenDeletedOrBrokenSnapshot_whenNamed_thenNoOtherOneTakesItsPlace() throws Exception {
        // given
        var broken = service.capture(source);
        var manifest = directory.resolve("snapshots").resolve(broken.id()).resolve("manifest.json");
        Files.writeString(manifest, Files.readString(manifest).replace(broken.createdAt(), "yesterday"));
        service.capture(source);

        // when / then
        for (String id : java.util.List.of(broken.id(), java.util.UUID.randomUUID().toString(), "../..")) {
            var selection = service.select(id);
            assertThat(selection.shown()).as(id).isNull();
            assertThat(selection.problem()).contains("no longer stored");
            assertThat(selection.choices()).hasSize(1);
        }
        assertThatThrownBy(() -> service.snapshot(broken.id())).isInstanceOf(java.io.IOException.class);
    }

    @Test
    void givenUnfinishedPublication_whenNoneIsNamed_thenItsSnapshotIsShownAlthoughNewerOnesExist() throws Exception {
        // given
        var requested = service.capture(source);
        service.submit(requested.id(), requested.manifestSha256());
        for (int i = 0; i < 4; i++) service.capture(source);

        // when
        var selection = service.select(null);

        // then
        assertThat(selection.shown()).isEqualTo(requested);
        assertThat(selection.choices()).hasSize(4).last().extracting(SitePublicationService.SnapshotChoice::label).asString().startsWith("Requested: ");
        assertThat(selection.choices()).filteredOn(choice -> choice.label().startsWith("Published")).isEmpty();
    }

    @Test
    void givenPublishedSnapshot_whenANewerOneIsRequested_thenItStaysMarkedAndStored() throws Exception {
        // given
        var published = service.capture(source);
        finish(service.submit(published.id(), published.manifestSha256()));
        var next = service.capture(source);
        assertThat(service.select(null).shown()).as("a finished publication does not hold the page").isEqualTo(next);

        // when
        service.submit(next.id(), next.manifestSha256());
        for (int i = 0; i < 4; i++) service.capture(source);

        // then
        assertThat(service.select(null).choices()).filteredOn(choice -> choice.label().startsWith("Published: "))
                .extracting(SitePublicationService.SnapshotChoice::id).containsExactly(published.id());
        assertThat(snapshotNames()).as("three newest, the requested and the published one").hasSize(5).contains(published.id(), next.id());
    }

    @Test
    void givenUnreadablePublishedSnapshot_whenListedAndCaptured_thenThePageWorksAndNothingIsDeleted() throws Exception {
        // given
        var published = service.capture(source);
        finish(service.submit(published.id(), published.manifestSha256()));
        var next = service.capture(source);
        service.submit(next.id(), next.manifestSha256());
        Files.writeString(directory.resolve("published.json"), "{broken");

        // when
        for (int i = 0; i < 4; i++) service.capture(source);

        // then
        assertThat(snapshotNames()).hasSize(6).contains(published.id());
        assertThat(service.select(null).shown()).isEqualTo(next);
    }

    @Test
    void givenUnfinishedPublicationWithoutItsSnapshot_whenNoneIsNamed_thenTheMessageSaysWhichOneIsMissing() throws Exception {
        // given
        var requested = service.capture(source);
        service.submit(requested.id(), requested.manifestSha256());
        service.capture(source);
        Files.move(directory.resolve("snapshots").resolve(requested.id()), directory.resolve("moved"));

        // when
        var selection = service.select(null);

        // then
        assertThat(selection.shown()).isNull();
        assertThat(selection.problem()).startsWith("The snapshot of the unfinished publication");
    }

    @Test
    void givenWinterAndSummer_whenShowingTheTime_thenItIsTheLocalOneWithItsOffset() {
        // given
        var winter = new SitePublicationService.Snapshot("a", "b", "2026-12-28T16:58:10Z", "1", 1, 1);
        var summer = new SitePublicationService.Snapshot("a", "b", "2026-07-01T22:30:00Z", "1", 1, 1);

        // when / then
        assertThat(winter.createdLabel()).isEqualTo("2026-12-28 17:58:10 +01:00");
        assertThat(summer.createdLabel()).isEqualTo("2026-07-02 00:30:00 +02:00");
    }

    private void finish(SitePublicationService.Request request) throws java.io.IOException {
        Files.writeString(directory.resolve("status.json"), """
                {"format":1,"requestId":"%s","snapshotId":"%s","manifestSha256":"%s","attempt":%d,"stage":"published"}
                """.formatted(request.id(), request.snapshotId(), request.manifestSha256(), request.attempt()));
    }

    private java.util.List<String> snapshotNames() throws java.io.IOException {
        try (var paths = Files.list(directory.resolve("snapshots"))) {
            return paths.map(path -> path.getFileName().toString()).toList();
        }
    }
}
