package org.ctc.domain.stats;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.ctc.domain.model.CarCategory;
import org.junit.jupiter.api.Test;

class RaceStatisticsTest {

    private static final UUID SEASON = UUID.randomUUID();
    private static final RaceFact.Car GR3 = car("Test Alpha GT", "Test Alpha", CarCategory.GR_3);
    private static final RaceFact.Car GR4 = car("Test Bravo GT4", "Test Bravo", CarCategory.GR_4);
    private static final RaceFact.Track RING = new RaceFact.Track(UUID.randomUUID(), "Test Ring", "Testland", null);

    @Test
    void givenNoRace_whenCounted_thenEveryFigureIsEmpty() {
        // when
        var figures = new RaceStatistics(List.of(), true);

        // then
        assertThat(List.of(figures.races(), figures.laps(), figures.drivers(), figures.cars().total(), figures.cars().most())).containsOnly(0);
        assertThat(figures.cars().leaders()).isEmpty();
        assertThat(figures.teams()).isEmpty();
        assertThat(figures.bestByCategory()).isEmpty();
        assertThat(figures.top(RaceStatistics.Driver::wins)).isEmpty();
        assertThat(figures.carUsage()).isEmpty();
    }

    @Test
    void givenARaceWithoutCarTrackAndSettings_whenCounted_thenOnlyTheMissingValuesAreLeftOut() {
        // given
        var bare = new RaceFact(UUID.randomUUID(), SEASON, UUID.randomUUID(), "Test day", "T-A vs T-B", null, null, null, null, null, null,
                List.of(), List.of(start("Test_1", true, 20)));

        // when
        var figures = new RaceStatistics(List.of(bare, race(GR3, start("Test_1", false, 10))), true);

        // then
        assertThat(figures.races()).isEqualTo(2);
        assertThat(figures.laps()).isEqualTo(12);
        assertThat(figures.racesWithLaps()).isEqualTo(1);
        assertThat(figures.cars().total()).isEqualTo(1);
        assertThat(figures.tracks().total()).isEqualTo(1);
        assertThat(figures.manufacturers().total()).isEqualTo(1);
        assertThat(figures.countries().total()).isEqualTo(1);
        assertThat(figures.weather().total()).isEqualTo(1);
        assertThat(figures.conditions().total()).isEqualTo(1);
        assertThat(figures.mandatoryTyres().total()).isEqualTo(1);
        assertThat(figures.top(RaceStatistics.Driver::wins)).singleElement().extracting(RaceStatistics.Ranked::value).isEqualTo(1);
    }

    @Test
    void givenValuesWithEqualCounts_whenRanked_thenTheySortByNameAndShareTheFirstPlace() {
        // given
        var other = car("Test Aero", "Test Alpha", CarCategory.GR_1);

        // when
        var figures = new RaceStatistics(List.of(race(GR4), race(GR3), race(other), race(GR3), race(other)), true);

        // then
        assertThat(figures.cars().counts()).extracting(count -> count.value().name()).containsExactly("Test Aero", "Test Alpha GT", "Test Bravo GT4");
        assertThat(figures.cars().leaders()).containsExactly(other, GR3);
        assertThat(figures.cars().most()).isEqualTo(2);
        assertThat(figures.manufacturers().leaders()).containsExactly("Test Alpha");
        assertThat(figures.racedCategories()).containsExactly(CarCategory.GR_1, CarCategory.GR_3, CarCategory.GR_4);
    }

