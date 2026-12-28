package org.ctc.sitegen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.PsnAliasRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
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
    private final SeasonTeamRepository seasonTeams;

    /**
     * Writes one page per driver in {@code alltime}, his figures over {@code seasons} (chronological), and returns their IDs.
     * {@code seasonProfiles} names the drivers with a page in a season; a season without a result is a row without a rank.
     */
    public Set<UUID> generateDrivers(Path outPath, List<Season> seasons, Map<UUID, DriverStats> alltime,
                                     Map<Season, Map<Driver, Team>> seasonProfiles, String activeSeasonId, String activeSeasonName,
                                     SiteGeneratorService.GenerationResult result) throws IOException {
        var bySeason = new HashMap<Season, Map<UUID, DriverStats>>();
        for (var season : seasons) bySeason.put(season, driverStats.ranked(StatsPeriod.of(season, seasons, false)));
        Files.createDirectories(outPath.resolve("driver"));
        for (var stats : alltime.values()) {
            var rows = new ArrayList<DriverSeasonRow>();
            for (var season : seasons.reversed()) {
                var figures = bySeason.get(season).get(stats.driverId());
                if (figures == null) {
                    registered(seasonProfiles, season, stats.driverId()).ifPresent(entry -> rows.add(new DriverSeasonRow(StatsPeriod.StatsSeason.title(season),
                            seasonUrl(season, SiteAddresses.driver(stats.driverId())),
                            entry.getValue() == null ? null : entry.getValue().getName(), 0, 0, 0, 0, 0, 0, 0)));
                    continue;
                }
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

    private static Optional<Map.Entry<Driver, Team>> registered(Map<Season, Map<Driver, Team>> profiles, Season season, UUID driverId) {
        return profiles.getOrDefault(season, Map.of()).entrySet().stream().filter(entry -> entry.getKey().getId().equals(driverId)).findFirst();
    }

    /**
     * Writes one page per team in the alltime standings over {@code seasons} (chronological) and returns their figures in that order;
     * {@code looks} are the teams' current logos and colors, {@code driversWithPage} those {@link #generateDrivers} wrote,
     * {@code teamPages} the teams with a page by season. A team in the field without a table row
     * has a row without a rank; a parent of a sub-team in the field and a replaced team have none.
     */
    public Map<UUID, TeamStats> generateTeams(Path outPath, List<Season> seasons, TeamLooks looks, Set<UUID> driversWithPage,
                                   Map<UUID, Set<UUID>> teamPages,
                                   String activeSeasonId, String activeSeasonName, SiteGeneratorService.GenerationResult result) throws IOException {
        var period = StatsPeriod.of(null, seasons, false);
        var finalPlaces = teamStats.finalPlaces(period);
        var written = new LinkedHashMap<UUID, TeamStats>();
        Files.createDirectories(outPath.resolve("team"));
        var field = new HashMap<UUID, List<Team>>();
        for (var season : seasons) field.put(season.getId(), Season.eligibleTeams(seasonTeams.findBySeasonId(season.getId())));
        for (var standing : standings.calculateAlltimeStandings(seasons)) {
            UUID teamId = standing.getTeam().getId();
            var found = teamStats.find(teamId, period, finalPlaces);
            if (found.isEmpty()) continue;
            TeamStats stats = found.get();
            var rows = new ArrayList<TeamSeasonRow>();
            for (var season : seasons.reversed()) {
                var inTable = new HashSet<UUID>();
                for (var figures : teamStats.seasonEntries(teamId, StatsPeriod.of(season, seasons, false))) {
                    inTable.add(figures.teamId());
                    boolean subTeam = !figures.teamId().equals(teamId);
                    rows.add(new TeamSeasonRow(StatsPeriod.StatsSeason.title(season), subTeam ? figures.name() : null,
                            seasonUrl(season, SiteAddresses.team(figures.teamId())), figures.rank(), figures.ranked(), figures.group(),
                            figures.played(), figures.wins(), figures.draws(), figures.losses(), figures.matchPoints(), figures.playoffResult()));
                }
                field.get(season.getId()).stream()
                        .filter(member -> member.getParentOrSelf().getId().equals(teamId) && !inTable.contains(member.getId()))
                        .forEach(member -> rows.add(unranked(season, member, teamId, teamPages.getOrDefault(season.getId(), Set.of()))));
            }
            var team = teams.findById(teamId).orElseThrow();
            var context = page(team.getShortName(), "teams");
            context.setVariable("stats", stats);
            context.setVariable("topDrivers", stats.topDrivers().stream().map(driver -> new TopDriverRow(driver.psnId(),
                    driversWithPage.contains(driver.driverId()) ? "../" + SiteAddresses.driverCareer(driver.driverId()) : null, driver.points())).toList());
            context.setVariable("teamName", team.getName());
            context.setVariable("teamShortName", team.getShortName());
            context.setVariable("look", looks.of(team));
            context.setVariable("seasonRows", rows);
            templateWriter.write("site/team-career", context, outPath.resolve(SiteAddresses.teamCareer(teamId)), outPath, activeSeasonId, activeSeasonName);
            result.incrementPages();
            written.put(teamId, stats);
        }
        return written;
    }

    private static TeamSeasonRow unranked(Season season, Team member, UUID organisation, Set<UUID> pages) {
        return new TeamSeasonRow(StatsPeriod.StatsSeason.title(season), member.getId().equals(organisation) ? null : member.getName(),
                pages.contains(member.getId()) ? seasonUrl(season, SiteAddresses.team(member.getId())) : "../" + SiteAddresses.season(season.getId()).standings(),
                0, 0, null, 0, 0, 0, 0, 0, null);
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
                                  int podiums, int best) {
        public String rankLabel() { return rank == 0 ? "-" : rank + " / " + ranked; }
    }

    /** {@code url} is null for a driver without a page. */
    public record TopDriverRow(String psnId, String url, int points) { }

    /** {@code subTeam} names the sub-team the row belongs to, null for the team itself. */
    public record TeamSeasonRow(String season, String subTeam, String url, int rank, int ranked, String group, int played, int wins, int draws,
                                int losses, int matchPoints, String playoffResult) {
        public String rankLabel() { return rank == 0 ? "-" : rank + " / " + ranked + (group == null ? "" : " · " + group); }
    }
}
