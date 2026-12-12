package org.ctc.sitegen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.service.InfoGraphicImageService;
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
    private final SiteSlugger slugger;
    private final TemplateWriter writer;

    public void generate(GenerationContext generation, SiteGeneratorService.GenerationResult result) throws IOException {
        var season = generation.season();
        var list = graphics.findBySeasonIdOrderBySortIndexAscIdAsc(season.getId());
        if (list.isEmpty()) return;
        String seasonSlug = slugger.slugify(season.getDisplayLabel());
        var directory = generation.outPath().resolve("season").resolve(seasonSlug);
        var imageDirectory = directory.resolve("info");
        Files.createDirectories(imageDirectory);
        var items = new ArrayList<InfoItem>();
        for (var graphic : list) {
            String png = null;
            try {
                Files.copy(images.png(graphic), imageDirectory.resolve(graphic.getSlug() + ".png"), StandardCopyOption.REPLACE_EXISTING);
                png = "info/" + graphic.getSlug() + ".png";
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
        context.setVariable("seasonSlug", seasonSlug);
        context.setVariable("seasonName", season.getName());
        context.setVariable("hasPlayoff", generation.hasPlayoff());
        context.setVariable("playoffSeasonSlug", generation.playoffSeasonSlug());
        context.setVariable("breadcrumbCurrent", "Info");
        context.setVariable("pageTitle", "Info — " + season.getDisplayLabel());
        writer.write("site/info", context, directory.resolve("info.html"), generation.outPath(),
                generation.activeSeasonSlug(), generation.activeSeasonName());
        result.incrementPages();
    }

    public record InfoItem(String anchor, String titleLine1, String titleLine2, String footer,
                           List<String> bullets, String png) {
        public InfoItem { bullets = List.copyOf(bullets); }
    }
}