    @Test
    void givenDriversWithTheSameFigure_whenRanked_thenTheyShareARankAndOnlyFiveAreListed() {
        // given
        var races = new ArrayList<RaceFact>();
        for (var winner : List.of("Test_b", "Test_b", "Test_A", "Test_A", "Test_c", "Test_d", "Test_e", "Test_f")) races.add(race(GR3, start(winner, true, 1)));
        races.add(race(GR3, start("Test_none", false, 1)));

        // when
        var top = new RaceStatistics(races, true).top(RaceStatistics.Driver::wins);

        // then
        assertThat(top).extracting(entry -> entry.rank() + " " + entry.driver().psnId() + " " + entry.value())
                .containsExactly("1 Test_A 2", "1 Test_b 2", "3 Test_c 1", "3 Test_d 1", "3 Test_e 1");
        assertThat(new RaceStatistics(races, true).leftOutOfTop(RaceStatistics.Driver::wins)).as("Test_f shares the last figure").isEqualTo(1);
        assertThat(new RaceStatistics(races.subList(0, 7), true).leftOutOfTop(RaceStatistics.Driver::wins)).isZero();
        assertThat(new RaceStatistics(races.subList(0, 2), true).leftOutOfTop(RaceStatistics.Driver::wins)).isZero();
    }

    @Test
    void givenFewerThanFiveRaces_whenLookingForTheBestAverage_thenTheDriverDoesNotCount() {
        // given
        var races = new ArrayList<>(repeat(4, race(GR3, start("Test_fast", true, 25))));
        races.addAll(repeat(4, race(GR3, start("Test_steady", false, 10))));

        // when / then
        assertThat(best(races).bestAverage()).isEmpty();
        assertThat(best(races).mostWins()).extracting(RaceStatistics.Driver::psnId).containsExactly("Test_fast");

        // when
        races.add(race(GR3, start("Test_steady", false, 15)));

        // then
        assertThat(best(races).bestAverage()).singleElement().satisfies(driver -> {
            assertThat(driver.psnId()).isEqualTo("Test_steady");
            assertThat(driver.average()).isEqualTo(11);
        });
    }

    @Test
    void givenRacesOfAnotherCategory_whenLookingForTheBest_thenTheyDoNotCount() {
        // given
        var races = new ArrayList<>(repeat(4, race(GR3, start("Test_1", true, 25), won("T-A"), lost("T-B"))));
        races.add(race(GR4, start("Test_1", true, 25), won("T-A"), lost("T-B")));

        // when
        var best = best(races);

        // then
        assertThat(best.bestAverage()).isEmpty();
        assertThat(best.strongestTeams()).isEmpty();
        assertThat(best.mostWins()).singleElement().extracting(RaceStatistics.Driver::wins).isEqualTo(4);
    }

    @Test
    void givenATeamWithLessThanHalfOfItsRacesWon_whenLookingForTheStrongest_thenNobodyIsNamed() {
        // given
        var races = new ArrayList<>(repeat(2, race(GR3, null, won("T-A"), lost("T-B"))));
        races.addAll(repeat(3, race(GR3, null, lost("T-A"), won("T-C"))));

        // when / then
        assertThat(best(races).strongestTeams()).as("2 of 5, and 3 of 3 are too few races").isEmpty();

        // when
        races.add(race(GR3, null, won("T-A"), lost("T-B")));

        // then
        assertThat(best(races).strongestTeams()).as("3 of 6 is half").extracting(RaceStatistics.Team::name).containsExactly("T-A");
    }

    @Test
    void givenTheSameShareOfWonRaces_whenLookingForTheStrongest_thenMoreRacesDecideAndAnEqualNumberIsShared() {
        // given
        var races = new ArrayList<>(repeat(5, race(GR3, null, won("T-A"), lost("T-X"))));
        races.addAll(repeat(6, race(GR3, null, won("T-B"), lost("T-Y"))));

        // when / then
        assertThat(best(races).strongestTeams()).extracting(RaceStatistics.Team::name).containsExactly("T-B");
        assertThat(new RaceStatistics(races, true).bestShare(RaceStatistics.Team::all)).isEqualTo(1);

        // when
        races.add(race(GR3, null, won("T-A"), lost("T-X")));

        // then
        assertThat(best(races).strongestTeams()).extracting(RaceStatistics.Team::name).containsExactly("T-A", "T-B");
    }

