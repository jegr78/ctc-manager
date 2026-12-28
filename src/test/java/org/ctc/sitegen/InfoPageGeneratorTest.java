package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.admin.service.InfoGraphicImageService;
import org.ctc.domain.exception.GraphicRenderException;
import org.ctc.domain.model.InfoGraphic;
import org.ctc.domain.model.InfoGraphicContent;
import org.ctc.domain.model.Season;
import org.ctc.domain.repository.InfoGraphicRepository;
import org.ctc.sitegen.model.GenerationContext;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

class InfoPageGeneratorTest {
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G'};

    @TempDir Path root;
    @TempDir Path cache;

    private final InfoGraphicRepository repository = mock(InfoGraphicRepository.class);
    private final InfoGraphicImageService images = mock(InfoGraphicImageService.class);
    private InfoPageGenerator generator;
    private Season season;

    @BeforeEach
    void setUp() {
        var resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        var engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        generator = new InfoPageGenerator(repository, images, new TemplateWriter(engine, repository, null, null));
        season = new Season("Test Info Site", 2027, 1);
        ReflectionTestUtils.setField(season, "id", UUID.randomUUID());
    }

    @Test
    void givenSeasonWithGraphics_whenGenerating_thenPageListsTextAndPngAndTheSubnavLinksIt() throws Exception {
        // given
        var quick = graphic("Quick", "Facts", "Game On!", "Ten matchdays\nGrand Final in December", "quick-facts");
        var lobby = graphic("Lobby", null, null, "Open the lobby early", "lobby");
        when(repository.findBySeasonIdOrderBySortIndexAscIdAsc(season.getId())).thenReturn(List.of(quick, lobby));
        when(repository.existsBySeasonId(season.getId())).thenReturn(true);
        Path png = Files.write(cache.resolve("cached.png"), PNG);
        when(images.png(any())).thenReturn(png);
        var result = new SiteGeneratorService.GenerationResult();

        // when
        generator.generate(context(), result);

        // then
        var dir = root.resolve(SiteAddresses.seasonDirectory(season.getId()));
        var page = Jsoup.parse(Files.readString(dir.resolve("info.html")));
        assertThat(page.select(".public-info-card h2")).extracting(e -> e.text()).containsExactly("Quick Facts", "Lobby");
        assertThat(page.select("#quick-facts .public-info-bullets li")).extracting(e -> e.text())
                .containsExactly("Ten matchdays", "Grand Final in December");
        assertThat(page.select("#quick-facts .public-info-tagline").text()).isEqualTo("Game On!");
        assertThat(page.select("#quick-facts a").attr("href")).isEqualTo("info/quick-facts.png");
        assertThat(Files.readAllBytes(dir.resolve("info/quick-facts.png"))).isEqualTo(PNG);
        assertThat(page.select(".subnav a[aria-current=page]").text()).isEqualTo("Info");
        assertThat(result.getPagesGenerated()).isEqualTo(1);
    }

    @Test
    void givenSeasonWithoutGraphics_whenGenerating_thenNoPage() throws Exception {
        // given
        when(repository.findBySeasonIdOrderBySortIndexAscIdAsc(season.getId())).thenReturn(List.of());
        var result = new SiteGeneratorService.GenerationResult();

        // when
        generator.generate(context(), result);

        // then
        assertThat(Files.exists(root.resolve("season"))).isFalse();
        assertThat(result.getPagesGenerated()).isZero();
    }

    @Test
    void givenRenderingFails_whenGenerating_thenPageKeepsTheTextAndWarns() throws Exception {
        // given
        var quick = graphic("Quick", "Facts", null, "One", "quick-facts");
        when(repository.findBySeasonIdOrderBySortIndexAscIdAsc(season.getId())).thenReturn(List.of(quick));
        when(images.png(any())).thenThrow(new IOException("browser missing"));
        var result = new SiteGeneratorService.GenerationResult();

        // when
        generator.generate(context(), result);

        // then
        var dir = root.resolve(SiteAddresses.seasonDirectory(season.getId()));
        var page = Jsoup.parse(Files.readString(dir.resolve("info.html")));
        assertThat(page.select("#quick-facts li").text()).isEqualTo("One");
        assertThat(page.select("#quick-facts a")).isEmpty();
        assertThat(result.getWarnings()).singleElement().asString().contains("Quick Facts");
    }

    @Test
    void givenBrowserThatDrawsNothing_whenGeneratingTheRestOfTheSite_thenOnlyStoredGraphicsAreUsed() throws Exception {
        // given
        var first = graphic("First", null, null, "One", "first");
        var stored = graphic("Stored", null, null, "Two", "stored");
        var missing = graphic("Missing", null, null, "Three", "missing");
        when(repository.findBySeasonIdOrderBySortIndexAscIdAsc(season.getId())).thenReturn(List.of(first), List.of(stored, missing));
        when(images.png(any())).thenThrow(new GraphicRenderException("The browser could not draw the graphic. Try again.", null));
        when(images.stored(any())).thenReturn(Optional.empty());
        when(images.stored(stored)).thenReturn(Optional.of(Files.write(cache.resolve("stored.png"), PNG)));
        var result = new SiteGeneratorService.GenerationResult();

        // when
        generator.generate(context(), result);
        generator.generate(context(), result);

        // then
        verify(images, times(1)).png(any());
        var dir = root.resolve(SiteAddresses.seasonDirectory(season.getId()));
        assertThat(dir.resolve("info/stored.png")).hasBinaryContent(PNG);
        assertThat(result.getWarnings()).containsExactly(
                "Info graphic \"First\" has no PNG on the site: The browser could not draw the graphic. Try again.",
                "Info graphic \"Missing\" has no PNG on the site: It was skipped, because the browser had already failed.");
    }

    private GenerationContext context() {
        return new GenerationContext(root, season, "", "", false);
    }

    private InfoGraphic graphic(String line1, String line2, String footer, String bullets, String slug) {
        var graphic = new InfoGraphic();
        graphic.setId(UUID.randomUUID());
        graphic.setSeason(season);
        graphic.apply(InfoGraphicContent.of(line1, line2, footer, bullets));
        graphic.setSlug(slug);
        return graphic;
    }
}
