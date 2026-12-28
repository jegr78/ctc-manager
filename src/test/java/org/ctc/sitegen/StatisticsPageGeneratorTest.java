package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.ctc.domain.model.CarCategory;
import org.ctc.domain.model.Season;
import org.ctc.domain.service.RaceStatisticsService;
import org.ctc.domain.stats.RaceFact;
import org.ctc.domain.stats.WeatherKind;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

class StatisticsPageGeneratorTest {

    @TempDir Path root;

    private final RaceStatisticsService statistics = mock(RaceStatisticsService.class);
    private final SiteGeneratorService.GenerationResult result = new SiteGeneratorService.GenerationResult();
    private final List<String> asked = new ArrayList<>();
    private boolean missing;
    private final Season first = season("Test 2094", 2094, 1);
    private final Season second = season("Test 2095", 2095, 1);
    private final Season third = season("Test 2095 B", 2095, 2);

    @Test
    void givenNoPublishedSeason_whenGenerating_thenThePageSaysThatNothingWasRaced() throws IOException {
        // when
        generate(List.of(), List.of());

        // then
        var page = page(null);
        assertThat(page.select(".st-figures dd").eachText()).containsExactly("0", "0", "0", "0", "0");
        assertThat(page.text()).contains("No race has a result yet.");
        assertThat(page.select(".st-card")).isEmpty();
        assertThat(result.getPagesGenerated()).isEqualTo(1);
    }

    @Test
    void givenASingleRaceWithoutAnyDetail_whenGenerating_thenThePageStillCountsIt() throws IOException {
        // given
        var bare = new RaceFact(UUID.randomUUID(), first.getId(), UUID.randomUUID(), "Test day", "T-A vs T-B", null, null, null, null, null, null, List.of(), List.of());

        // when
        generate(List.of(first), List.of(bare));

        // then
        for (var page : List.of(page(null), page(first))) {
            assertThat(page.select(".st-figures dd").eachText()).containsExactly("1", "–", "0", "0", "0");
            assertThat(page.select(".st-leader, .st-heat, .st-mix, .st-donut, .st-best, .st-listing table")).isEmpty();
            assertThat(page.text()).contains("Not recorded for these races.").doesNotContain("NaN", "null", "Infinity");
        }
    }

    @Test
    void givenSeasons_whenGenerating_thenEachLinksTheOthersAndASharedYearCarriesTheNumber() throws IOException {
        // when
        generate(List.of(first, second, third), List.of(race(first, 1), race(second, 1), race(third, 1), race(third, 2)));

        // then
        var page = page(second);
        assertThat(page.select(".st-seasons a").eachText()).containsExactly("All seasons", third.title(), second.title(), first.title());
        assertThat(page.select(".st-seasons a[aria-current=page]").text()).isEqualTo(second.title());
        assertThat(page.select(".st-season option[selected]").text()).isEqualTo(second.title());
        assertThat(page.select(".st-season option").eachAttr("value")).containsExactlyElementsOf(page.select(".st-seasons a").eachAttr("href"))
                .startsWith("../../statistics.html", "../../season/" + third.getId() + "/statistics.html");
        assertThat(page.select(".st-mix-row > span").eachText()).containsExactly("2094", "2095 #1", "2095 #2");
        assertThat(page.select(".st-mix-row.st-other > span").eachText()).containsExactly("2094", "2095 #2");
        assertThat(page(null).select(".st-mix-row.st-other")).isEmpty();
        assertThat(page.select("title").text()).contains("Statistics · " + second.title());
        assertThat(page.select(".st-table tbody tr").eachText()).as("the chart as a table").containsExactly("2094 1", "2095 #1 1", "2095 #2 2");
        assertThat(result.getPagesGenerated()).isEqualTo(4);
    }

    @Test
    void givenManyCarsInFirstPlace_whenGenerating_thenThreeAreNamedAndSixPictured() throws IOException {
        // given
        var races = IntStream.rangeClosed(1, 12).mapToObj(number -> race(first, number)).toList();

        // when
        generate(List.of(first), races);

        // then
        var leader = page(first).selectFirst(".st-leader");
        assertThat(leader.select(".st-leader-name").text()).isEqualTo("12 cars share first place");
        assertThat(leader.select(".st-leader-races").text()).isEqualTo("1 race each");
        assertThat(leader.select(".st-note").text()).isEqualTo("Test Car 01, Test Car 02, Test Car 03 +9 more");
        assertThat(leader.select("img").eachAttr("alt")).containsExactly("Test Car 01", "Test Car 02", "Test Car 03", "Test Car 04", "Test Car 05", "Test Car 06");
        assertThat(leader.select("img").eachAttr("src")).startsWith("../../pictures/1.png");
        var makers = page(first).select(".st-card").stream().filter(card -> card.select("h3").text().equals("Manufacturers")).findFirst().orElseThrow();
        assertThat(makers.select("li")).hasSize(10);
        assertThat(makers.select(".st-rest").text()).isEqualTo("and 2 more");
        assertThat(makers.select("li.st-top-bar")).as("yellow marks every shared first place").hasSize(10);
        assertThat(page(first).select(".st-logo img")).as("the only track has no picture").isEmpty();
    }

