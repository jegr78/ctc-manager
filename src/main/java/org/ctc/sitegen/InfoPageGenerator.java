package org.ctc.sitegen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.service.InfoGraphicImageService;
import org.ctc.domain.exception.GraphicRenderException;
import org.ctc.domain.model.InfoGraphic;
import org.ctc.domain.repository.InfoGraphicRepository;
import org.ctc.sitegen.model.GenerationContext;
import org.springframework.stereotype.Service;
import org.thymeleaf.context.Context;

/** Writes a season's info page with every info graphic as text and PNG; seasons without graphics get no page. */
@Slf4j
@Service
@RequiredArgsConstructor
public class InfoPageGenerator {
    private final InfoGraphicRepository graphics;
    private final InfoGraphicImageService images;
    private final TemplateWriter writer;

    public void generate(GenerationContext generation, SiteGeneratorService.GenerationResult result) throws IOException {
        var season = generation.season();
        var list = graphics.findBySeasonIdOrderBySortIndexAscIdAsc(season.getId());
        if (list.isEmpty()) return;
        var directory = generation.directory();
        var imageDirectory = directory.resolve("info");
        Files.createDirectories(imageDirectory);
        var items = new ArrayList<InfoItem>();
        for (var graphic : list) {
            String png = null;
            try {
                Files.copy(image(graphic, result), imageDirectory.resolve(graphic.getSlug() + ".png"), StandardCopyOption.REPLACE_EXISTING);
                png = "info/" + graphic.getSlug() + ".png";
            } catch (GraphicRenderException e) {
                result.setBrowserFailed();
                result.addWarning("Info graphic \"" + graphic.title() + "\" has no PNG on the site: " + e.getMessage());
            } catch (IOException | RuntimeException e) {
                log.warn("Could not render info graphic {} for the site", graphic.getId(), e);
                result.addWarning("Info graphic \"" + graphic.title() + "\" has no PNG on the site: " + e.getMessage());
            }
            items.add(new InfoItem(graphic.getSlug(), graphic.getTitleLine1(), graphic.getTitleLine2(),
                    graphic.getFooter(), graphic.bulletList(), png));
        }
        var context = new Context(Locale.ENGLISH);
        context.setVariable("season", season);
        context.setVariable("infoGraphics", items);
        context.setVariable("currentPage", "info");
        context.setVariable("seasonName", season.title());
        context.setVariable("hasPlayoff", generation.hasPlayoff());
        context.setVariable("breadcrumbCurrent", "Info");
        context.setVariable("pageTitle", "Info — " + season.title());
        writer.write("site/info", context, directory.resolve("info.html"), generation.outPath(),
                generation.activeSeasonId(), generation.activeSeasonName());
        result.incrementPages();
    }

    /** A browser that hangs costs the full render limit each time, so one failure ends the drawing for the whole site. */
    private Path image(InfoGraphic graphic, SiteGeneratorService.GenerationResult result) throws IOException {
        if (!result.isBrowserFailed()) return images.png(graphic);
        return images.stored(graphic)
                .orElseThrow(() -> new GraphicRenderException("It was skipped, because the browser had already failed.", null));
    }

    public record InfoItem(String anchor, String titleLine1, String titleLine2, String footer,
                           List<String> bullets, String png) {
        public InfoItem { bullets = List.copyOf(bullets); }
    }
}
