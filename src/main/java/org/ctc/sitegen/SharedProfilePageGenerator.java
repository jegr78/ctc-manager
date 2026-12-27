package org.ctc.sitegen;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.sitegen.model.GenerationContext;
import org.springframework.stereotype.Component;
import org.thymeleaf.context.Context;

/** Writes the page at an address that several teams shared: links to those with a page in the season. */
@Component
@RequiredArgsConstructor
public class SharedProfilePageGenerator {

    private final TemplateWriter templateWriter;
    private final SiteSlugger siteSlugger;

    /**
     * Writes one page per shared slug into {@code dir}, which leads on at once when only one of its teams has a page;
     * {@code generatedNames} maps the teams with a page to their names.
     */
    public void generate(GenerationContext ctx, Path dir, Map<UUID, String> generatedNames,
                         SiteGeneratorService.GenerationResult result) throws IOException {
        for (var shared : ctx.slugs().shared()) {
            List<ProfileLink> profiles = shared.memberIds().stream()
                    .filter(generatedNames::containsKey)
                    .map(id -> new ProfileLink(generatedNames.get(id), ctx.slugs().team(id) + ".html"))
                    .sorted(Comparator.comparing(ProfileLink::name))
                    .toList();
            if (profiles.isEmpty()) {
                continue;
            }
            var file = dir.resolve(shared.slug() + ".html");
            var context = new Context(Locale.ENGLISH);
            if (profiles.size() == 1) {
                context.setVariable("target", profiles.getFirst().url());
                context.setVariable("title", profiles.getFirst().name());
                context.setVariable("notice", "This team has a new address.");
                templateWriter.write("site/redirect", context, file, ctx.outPath(), ctx.activeSeasonSlug(), ctx.activeSeasonName());
                result.incrementPages();
                continue;
            }
            context.setVariable("profiles", profiles);
            context.setVariable("season", ctx.season());
            context.setVariable("pageTitle", "Teams");
            context.setVariable("currentPage", "team");
            context.setVariable("seasonSlug", siteSlugger.slugify(ctx.season().getDisplayLabel()));
            context.setVariable("seasonName", ctx.season().title());
            context.setVariable("hasPlayoff", ctx.hasPlayoff());
            context.setVariable("playoffSeasonSlug", ctx.playoffSeasonSlug());
            context.setVariable("breadcrumbCurrent", shared.slug());
            templateWriter.write("site/shared-profile", context, file, ctx.outPath(), ctx.activeSeasonSlug(), ctx.activeSeasonName());
            result.incrementPages();
        }
    }

    public record ProfileLink(String name, String url) {
    }
}
