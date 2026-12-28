package org.ctc.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.AriaRole;
import com.microsoft.playwright.options.FilePayload;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Random;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.ctc.TestHelper;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SignupWindow;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamSignupRepository;
import org.ctc.domain.service.SeasonManagementService;
import org.ctc.testsupport.SignupWebsite;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.thymeleaf.TemplateEngine;

/** Refusals the server sends while the browser still uploads: it can read them or finds the connection broken. */
@Tag("e2e")
@TestPropertySource(properties = "ctc.signup.max-per-hour=1")
class SignupLimitE2ETest extends PlaywrightConfig {

    private static final SignupWebsite WEBSITE = new SignupWebsite();
    private static final String UNAVAILABLE = "Signups are currently unavailable\\. Please try again later\\.";

    @Autowired TemplateEngine templates;
    @Autowired SeasonManagementService seasonService;
    @Autowired SeasonRepository seasons;
    @Autowired TeamSignupRepository signups;
    @Autowired TransactionTemplate tx;
    @Autowired TestHelper helper;
    private final String suffix = UUID.randomUUID().toString().substring(0, 5);
    private Season season;

    @DynamicPropertySource
    static void origin(DynamicPropertyRegistry registry) {
        registry.add("ctc.site.public-base-url", WEBSITE::address);
    }

    @BeforeEach
    void setUp() throws IOException {
        WEBSITE.generate(templates, port);
        season = seasonService.save(null, "Test Signup Limit " + suffix, 2095, 1, "", false);
        seasonService.save(season.getId(), season.getName(), 2095, 1, "", false, null, null, null, null, null, new SignupWindow(true, null));
        setupPage();
    }

    @AfterEach
    void tearDown() {
        teardownPage();
        tx.executeWithoutResult(status -> {
            signups.deleteAll(signups.findBySeasonId(season.getId()));
            signups.flush();
            seasons.findById(season.getId()).ifPresent(helper::deleteSeasonCascade);
        });
    }

    @AfterAll
    static void stopWebsite() {
        WEBSITE.stop();
    }

    @Test
    void givenLargeLogo_whenTheServerRefusesTheBodyUnread_thenThePageSaysSoAndKeepsTheInput() throws IOException {
        // given
        byte[] logo = noise();
        assertThat(logo.length).isBetween(1_500_000, 2 * 1024 * 1024);
        page.navigate(WEBSITE.page());
        page.route("**/signup", route -> route.resume(new Route.ResumeOptions().setPostData(new byte[3 * 1024 * 1024 + 1])));
        fill("Test Too Large " + suffix, "L" + suffix, logo);

        // when
        signUp();

        // then
        assertRefused("The signup is larger than 3 MB\\.", "Test Too Large " + suffix);
        assertThat(signups.findBySeasonId(season.getId())).isEmpty();

        // when
        page.unroute("**/signup");
        signUp();

        // then
        assertThat(page.locator("#signup-done")).isVisible();

        // when
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Sign up another team")).click();
        fill("Test Too Many " + suffix, "M" + suffix, logo);
        signUp();

        // then
        assertRefused("Too many signups were sent from your connection\\. Please try again in \\d+ minutes?\\.", "Test Too Many " + suffix);
        assertThat(signups.findBySeasonId(season.getId())).hasSize(1);
    }

    private void assertRefused(String message, String name) {
        assertThat(page.locator("#signup-errors li").first()).hasText(Pattern.compile("^(" + message + "|" + UNAVAILABLE + ")$"));
        assertThat(page.locator("#signup-errors")).isFocused();
        assertThat(page.locator("#team-name")).hasValue(name);
        assertThat(page.locator("#signup-preview img")).isVisible();
    }

    private void fill(String name, String shortName, byte[] logo) {
        page.locator("#team-name").fill(name);
        page.locator("#team-short-name").fill(shortName);
        page.locator("[data-role=MANAGER] [data-part=name]").fill("Test Person One");
        page.locator("[data-role=MANAGER] [data-part=discordName]").fill("test.one");
        page.locator("[data-role=STEWARD] [data-part=name]").fill("Test Person Two");
        page.locator("#team-logo").setInputFiles(new FilePayload("logo.png", "image/png", logo));
    }

    private void signUp() {
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Sign up").setExact(true)).click();
    }

    /** Pixels no format can compress. */
    private static byte[] noise() throws IOException {
        var image = new BufferedImage(800, 800, BufferedImage.TYPE_INT_RGB);
        var random = new Random(1);
        for (int y = 0; y < 800; y++) for (int x = 0; x < 800; x++) image.setRGB(x, y, random.nextInt());
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}
