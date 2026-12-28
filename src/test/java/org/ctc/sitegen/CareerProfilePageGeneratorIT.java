package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.DriverStatsService;
import org.ctc.domain.service.TeamStatsService;
import org.ctc.domain.stats.StatsPeriod;
import org.ctc.testsupport.SitegenTestDir;
import org.ctc.sitegen.model.TeamLooks;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("dev")
@Tag("integration")
class CareerProfilePageGeneratorIT {
    static final java.nio.file.Path siteDir = SitegenTestDir.create("career-site");

    @org.springframework.test.context.DynamicPropertySource
    static void siteOutputDir(org.springframework.test.context.DynamicPropertyRegistry registry) {
        registry.add("ctc.site.output-dir", siteDir::toString);
    }

    @Autowired SiteGeneratorService generator;
    @Autowired CareerProfilePageGenerator careers;
    @Autowired SeasonRepository seasons;
    @Autowired DriverStatsService driverStats;
    @Autowired TeamStatsService teamStats;
    @Autowired TeamRepository teamRows;

    @Test
    void givenSeasonWithResults_whenGeneratingCareers_thenWriteTheStatsFiguresAndLinkEachSeasonProfile() throws IOException {
        // given
        var season = seasons.findByYearAndNumber(2026, 99).getFirst();
        var counted = List.of(season);
        var out = SitegenTestDir.create("career-profiles");
        var period = StatsPeriod.of(null, counted, false);
        var expected = driverStats.ranked(period).values().iterator().next();
        // when
        var drivers = careers.generateDrivers(out, counted, driverStats.ranked(period), java.util.Map.of(), "", "", new SiteGeneratorService.GenerationResult());
        var teams = careers.generateTeams(out, counted, TeamLooks.withoutLogos(), drivers, java.util.Map.of(), "", "", new SiteGeneratorService.GenerationResult()).keySet();
        // then
        assertThat(drivers).as("every ranked driver gets a career page").contains(expected.driverId());
        var page = Jsoup.parse(Files.readString(out.resolve("driver").resolve(SiteAddresses.file(expected.driverId()))));
        assertThat(page.selectFirst(".profile-total-points").text()).as("the career page shows the /stats points").isEqualTo(String.valueOf(expected.points()));
        assertThat(page.selectFirst(".career-rank").text()).isEqualTo(expected.rank() + " of " + expected.ranked());
        assertThat(page.select(".career-seasons a").attr("href")).as("each season row opens that season's profile")
                .isEqualTo("../season/" + season.getId() + "/driver/" + SiteAddresses.file(expected.driverId()));
        assertThat(teams).isNotEmpty();
        var team = teams.iterator().next();
        var teamFigures = teamStats.stats(team.toString(), period);
        var teamPage = Jsoup.parse(Files.readString(out.resolve("team").resolve(SiteAddresses.file(team))));
        assertThat(teamPage.selectFirst(".profile-team-points").text()).isEqualTo(String.valueOf(teamFigures.matchPoints()));
        assertThat(teamPage.select(".career-seasons a").attr("href"))
                .isEqualTo("../season/" + season.getId() + "/team/" + SiteAddresses.file(team));
        assertThat(teamPage.select("link[rel=stylesheet]").attr("href")).as("assets resolve from the root-level folder").startsWith("../assets/");
    }

    @Test
    void givenFullGeneration_whenDirectoriesAndAlltimePagesLinkProfiles_thenTheyOpenExistingCareerPages() throws IOException {
        // when
        var result = generator.generate();
        // then
        assertThat(result.getErrors()).isEmpty();
        for (String page : List.of("drivers.html", "alltime-driver-ranking.html", "teams.html", "alltime-standings.html")) {
            var links = Jsoup.parse(Files.readString(siteDir.resolve(page))).select("a[href^=driver/], a[href^=team/]");
            assertThat(links).as(page + " links career pages").isNotEmpty();
            links.forEach(link -> assertThat(siteDir.resolve(link.attr("href"))).as(page + " -> " + link.attr("href")).exists());
        }
        int topDriverLinks = 0;
        try (var pages = Files.list(siteDir.resolve("team"))) {
            for (var page : pages.toList()) {
                for (var link : Jsoup.parse(Files.readString(page)).select(".career-seasons a")) {
                    assertThat(page.resolveSibling(link.attr("href")).normalize()).as(page + " -> " + link.attr("href")).exists();
                }
                for (var link : Jsoup.parse(Files.readString(page)).select(".profile-roster a")) {
                    topDriverLinks++;
                    assertThat(page.resolveSibling(link.attr("href")).normalize()).as(page + " -> " + link.attr("href")).exists();
                }
            }
        }
        assertThat(topDriverLinks).as("top drivers with a link").isPositive();
    }

    @Test
    void givenSeasonPlayedBySubTeams_whenGeneratingCareers_thenParentListsEachSubTeam() throws IOException {
        // given
        var season = seasons.findByYearAndNumber(2026, 4).getFirst();
        var parent = teamRows.findAllByShortName("VRX").stream().filter(team -> team.getParentTeam() == null).findFirst().orElseThrow();
        var out = SitegenTestDir.create("career-sub-teams");

        // when
        careers.generateTeams(out, List.of(season), TeamLooks.withoutLogos(), java.util.Set.of(), java.util.Map.of(), "", "", new SiteGeneratorService.GenerationResult());

        // then
        var page = Jsoup.parse(Files.readString(out.resolve("team").resolve(SiteAddresses.file(parent.getId()))));
        assertThat(page.select(".profile-roster tbody tr")).as("top drivers without a page").isNotEmpty();
        assertThat(page.select(".profile-roster a")).as("a driver without a page stays plain text").isEmpty();
        var rows = page.select(".career-seasons tbody tr");
        assertThat(rows).as("VRX A and VRX B each have a row").hasSize(2);
        assertThat(rows.select("a").eachAttr("href")).allMatch(href -> href.startsWith("../season/" + season.getId() + "/team/"))
                .doesNotHaveDuplicates();
        var names = teamRows.findAll().stream().filter(team -> team.getParentTeam() != null
                && team.getParentTeam().getId().equals(parent.getId())).map(org.ctc.domain.model.Team::getName).toList();
        assertThat(rows.eachText()).as("each row names its sub-team").allMatch(text -> names.stream().anyMatch(text::contains));
        int played = rows.stream().mapToInt(row -> Integer.parseInt(row.child(3).text())).sum();
        assertThat(played).as("the rows add up to the career's matches")
                .isEqualTo(teamStats.find(parent.getId(), StatsPeriod.of(null, List.of(season), false)).orElseThrow().played());
    }
}
