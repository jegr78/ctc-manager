package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SiteAssetVersionsTest {

    private static final String PAGE = """
            <html><head>
            <link rel="stylesheet" href="../../assets/css/style.css">
            <link rel="icon" type="image/png" href="../../assets/img/logo.png">
            <link rel="canonical" href="https://example.org/season/x/standings.html">
            <link rel="alternate" href="//example.org/feed.xml">
            <script defer src="../../assets/js/navigation.js"></script>
            </head><body><img src="../../assets/logos/team.png" alt="Team"><a href="../../assets/css/style.css">css</a>
            <a href="../../index.html">Home</a><link rel="next" href="../../index.html">
            <script src="../../assets/js/navigation.js?v=fixed"></script><script src="../../assets/js/missing.js"></script>
            </body></html>""";

    @TempDir
    Path site;

    @Test
    void givenPageWithAssetReferences_whenApplied_thenLocalAssetsGetContentVersionsAndOthersStay() throws Exception {
        // given
        write("assets/css/style.css", "body{color:red}");
        write("assets/img/logo.png", "png");
        write("assets/logos/team.png", "team");
        write("assets/js/navigation.js", "nav()");
        write("index.html", "home");
        write("season/x/standings.html", PAGE);

        // when
        SiteAssetVersions.apply(site, null);

        // then
        var html = Files.readString(site.resolve("season/x/standings.html"));
        var page = Jsoup.parse(html);
        assertThat(page.selectFirst("link[rel=stylesheet]").attr("href"))
                .isEqualTo("../../assets/css/style.css?v=" + version("assets/css/style.css"));
        assertThat(page.selectFirst("link[rel=icon]").attr("href"))
                .isEqualTo("../../assets/img/logo.png?v=" + version("assets/img/logo.png"));
        assertThat(page.selectFirst("script").attr("src"))
                .isEqualTo("../../assets/js/navigation.js?v=" + version("assets/js/navigation.js"));
        assertThat(page.selectFirst("img").attr("src"))
                .isEqualTo("../../assets/logos/team.png?v=" + version("assets/logos/team.png"));
        assertThat(html.replaceAll("\\?v=[0-9a-f]{10}\"", "\""))
                .as("only version queries change; external, page, anchor, queried and missing references stay")
                .isEqualTo(PAGE);
    }

    @Test
    void givenUnchangedAsset_whenGeneratedAgain_thenUrlStaysTheSame() throws Exception {
        // given
        var first = generateLinkingStylesheet("body{color:red}");

        // when
        var second = generateLinkingStylesheet("body{color:red}");

        // then
        assertThat(second).as("same content gives the same URL").isEqualTo(first);
    }

    @Test
    void givenChangedAsset_whenGeneratedAgain_thenUrlChanges() throws Exception {
        // given
        var first = generateLinkingStylesheet("body{color:red}");

        // when
        var second = generateLinkingStylesheet("body{color:blue}");

        // then
        assertThat(second).as("changed content gives a new URL").isNotEqualTo(first)
                .isEqualTo("<link href=\"assets/css/style.css?v=" + version("assets/css/style.css") + "\">");
    }

    @Test
    void givenStylesheetUrls_whenApplied_thenLocalFilesGetVersionsAndPageLinksTheRewrittenStylesheet() throws Exception {
        // given
        write("assets/fonts/brand.woff2", "font");
        write("assets/img/logo.png", "png");
        var css = """
                @font-face{src:url('../fonts/brand.woff2') format('woff2'),url(../fonts/missing.ttf)}
                .hero{background:url("../img/logo.png") no-repeat}
                .icon{background:url(data:image/png;base64,AAAA),url('https://example.org/x.png')}""";
        write("assets/css/style.css", css);
        write("index.html", "<link rel=\"stylesheet\" href=\"assets/css/style.css\">");

        // when
        SiteAssetVersions.apply(site, null);

        // then
        assertThat(Files.readString(site.resolve("assets/css/style.css"))).isEqualTo(css
                .replace("../fonts/brand.woff2", "../fonts/brand.woff2?v=" + version("assets/fonts/brand.woff2"))
                .replace("../img/logo.png", "../img/logo.png?v=" + version("assets/img/logo.png")));
        assertThat(Files.readString(site.resolve("index.html"))).as("the page links the rewritten stylesheet's content")
                .isEqualTo("<link rel=\"stylesheet\" href=\"assets/css/style.css?v=" + version("assets/css/style.css") + "\">");
    }

    @Test
    void givenGreaterThanInsideAnAttribute_whenApplied_thenTheLaterReferenceIsStillVersioned() throws Exception {
        // given
        write("assets/img/logo.png", "png");
        write("index.html", "<img alt=\"a > b\" src=\"assets/img/logo.png\">");

        // when
        SiteAssetVersions.apply(site, null);

        // then
        assertThat(Files.readString(site.resolve("index.html")))
                .isEqualTo("<img alt=\"a > b\" src=\"assets/img/logo.png?v=" + version("assets/img/logo.png") + "\">");
    }

    private String generateLinkingStylesheet(String css) throws Exception {
        write("assets/css/style.css", css);
        write("index.html", "<link href=\"assets/css/style.css\">");
        SiteAssetVersions.apply(site, null);
        return Files.readString(site.resolve("index.html"));
    }

    @Test
    void givenReferenceOutsideTheSite_whenApplied_thenItStaysAsWritten() throws Exception {
        // given
        write("secret.js", "outside");
        write("public/index.html", "<script src=\"../secret.js\"></script>");

        // when
        SiteAssetVersions.apply(site.resolve("public"), null);

        // then
        assertThat(Files.readString(site.resolve("public/index.html"))).isEqualTo("<script src=\"../secret.js\"></script>");
    }

    private void write(String name, String content) throws Exception {
        Files.createDirectories(site.resolve(name).getParent());
        Files.writeString(site.resolve(name), content, StandardCharsets.UTF_8);
    }

    private String version(String name) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(site.resolve(name)));
        return HexFormat.of().formatHex(digest).substring(0, 10);
    }
}
