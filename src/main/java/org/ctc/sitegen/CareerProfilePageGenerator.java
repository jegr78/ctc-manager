package org.ctc.sitegen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.Season;
import org.ctc.domain.repository.PsnAliasRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.DriverStatsService;
import org.ctc.domain.service.StandingsService;
import org.ctc.domain.service.TeamStatsService;
import org.ctc.domain.stats.DriverStats;
import org.ctc.domain.stats.StatsPeriod;
import org.ctc.domain.stats.TeamStats;
import org.ctc.sitegen.model.TeamLooks;
import org.springframework.stereotype.Service;
import org.thymeleaf.context.Context;

/**
 * Writes the alltime career pages {@code driver/<id>.html} and {@code team/<id>.html} with the figures behind the
 * public /stats command, with rows per season linking to that season's profile, one for each sub-team that played.
 */
@Service
@RequiredArgsConstructor
public class CareerProfilePageGenerator {
    private final TemplateWriter templateWriter;
    private final DriverStatsService driverStats;
    private final TeamStatsService teamStats;
    private final StandingsService standings;
    private final PsnAliasRepository aliases;
    private final TeamRepository teams;

    /** Writes one page per driver ranked over {@code seasons} (chronological) and returns their IDs. */
    public Set<UUID> generateDrivers(Path outPath, List<Season> seasons, String activeSeasonId, String activeSeasonName,
                                     SiteGeneratorService.GenerationResult result) throws IOException {
        var alltime = driverStats.ranked(StatsPeriod.of(null, seasons, false));
        var bySeason = new HashMap<Season, Map<UUID, DriverStats>>();
        for (var season : seasons) bySeason.put(season, driverStats.ranked(StatsPeriod.of(season, seasons, false)));
        Files.createDirectories(outPath.resolve("driver"));
        for (var stats : alltime.values()) {
            var rows = new ArrayList<DriverSeasonRow>();
            for (var season : seasons.reversed()) {
                var figures = bySeason.get(season).get(stats.driverId());
                if (figures == null) continue;
                rows.add(new DriverSeasonRow(StatsPeriod.StatsSeason.title(season), seasonUrl(season, SiteAddresses.driver(stats.driverId())),
                        figures.teams().isEmpty() ? null : figures.teams().getLast(), figures.rank(), figures.ranked(), figures.races(),
                        figures.points(), figures.wins(), figures.podiums(), figures.bestPosition()));
            }
            var context = page(stats.psnId(), "drivers");
            context.setVariable("stats", stats);
            context.setVariable("aliases", aliases.findByDriverId(stats.driverId()).stream()
                    .map(org.ctc.domain.model.PsnAlias::getAlias).filter(java.util.Objects::nonNull).toList());
            context.setVariable("seasonRows", rows);
            templateWriter.write("site/driver-career", context, outPath.resolve(SiteAddresses.driverCareer(stats.driverId())), outPath, activeSeasonId, activeSeasonName);
            result.incrementPages();
        }
        return alltime.keySet();
    }

    /**
     * Writes one page per team in the alltime standings over {@code seasons} (chronological) and returns their IDs;
     * {@code looks} are the teams' current logos and colors.
     */
    public Set<UUID> generateTeams(Path outPath, List<Season> seasons, TeamLooks looks,
                                   String activeSeasonId, String activeSeasonName, SiteGeneratorService.GenerationResult result) throws IOException {
        var period = StatsPeriod.of(null, seasons, false);
        var finalPlaces = teamStats.finalPlaces(period);
        var written = new java.util.LinkedHashSet<UUID>();
        Files.createDirectories(outPath.resolve("team"));
        for (var standing : standings.calculateAlltimeStandings(seasons)) {
            UUID teamId = standing.getTeam().getId();
            var found = teamStats.find(teamId, period, finalPlaces);
            if (found.isEmpty()) continue;
            TeamStats stats = found.get();
            var rows = new ArrayList<TeamSeasonRow>();
            for (var season : seasons.reversed()) {
                for (var figures : teamStats.seasonEntries(teamId, StatsPeriod.of(season, seasons, false))) {
                    boolean subTeam = !figures.teamId().equals(teamId);
                    rows.add(new TeamSeasonRow(StatsPeriod.StatsSeason.title(season), subTeam ? figures.name() : null,
                            seasonUrl(season, SiteAddresses.team(figures.teamId())), figures.rank(), figures.ranked(), figures.group(),
                            figures.played(), figures.wins(), figures.draws(), figures.losses(), figures.matchPoints(), figures.playoffResult()));
                }
            }
            var team = teams.findById(teamId).orElseThrow();
            var context = page(team.getShortName(), "teams");
            context.setVariable("stats", stats);
            context.setVariable("teamName", team.getName());
            context.setVariable("teamShortName", team.getShortName());
            context.setVariable("look", looks.of(team));
            context.setVariable("seasonRows", rows);
            templateWriter.write("site/team-career", context, outPath.resolve(SiteAddresses.teamCareer(teamId)), outPath, activeSeasonId, activeSeasonName);
            result.incrementPages();
            written.add(teamId);
        }
        return written;
    }

    private Context page(String name, String currentPage) {
        var context = new Context(Locale.ENGLISH);
        context.setVariable("pageTitle", name + " · Career");
        context.setVariable("currentPage", currentPage);
        context.setVariable("seasonName", null);
        context.setVariable("breadcrumbCurrent", name);
        return context;
    }

    private static String seasonUrl(Season season, String page) {
        return "../" + SiteAddresses.inSeason(season.getId(), page);
    }

    public record DriverSeasonRow(String season, String url, String team, int rank, int ranked, int races, int points, int wins,
                                  int podiums, int best) { }

    /** {@code subTeam} names the sub-team the row belongs to, null for the team itself. */
    public record TeamSeasonRow(String season, String subTeam, String url, int rank, int ranked, String group, int played, int wins, int draws,
                                int losses, int matchPoints, String playoffResult) { }
}
