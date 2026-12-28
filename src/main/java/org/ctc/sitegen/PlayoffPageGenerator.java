package org.ctc.sitegen;

import java.io.IOException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.Broadcast;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.domain.repository.PlayoffRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.service.PlayoffBracketViewService;
import org.ctc.domain.service.PlayoffBracketViewService.PlaceView;
import org.ctc.domain.service.PlayoffBracketViewService.PlayoffBracketView;
import org.ctc.sitegen.model.GenerationContext;
import org.ctc.sitegen.model.SiteTime;
import org.ctc.sitegen.model.TeamLook;
import org.springframework.stereotype.Service;
import org.thymeleaf.context.Context;

/** Writes {@code playoff.html} with every bracket of a season that has one. */
@Service
@RequiredArgsConstructor
public class PlayoffPageGenerator {

    private final TemplateWriter templateWriter;
    private final PlayoffRepository playoffRepository;
    private final PlayoffBracketViewService bracketViews;
    private final RaceRepository raceRepository;

    public void generate(GenerationContext ctx, SiteGeneratorService.GenerationResult result) throws IOException {
        var season = ctx.season();
        var playoffs = playoffRepository.findAllBySeasonId(season.getId());
        if (playoffs.isEmpty()) {
            return;
        }
        var brackets = playoffs.stream().map(playoff -> bracketViews.getBracketView(playoff.getId()).withMatchesOnly()).toList();

        var context = new Context(Locale.ENGLISH);
        context.setVariable("season", season);
        context.setVariable("brackets", brackets);
        var looks = ctx.looks().of(playoffs.stream().flatMap(playoff -> playoff.getRounds().stream())
                .flatMap(round -> round.getMatchups().stream()).flatMap(matchup -> Stream.of(matchup.getTeam1(), matchup.getTeam2()))
                .filter(Objects::nonNull).toList());
        context.setVariable("teamLooks", looks);
        context.setVariable("places", places(brackets, ctx, looks));
        var raceLinks = raceLinks(playoffs);
        context.setVariable("raceLinks", raceLinks);
        context.setVariable("dated", raceLinks.values().stream().anyMatch(race -> race.start() != null));
        context.setVariable("broadcasts", broadcasts(playoffs));
        context.setVariable("currentPage", "playoff");
        context.setVariable("seasonName", season.title());
        context.setVariable("hasPlayoff", true);
        context.setVariable("breadcrumbCurrent", "Playoff");
        context.setVariable("pageTitle", "Playoffs " + season.title());

        var directory = ctx.directory();
        Files.createDirectories(directory);
        templateWriter.write("site/playoff-bracket", context, directory.resolve(SiteAddresses.PLAYOFF), ctx.outPath(),
                ctx.activeSeasonId(), ctx.activeSeasonName());
        result.incrementPages();
    }

    private static List<PlaceRow> places(List<PlayoffBracketView> brackets, GenerationContext ctx, Map<UUID, TeamLook> looks) {
        if (brackets.stream().noneMatch(PlayoffBracketView::playsForPlaces)) return List.of();
        return brackets.stream().flatMap(bracket -> bracket.places().stream())
                .map((PlaceView place) -> new PlaceRow(place.place(), place.teamShortName(), ctx.teamPage(place.teamId()), looks.get(place.teamId()))).toList();
    }

    private Map<UUID, BracketRace> raceLinks(List<Playoff> playoffs) {
        var links = new HashMap<UUID, BracketRace>();
        for (var playoff : playoffs) {
            for (var race : raceRepository.findByPlayoffMatchupRoundPlayoffId(playoff.getId())) {
                if (race.getMatchday() == null) continue;
                links.put(race.getId(), new BracketRace(SiteAddresses.matchday(race.getMatchday().getId()) + "#"
                        + SiteAddresses.raceAnchor(race.getId()), SiteTime.of(race.getDateTime()), accessibleName(race)));
            }
        }
        return links;
    }

    private static Map<UUID, Broadcast> broadcasts(List<Playoff> playoffs) {
        var byMatchup = new HashMap<UUID, Broadcast>();
        playoffs.stream().flatMap(playoff -> playoff.getRounds().stream()).flatMap(round -> round.getMatchups().stream()).forEach(matchup -> {
            var broadcast = Broadcast.of(matchup);
            if (broadcast != null) byMatchup.put(matchup.getId(), broadcast);
        });
        return byMatchup;
    }

    private static String accessibleName(Race race) {
        String label = RaceNumbering.label(race);
        var home = race.getHomeTeam();
        return (label == null ? PlayoffBracketViewService.ONLY_RACE : label) + ", " + (home == null ? "TBD" : home.getShortName())
                + " vs " + race.awayLabel();
    }

    public record PlaceRow(int place, String teamShortName, String url, TeamLook look) {
    }

    /** The matchday page of a race in the bracket, its start, null without a date, and a link name with the match. */
    public record BracketRace(String url, SiteTime start, String accessibleName) {
    }
}