    @Test
    void givenValues_whenGenerating_thenEveryChartStatesThemAsText() throws IOException {
        // given
        var races = new ArrayList<>(IntStream.rangeClosed(1, 5).mapToObj(number -> race(first, 1)).toList());
        races.add(race(first, 2));

        // when
        generate(List.of(first), races);

        // then
        var page = page(first);
        assertThat(page.select(".st-donut li").eachText()).containsExactly("Sunny 5 83%", "Cloudy 1 17%", "Rain 0 0%", "Changing 0 0%");
        assertThat(page.select(".st-donut circle").eachAttr("aria-label")).containsExactly("Sunny: 5 races, 83%", "Cloudy: 1 race, 17%");
        assertThat(page.select(".st-bars li").first().text()).isEqualTo("Gr.3 6");
        var teams = page.select(".st-heat-teams tbody tr");
        assertThat(teams.eachText()).containsExactly("T-A 83% 5/6 83% 5/6", "T-B 17% 1/6 17% 1/6");
        assertThat(teams.first().select("td").eachAttr("class")).containsOnly("st-top-value");
        assertThat(page.select(".st-heat").first().select("td.st-none .sr-only").eachText()).containsOnly("0");
        assertThat(page.select(".st-best tbody tr").text()).contains("Test_1", "6 wins", "20.0 points in 6 races", "T-A", "5 of 6 races won");
        assertThat(page.select("[data-tip]").eachAttr("data-tip")).contains("Gr.3: 6 races, 100%", "T-A, Gr.3: 5 of 6 races won", "Dawn, Rain: 0 races");
    }

    @Test
    void givenCarsAndTracks_whenGenerating_thenEachRowUnfoldsToItsRacesWithoutAScript() throws IOException {
        // given
        var races = List.of(race(first, 1), race(second, 1), race(second, 2));

        // when
        generate(List.of(first, second), races);

        // then
        var car = page(null).select("#cars + .st-listing .st-item").first();
        assertThat(car.select("summary").text()).isEqualTo("Test Car 01");
        assertThat(car.select("details a").eachText()).containsExactly("2094 · Test day · T-A vs T-B", "2095 · Test day · T-A vs T-B");
        assertThat(car.select("details a").attr("href")).isEqualTo("./season/" + first.getId() + "/matchday/" + races.getFirst().matchdayId() + ".html#race-"
                + races.getFirst().raceId());
        assertThat(car.select("> td").eachText().subList(1, 5)).containsExactly("Gr.3", "2", "67%", "Test_1 (2)");
        assertThat(car.attr("data-search")).isEqualTo("test car 01 gr.3");
        assertThat(car.hasAttr("hidden")).isFalse();
        assertThat(page(null).select(".st-tools").eachAttr("hidden")).hasSize(2);
        assertThat(page(second).select("#cars + .st-listing .st-item").eachText()).hasSize(2);
        assertThat(page(null).select("script:not([src])")).isEmpty();
    }

    @Test
    void givenSharesCloseToNothingOrEverything_whenGenerating_thenTheyDoNotReadAsNoneOrAll() throws IOException {
        // given
        var races = new ArrayList<>(IntStream.rangeClosed(1, 265).mapToObj(number -> race(first, 1)).toList());
        races.add(race(first, 2));

        // when
        generate(List.of(first), races);

        // then
        var page = page(first);
        assertThat(page.select("#cars + .st-listing .st-item").stream().map(row -> row.child(3).text())).containsExactly(">99%", "<1%");
        assertThat(page.select(".st-donut li").eachText()).containsExactly("Sunny 265 >99%", "Cloudy 1 <1%", "Rain 0 0%", "Changing 0 0%");
        assertThat(page.select(".st-heat-teams tbody tr").eachText()).containsExactly("T-A >99% 265/266 >99% 265/266", "T-B <1% 1/266 <1% 1/266");
        assertThat(page.select("[data-tip]").eachAttr("data-tip")).contains("Test Maker 02: 1 race, <1%");
    }

    @Test
    void givenMoreDriversWithTheLastFigure_whenGenerating_thenTheListSaysHowMany() throws IOException {
        // given
        var races = IntStream.rangeClosed(1, 7).mapToObj(number -> wonBy(race(first, number), "Test_" + number)).toList();

        // when
        generate(List.of(first), races);

        // then
        var wins = page(first).select(".st-tops .st-card").first();
        assertThat(wins.select("li")).hasSize(5);
        assertThat(wins.select(".st-rest").text()).isEqualTo("+2 more with 1");
        assertThat(page(first).select(".st-tops .st-card").last().select(".st-rest")).as("nobody drove a fastest lap").isEmpty();
        assertThat(page(first).select(".st-all a").attr("href")).isEqualTo("../../drivers.html");
    }

