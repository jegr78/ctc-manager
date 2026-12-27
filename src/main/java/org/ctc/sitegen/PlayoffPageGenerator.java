package org.ctc.sitegen;

import java.io.IOException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.repository.PlayoffRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.service.PlayoffBracketViewService;
import org.ctc.domain.service.PlayoffBracketViewService.PlaceView;
import org.ctc.domain.service.PlayoffBracketViewService.PlayoffBracketView;
import org.ctc.sitegen.model.GenerationContext;
import org.ctc.sitegen.model.RaceView;
import org.ctc.sitegen.model.SiteTime;
import org.springframework.stereotype.Service;
import org.thymeleaf.context.Context;

/** Writes {@code playoff.html} with every bracket of a season that has one. */
@Service
@RequiredArgsConstructor
public class PlayoffPageGenerator {

    private final TemplateWriter templateWriter;
    private final SiteSlugger siteSlugger;
    private final PlayoffRepository playoffRepository;
    private final PlayoffBracketViewService bracketViews;
    private final RaceRepository raceRepository;

    public void generate(GenerationContext ctx, SiteGeneratorService.GenerationResult result) throws IOException {
        var season = ctx.season();
        var playoffs = playoffRepository.findAllBySeasonId(season.getId());
        if (playoffs.isEmpty()) {
            return;
        }
        var brackets = playoffs.stream().map(playoff -> bracketViews.getBracketView(playoff.getId())).toList();
        String seasonSlug = siteSlugger.slugify(season.getDisplayLabel());

        var context = new Context(Locale.ENGLISH);
        context.setVariable("season", season);
        context.setVariable("brackets", brackets);
        context.setVariable("places", places(brackets, ctx));
        var raceLinks = raceLinks(playoffs);
        context.setVariable("raceLinks", raceLinks);
        context.setVariable("dated", raceLinks.values().stream().anyMatch(race -> race.start() != null));
        context.setVariable("currentPage", "playoff");
        context.setVariable("seasonSlug", seasonSlug);
        context.setVariable("seasonName", season.title());
        context.setVariable("hasPlayoff", true);
        context.setVariable("breadcrumbCurrent", "Playoff");
        context.setVariable("pageTitle", "Playoffs " + season.title());

        var directory = ctx.outPath().resolve("season").resolve(seasonSlug);
        Files.createDirectories(directory);
        templateWriter.write("site/playoff-bracket", context, directory.resolve("playoff.html"), ctx.outPath(),
                ctx.activeSeasonSlug(), ctx.activeSeasonName());
        result.incrementPages();
    }

    private static List<PlaceRow> places(List<PlayoffBracketView> brackets, GenerationContext ctx) {
        if (brackets.stream().noneMatch(PlayoffBracketView::playsForPlaces)) return List.of();
        return brackets.stream().flatMap(bracket -> bracket.places().stream())
                .map((PlaceView place) -> new PlaceRow(place.place(), place.teamShortName(), ctx.teamPage(place.teamId()))).toList();
    }

    private Map<UUID, BracketRace> raceLinks(List<Playoff> playoffs) {
        var links = new HashMap<UUID, BracketRace>();
        for (var playoff : playoffs) {
            for (var race : raceRepository.findByPlayoffMatchupRoundPlayoffId(playoff.getId())) {
                if (race.getMatchday() == null) continue;
                links.put(race.getId(), new BracketRace("matchday/" + siteSlugger.matchdayFile(race.getMatchday()) + "#"
                        + RaceView.anchor(race.getId()), SiteTime.of(race.getDateTime())));
            }
        }
        return links;
    }

    public record PlaceRow(int place, String teamShortName, String url) {
    }

    /** The matchday page of a race in the bracket and its start, null without a date. */
    public record BracketRace(String url, SiteTime start) {
    }
}
