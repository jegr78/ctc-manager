package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SiteLogosTest {

    @TempDir Path uploads;
    @TempDir Path out;

    @Test
    void givenImageLogo_whenCopying_thenItLandsInTheAssets() throws Exception {
        // given
        Files.createDirectories(uploads.resolve("teams/abc"));
        Files.writeString(uploads.resolve("teams/abc/logo.PNG"), "png");

        // when
        var path = SiteLogos.copy(uploads.toString(), "/uploads/teams/abc/logo.PNG", out, "../assets");

        // then
        assertThat(path).isEqualTo("../assets/img/logos/teams/abc/logo.PNG");
        assertThat(out.resolve("assets/img/logos/teams/abc/logo.PNG")).exists();
    }

    @Test
    void givenAvifLogo_whenCopying_thenItLandsInTheAssets() throws Exception {
        // given
        byte[] avif = TestImages.fixture("opaque.avif");
        Files.write(Files.createDirectories(uploads.resolve("teams/abc")).resolve("logo.avif"), avif);

        // when
        var path = SiteLogos.copy(uploads.toString(), "/uploads/teams/abc/logo.avif", out, "../assets");

        // then
        assertThat(path).isEqualTo("../assets/img/logos/teams/abc/logo.avif");
        assertThat(out.resolve("assets/img/logos/teams/abc/logo.avif")).hasBinaryContent(avif);
    }

    @Test
    void givenUploadWithoutImageExtension_whenCopying_thenSkipIt() throws Exception {
        // given
        Files.createDirectories(uploads.resolve("teams/abc"));
        Files.writeString(uploads.resolve("teams/abc/logo.html"), "<script></script>");

        // when
        var path = SiteLogos.copy(uploads.toString(), "/uploads/teams/abc/logo.html", out, "../assets");

        // then
        assertThat(path).as("the publication rejects non-image files").isNull();
        assertThat(out.resolve("assets")).doesNotExist();
    }
}