    @Test
    void givenRacesWithoutLaps_whenGenerating_thenTheFigureSaysHowManyStateThem() throws IOException {
        // given
        var minutes = race(second, 1);
        minutes = new RaceFact(minutes.raceId(), minutes.seasonId(), minutes.matchdayId(), minutes.matchday(), minutes.pairing(), minutes.car(), minutes.track(),
                null, minutes.weather(), minutes.timeOfDay(), minutes.mandatoryTyres(), minutes.sides(), minutes.starts());

        // when
        generate(List.of(first, second), List.of(race(first, 1), minutes));

        // then
        assertThat(page(null).select(".st-figures dd").eachText()).containsExactly("2", "10 in 1 of 2 races", "1", "1", "1");
        assertThat(page(first).select(".st-figures dd").eachText().get(1)).isEqualTo("10");
        assertThat(page(second).select(".st-figures dd").eachText().get(1)).isEqualTo("–");
    }

    @Test
    void givenAPictureThatCannotBeCopied_whenGenerating_thenItIsTriedOnceAndTheTileHasNone() throws IOException {
        // given
        missing = true;

        // when
        generate(List.of(first), List.of(race(first, 1)));

        // then
        assertThat(asked).containsExactly("1.png");
        assertThat(page(first).select(".st-leader").first().classNames()).contains("st-plain");
        assertThat(page(first).select(".st-leader img")).isEmpty();
    }

    @Test
    void givenADriverWithoutACareerPage_whenGenerating_thenOnlyTheSeasonPageLinksHim() throws IOException {
        // when
        generate(List.of(first), List.of(race(first, 1)));

        // then
        assertThat(page(null).select(".st-tops li a")).isEmpty();
        assertThat(page(null).select(".st-tops li").first().text()).isEqualTo("1 Test_1 1");
        assertThat(page(first).select(".st-tops li a").attr("href")).isEqualTo("../../season/" + first.getId() + "/driver/" + id("Test_1") + ".html");
    }

    @Test
    void givenTheCurrentSeason_whenGenerating_thenItsPageKeepsTheSeasonNavigationAndTheMenuMarksOnlyTheStatistics() throws IOException {
        // when
        generate(List.of(first, second, third), List.of(race(third, 1)));

        // then
        assertThat(page(third).select(".nav-links a[aria-current], .nav-links .nav-link-active").eachText()).containsExactly("Statistics");
        assertThat(page(third).select(".subnav a").eachText()).contains("Standings", "Matchdays").endsWith("Statistics").doesNotContain("Playoff");
        assertThat(page(third).select(".subnav a[aria-current=page]").text()).isEqualTo("Statistics");
        assertThat(page(second).select(".subnav a").eachText()).endsWith("Playoff", "Statistics");
        assertThat(page(third).select(".breadcrumb").text()).isEqualTo("Home > " + third.title() + " > Statistics");
        assertThat(page(null).select(".subnav")).isEmpty();
    }

    private void generate(List<Season> seasons, List<RaceFact> races) throws IOException {
        given(statistics.races(any(), any(), any())).willReturn(races);
        var resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        var engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        new StatisticsPageGenerator(new TemplateWriter(engine), statistics, new MatchdayTitles())
                .generate(root, seasons, Set.of(second.getId()), Set.of(), url -> {
                    asked.add(url);
                    return missing ? null : "pictures/" + url;
                }, third.getId().toString(), third.title(), result);
    }

    private Document page(Season season) throws IOException {
        return Jsoup.parse(Files.readString(root.resolve(season == null ? "statistics.html" : "season/" + season.getId() + "/statistics.html")));
    }

    /** Race {@code number} drives car {@code number}; an even one is cloudy and won by the second team. */
    private static RaceFact race(Season season, int number) {
        String name = "Test Car %02d".formatted(number);
        boolean even = number % 2 == 0;
        return new RaceFact(UUID.randomUUID(), season.getId(), UUID.randomUUID(), "Test day", "T-A vs T-B",
                new RaceFact.Car(id(name), name, "Test Maker %02d".formatted(number), CarCategory.GR_3, number + ".png"),
                new RaceFact.Track(id("ring"), "Test Ring", "Testland", null), 10, even ? WeatherKind.CLOUDY : WeatherKind.SUNNY, "Dawn", "",
                List.of(side("T-A", !even), side("T-B", even)), List.of(new RaceFact.Start(id("Test_1"), "Test_1", true, true, false, 20)));
    }

    private static RaceFact wonBy(RaceFact race, String driver) {
        return new RaceFact(race.raceId(), race.seasonId(), race.matchdayId(), race.matchday(), race.pairing(), race.car(), race.track(), race.laps(), race.weather(),
                race.timeOfDay(), race.mandatoryTyres(), race.sides(), List.of(new RaceFact.Start(id(driver), driver, true, true, false, 20)));
    }

    private static RaceFact.Side side(String team, boolean won) { return new RaceFact.Side(id(team), team, id(team), team, won); }

    private static UUID id(String name) { return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)); }

    private static Season season(String name, int year, int number) {
        var season = new Season(name, year, number);
        season.setId(UUID.randomUUID());
        return season;
    }
}
