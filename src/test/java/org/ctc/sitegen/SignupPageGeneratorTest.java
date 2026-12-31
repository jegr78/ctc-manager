package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

class SignupPageGeneratorTest {

    private static final String APP = "https://app.example.test";
    private static final String INVITATION = "https://discord.example.test/invite";

    @TempDir Path root;

    private final SiteProperties site = new SiteProperties();
    private final SiteGeneratorService.GenerationResult result = new SiteGeneratorService.GenerationResult();

    @ParameterizedTest
    @CsvSource({"https://app.example.test, https://app.example.test/signup", "' https://app.example.test/ ', https://app.example.test/signup",
            "http://127.0.0.1:8080/ctc//, http://127.0.0.1:8080/ctc/signup"})
    void givenPublicAddress_whenGenerating_thenThePageNamesTheAddressOfTheRequests(String address, String endpoint) throws Exception {
        // when
        var page = generate(address, INVITATION);

        // then
        assertThat(page.select("#signup").attr("data-signup-url")).isEqualTo(endpoint);
        assertThat(result.getPagesGenerated()).isEqualTo(1);
        assertThat(result.getWarnings()).isEmpty();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    void givenNoPublicAddress_whenGenerating_thenThereIsNoPageAndNoWarning(String address) throws Exception {
        // when / then
        assertThat(generate(address, INVITATION)).isNull();
        assertThat(result.getPagesGenerated()).isZero();
        assertThat(result.getWarnings()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"app.example.test", "ftp://app.example.test", "https://", "https://app.example.test/?a=b", "https://app.example.test/#a",
            "https://user@app.example.test", "https://app.example.test/a;b", "https://app.example.test/a,b", "https://app example"})
    void givenUnusableAddress_whenGenerating_thenThereIsNoPageButAWarning(String address) throws Exception {
        // when / then
        assertThat(generate(address, INVITATION)).isNull();
        assertThat(result.getWarnings()).singleElement().asString().contains("ctc.signup.public-base-url");
    }

    @Test
    void givenWebsiteWithoutAddressOrWithEncryptionAgainstAPlainApplication_whenGenerating_thenAWarningSaysWhyThePageCannotWork() throws Exception {
        // given
        site.setPublicBaseUrl("");

        // when
        generate(APP, INVITATION);

        // then
        assertThat(result.getWarnings()).singleElement().asString().contains("ctc.site.public-base-url");

        // given
        site.setPublicBaseUrl("https://site.example.test");

        // when
        generate("http://app.example.test", INVITATION);

        // then
        assertThat(result.getWarnings()).hasSize(2).last().asString().contains("https");
    }

    @Test
    void givenPage_whenGenerated_thenTheFormIsLabelledStaysHiddenAndCannotPutNamesIntoAnAddress() throws Exception {
        // when
        var page = generate(APP, INVITATION);

        // then
        assertThat(page.title()).isEqualTo("CTC - Team signup");
        assertThat(page.select(".nav-links a[aria-current=page]").text()).isEqualTo("Team signup");
        assertThat(page.select("noscript").text()).isEqualTo("This form needs JavaScript.");
        assertThat(page.selectFirst("#signup-form").hasAttr("hidden")).as("form before the state is known").isTrue();
        assertThat(page.select("#signup input[name]")).as("a browser that submits by itself sends named inputs").isEmpty();
        assertThat(page.select("#signup-form input[id]")).isNotEmpty().allSatisfy(input ->
                assertThat(page.select("label[for=" + input.id() + "]").size() + (input.hasAttr("aria-label") ? 1 : 0)).as(input.id()).isPositive());
        assertThat(page.select("#signup-person-template input").eachAttr("data-limit")).containsExactly("64", "64");
        assertThat(page.selectFirst("#team-name").attr("data-limit")).isEqualTo("100");
        assertThat(page.selectFirst("#team-short-name").attr("data-limit")).isEqualTo("10");
        assertThat(page.select("[maxlength]")).as("a browser cuts pasted text at such a limit without a word").isEmpty();
        assertThat(page.select("[data-role]").eachAttr("data-role")).containsExactly("MANAGER", "STEWARD", "BROADCASTER");
        assertThat(page.select("#team-logo").attr("accept")).contains("image/png", "image/jpeg", "image/webp", "image/avif", ".avif");
        assertThat(page.select("[style], script:not([src])")).as("inline styles and scripts").isEmpty();
        assertThat(page.select("script[src]").eachAttr("src")).allSatisfy(source -> assertThat(source).startsWith("assets/js/"));
    }

    @Test
    void givenHiddenField_whenGenerated_thenOnlyBotsCanReachIt() throws Exception {
        // when
        var field = generate(APP, INVITATION).selectFirst("#ctcNote");

        // then
        assertThat(field.attr("autocomplete")).isEqualTo("off");
        assertThat(field.attr("tabindex")).isEqualTo("-1");
        assertThat(field.closest("[aria-hidden=true]")).as("hidden from screen readers").isNotNull();
    }

    @Test
    void givenInvitationOrNone_whenGenerating_thenTheHintLinksTheDiscordServerOnlyWithOne() throws Exception {
        // when
        var with = generate(APP, INVITATION);
        var without = generate(APP, "javascript:alert(1)");

        // then
        assertThat(with.select("#signup-form a[href='" + INVITATION + "']")).isNotEmpty().allSatisfy(link -> {
            assertThat(link.attr("rel")).isEqualTo("noopener noreferrer");
            assertThat(link.text()).endsWith("(opens in a new tab)");
        });
        assertThat(without.select("#signup a[target=_blank][href]")).isEmpty();
        assertThat(without.html()).doesNotContain("javascript:");
        assertThat(result.getWarnings()).singleElement().asString().contains("ctc.signup.discord-invite-url");
    }

    @Test
    void givenPage_whenGenerated_thenItsPolicyComesFirstAndAdmitsOnlyOwnFilesAndTheApplication() throws Exception {
        // when
        var head = generate(APP, INVITATION).head();

        // then
        var policy = head.selectFirst("meta[http-equiv=Content-Security-Policy]");
        assertThat(policy.elementSiblingIndex()).as("position after the character set").isEqualTo(1);
        assertThat(policy.attr("content")).isEqualTo("default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self' data:; img-src 'self' data:; "
                + "connect-src 'self' https://app.example.test/signup https://app.example.test/signup/state; form-action 'none'; base-uri 'none'");
    }

    @Test
    void givenSettingsOfTheInstallation_whenTheApplicationReadsThem_thenThePageUsesThem() {
        // given
        var application = new ApplicationContextRunner().withInitializer(new ConfigDataApplicationContextInitializer())
                .withUserConfiguration(Settings.class);

        // when / then
        application.run(context -> assertThat(context.getBean(SignupPageProperties.class).endpoint()).as("nothing configured").isNull());
        application.withPropertyValues("CTC_SIGNUP_PUBLIC_BASE_URL=" + APP).run(context -> {
            var properties = context.getBean(SignupPageProperties.class);
            assertThat(properties.endpoint()).isEqualTo(APP + "/signup");
            assertThat(properties.invitation()).isEqualTo("https://discord.gg/Wh56Z8eg93");
        });
    }

    @EnableConfigurationProperties(SignupPageProperties.class)
    static class Settings {
    }

    /** The generated page, or null when none was written. */
    private Document generate(String address, String invitation) throws IOException {
        if (site.getPublicBaseUrl() == null) site.setPublicBaseUrl(address != null && address.contains("http:") ? "http://site.example.test" : "https://site.example.test");
        var resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        var engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        var signup = new SignupPageProperties(address, invitation);
        new SignupPageGenerator(signup, site, new TemplateWriter(engine, null, site, signup)).generate(root, null, null, result);
        var file = root.resolve("signup.html");
        return Files.exists(file) ? Jsoup.parse(Files.readString(file)) : null;
    }
}
