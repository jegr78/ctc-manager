package org.ctc.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.options.AriaRole;
import java.io.IOException;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.ctc.TestHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@Tag("e2e")
class SocialShareKitE2ETest extends PlaywrightConfig {

    @Autowired
    TestHelper helper;

    @BeforeEach
    void setUp() {
        setupPage();
    }

    @AfterEach
    void tearDown() {
        teardownPage();
        helper.deleteCreated();
    }

    @Test
    void givenMatchdayPairings_whenOpeningTheKitAndDownloadingThePortrait_thenPreviewsRenderAndThePngIs1080By1350() throws IOException {
        // given
        var fixture = helper.createFullSeasonFixture("Test-Social " + UUID.randomUUID().toString().substring(0, 8));
        page.navigate(url("/admin/matchdays/" + fixture.matchday().getId()));
        var kit = page.locator("#social-pairings");

        // when
        kit.locator("summary").click();

        // then
        assertThat(kit.locator(".social-preview-hint")).isVisible();
        page.waitForFunction("() => { const img = document.querySelector('#social-pairings .social-preview--portrait img');"
                + " return img.complete && img.naturalWidth > 0; }");
        assertThat(kit.locator(".social-preview--portrait img").evaluate("img => img.naturalWidth + 'x' + img.naturalHeight"))
                .isEqualTo("1080x1350");

        // when
        var download = page.waitForDownload(() -> kit.getByRole(AriaRole.BUTTON,
                new Locator.GetByRoleOptions().setName("Download Pairings, 4:5 PNG")).click());

        // then
        var image = ImageIO.read(download.createReadStream());
        assertThat(image.getWidth() + "x" + image.getHeight()).as("downloaded portrait size").isEqualTo("1080x1350");
    }
}