    @Test
    void givenATiedRace_whenCounted_thenBothTeamsHaveARaceAndNobodyAWin() {
        // when
        var figures = new RaceStatistics(List.of(race(GR3, null, lost("T-A"), lost("T-B"))), true);

        // then
        assertThat(figures.teams()).extracting(RaceStatistics.Team::all).containsOnly(new RaceStatistics.Won(0, 1));
        assertThat(figures.bestShare(RaceStatistics.Team::all)).isEqualTo(-1);
    }

    @Test
    void givenSubTeams_whenCounted_thenOnlySeveralSeasonsRollThemUpToTheParent() {
        // given
        var parent = UUID.randomUUID();
        var first = new RaceFact.Side(UUID.randomUUID(), "T-P 1", parent, "T-P", true);
        var second = new RaceFact.Side(UUID.randomUUID(), "T-P 2", parent, "T-P", false);
        var races = List.of(race(GR3, null, first, lost("T-B")), race(GR3, null, first, second));

        // when / then
        assertThat(new RaceStatistics(races, false).teams()).extracting(team -> team.name() + " " + team.all().won() + "/" + team.all().races())
                .containsExactly("T-P 1 2/2", "T-B 0/1", "T-P 2 0/1");
        assertThat(new RaceStatistics(races, true).teams()).as("both sides count, as in the alltime standings")
                .extracting(team -> team.name() + " " + team.all().won() + "/" + team.all().races()).containsExactly("T-P 2/3", "T-B 0/1");
    }

    @Test
    void givenDriversWinningWithACar_whenListed_thenOnlyThoseWithTwoWinsAreNamedAndTiesAreShared() {
        // given
        var races = new ArrayList<>(List.of(race(GR3, start("Test_1", true, 1)), race(GR3, start("Test_2", true, 1)), race(GR3, start("Test_1", false, 1))));

        // when / then
        assertThat(new RaceStatistics(races, true).carUsage()).singleElement().satisfies(usage -> {
            assertThat(usage.races()).hasSize(3);
            assertThat(usage.mostWins()).as("one win each").isEmpty();
        });

        // when
        races.addAll(List.of(race(GR3, start("Test_2", true, 1)), race(GR3, start("Test_1", true, 1)), race(GR4, start("Test_1", true, 1))));

        // then
        assertThat(new RaceStatistics(races, true).carUsage().getFirst().mostWins()).extracting(RaceStatistics.Driver::psnId).containsExactly("Test_1", "Test_2");
        assertThat(new RaceStatistics(races, true).trackUsage().getFirst().mostWins()).extracting(RaceStatistics.Driver::psnId).containsExactly("Test_1");
    }

    private static RaceStatistics.CategoryBest best(List<RaceFact> races) {
        return new RaceStatistics(races, true).bestByCategory().getFirst();
    }

    private static List<RaceFact> repeat(int times, RaceFact race) {
        return IntStream.range(0, times).mapToObj(index -> race).toList();
    }

    private static RaceFact race(RaceFact.Car car, RaceFact.Start start, RaceFact.Side... sides) {
        return new RaceFact(UUID.randomUUID(), SEASON, UUID.randomUUID(), "Test day", "T-A vs T-B", car, RING, 12, WeatherKind.SUNNY, "Dawn", "RS",
                Arrays.asList(sides), start == null ? List.of() : List.of(start));
    }

    private static RaceFact race(RaceFact.Car car) { return race(car, null); }

    private static RaceFact.Side won(String team) { return side(team, true); }

    private static RaceFact.Side lost(String team) { return side(team, false); }

    private static RaceFact.Side side(String team, boolean won) { return new RaceFact.Side(id(team), team, id(team), team, won); }

    private static RaceFact.Start start(String driver, boolean won, int points) { return new RaceFact.Start(id(driver), driver, won, false, false, points); }

    private static RaceFact.Car car(String name, String maker, CarCategory category) { return new RaceFact.Car(id(name), name, maker, category, null); }

    private static UUID id(String name) { return UUID.nameUUIDFromBytes(name.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
}
