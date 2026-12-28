package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import jakarta.persistence.EntityManagerFactory;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.CarCategory;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.stats.RaceFact;
import org.ctc.domain.stats.RaceStatistics;
import org.ctc.domain.stats.StatsPeriod;
import org.ctc.domain.stats.WeatherKind;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.ctc.testsupport.StatisticsFixture;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@Tag("integration")
class RaceStatisticsServiceIT {

	@Autowired private RaceStatisticsService service;
	@Autowired private DriverStatsService drivers;
	@Autowired private org.ctc.domain.repository.SeasonRepository seasons;
	@Autowired private StatisticsFixture fixtures;
	@Autowired private TestHelper helper;
	@Autowired private TransactionTemplate transactions;
	@Autowired private EntityManagerFactory entityManagerFactory;
	private StatisticsFixture.Fixture fixture;

	@BeforeEach
	void create() { fixture = fixtures.create(null); }

	@AfterEach
	void delete() { helper.deleteCreated(); }

	@Test
	void givenWalkoversAndOpenRaces_whenRead_thenOnlyRacedOnesCountInTheirOrder() {
		// when
		var races = races();

		// then
		assertThat(races).hasSize(15);
		assertThat(races).extracting(RaceFact::seasonId).startsWith(fixture.earlier().getId(), fixture.later().getId()).doesNotContain(fixture.empty().getId());
		assertThat(races.get(1).matchday()).isEqualTo("Test day 1");
		assertThat(races.getLast().raceId()).as("the playoff follows the regular season").isEqualTo(fixture.playoffRace().getId());
		assertThat(races).extracting(race -> race.car().name()).doesNotContainAnyElementsOf(fixture.uncounted());
		assertThat(service.races(List.of(), Matchday::getLabel, List.of())).isEmpty();
	}

	@Test
	void givenARace_whenRead_thenItsSettingsAreStatedAndMissingOnesAreNull() {
		// when
		var races = races();

		// then
		var second = races.get(2);
		assertThat(second.weather()).isEqualTo(WeatherKind.RAIN);
		assertThat(second.timeOfDay()).as("the known spelling").isEqualTo("NIGHT");
		assertThat(second.mandatoryTyres()).isEmpty();
		assertThat(second.laps()).isEqualTo(10);
		assertThat(second.pairing()).isEqualTo(fixture.alpha().getShortName() + " vs " + fixture.bravo().getShortName());
		assertThat(races.get(1).mandatoryTyres()).isEqualTo("RS + RM");
		assertThat(races.getFirst().laps()).as("a distance in minutes has no laps").isNull();
		assertThat(races.getLast()).extracting(RaceFact::weather, RaceFact::timeOfDay, RaceFact::mandatoryTyres, RaceFact::laps)
				.containsOnlyNulls();
	}

	@Test
	void givenAPenalty_whenRead_thenTheOfficialScoreDecidesTheRace() {
		// when
		var penalised = races().stream().filter(race -> race.raceId().equals(fixture.penalised().getId())).findFirst().orElseThrow();

		// then
		assertThat(penalised.sides()).extracting(RaceFact.Side::team, RaceFact.Side::won)
				.containsExactly(tuple(fixture.alpha().getShortName(), false),
						tuple(fixture.bravo().getShortName(), true));
		var teams = new RaceStatistics(races(), true).teams();
		assertThat(teams).extracting(team -> team.name() + " " + team.all().won() + "/" + team.all().races())
				.containsExactly(fixture.alpha().getShortName() + " 9/15", fixture.bravoParent().getShortName() + " 6/15");
		assertThat(teams.getFirst().in(CarCategory.GR_3)).isEqualTo(new RaceStatistics.Won(7, 9));
	}

	@Test
	void givenATeamReplacedDuringTheSeason_whenRead_thenItsRacesCountForTheSuccessor() {
		// given
		var successor = transactions.execute(status -> {
			var team = helper.createTeam("Test Charlie " + fixture.id(), "T-C" + fixture.id());
			var season = seasons.findById(fixture.later().getId()).orElseThrow();
			season.addTeam(team);
			var entries = seasons.saveAndFlush(season).getSeasonTeams();
			var entry = entries.stream().filter(row -> row.getTeam().getId().equals(team.getId())).findFirst().orElseThrow();
			entries.stream().filter(row -> row.getTeam().getId().equals(fixture.alpha().getId())).findFirst().orElseThrow().setSuccessor(entry);
			return team;
		});

		// when
		var teams = new RaceStatistics(races(), true).teams();

		// then
		assertThat(teams).extracting(team -> team.name() + " " + team.all().won() + "/" + team.all().races())
				.containsExactly(successor.getShortName() + " 9/14", fixture.bravoParent().getShortName() + " 6/15", fixture.alpha().getShortName() + " 0/1");
	}

	@Test
	void whenRead_thenDriversHaveTheFiguresOfTheirProfiles() {
		// given
		var all = List.of(fixture.earlier(), fixture.later());

		for (boolean alltime : new boolean[] {true, false}) {
			// when
			var races = races().stream().filter(race -> alltime || race.seasonId().equals(fixture.later().getId())).toList();
			var expected = transactions.execute(status -> drivers.ranked(StatsPeriod.of(alltime ? null : fixture.later(), all, false)));

			// then
			var top = new RaceStatistics(races, alltime).top(RaceStatistics.Driver::points);
			assertThat(top).hasSize(4).allSatisfy(entry -> {
				var profile = expected.get(entry.driver().id());
				assertThat(List.of(entry.driver().wins(), entry.driver().poles(), entry.driver().fastestLaps(), entry.driver().races(), entry.driver().points()))
						.isEqualTo(List.of(profile.wins(), profile.poles(), profile.fastestLaps(), profile.races(), profile.points()));
			});
		}
	}

	@Test
	void givenRetiredDisqualifiedAndAbsentDrivers_whenRead_thenTheyCountAsInTheProfiles() {
		// given
		fixtures.addIncidentsAndSwappedSides(fixture);

		// when
		var races = races().stream().filter(race -> race.seasonId().equals(fixture.earlier().getId())).toList();
		var expected = transactions.execute(status -> drivers.ranked(StatsPeriod.of(fixture.earlier(), List.of(fixture.earlier()), false)));

		// then
		assertThat(races).hasSize(3);
		var incidents = races.get(1);
		assertThat(incidents.starts()).extracting(RaceFact.Start::psnId, RaceFact.Start::won, RaceFact.Start::fastestLap)
				.containsExactlyInAnyOrder(tuple(psnId(1), false, false), tuple(psnId(3), true, false), tuple(psnId(2), false, true));
		assertThat(incidents.starts()).as("the pole of a driver who did not start").noneMatch(RaceFact.Start::pole);
		assertThat(figures(races)).containsExactlyInAnyOrder(psnId(1) + " 3 races, 1 wins, 2 poles, 0 fastest laps, 37 points",
				psnId(2) + " 3 races, 0 wins, 0 poles, 1 fastest laps, 28 points", psnId(3) + " 3 races, 2 wins, 0 poles, 0 fastest laps, 57 points",
				psnId(4) + " 2 races, 0 wins, 0 poles, 2 fastest laps, 26 points");
		assertThat(new RaceStatistics(races, false).top(RaceStatistics.Driver::races)).allSatisfy(entry -> {
			var profile = expected.get(entry.driver().id());
			assertThat(List.of(entry.driver().wins(), entry.driver().poles(), entry.driver().fastestLaps(), entry.driver().races(), entry.driver().points()))
					.isEqualTo(List.of(profile.wins(), profile.poles(), profile.fastestLaps(), profile.races(), profile.points()));
		});
	}

	@Test
	void givenSwappedSides_whenRead_thenTheScoreStaysWithItsTeam() {
		// given
		fixtures.addIncidentsAndSwappedSides(fixture);

		// when
		var swapped = races().stream().filter(race -> race.seasonId().equals(fixture.earlier().getId())).toList().getLast();

		// then
		assertThat(swapped.pairing()).isEqualTo(fixture.bravo().getShortName() + " vs " + fixture.alpha().getShortName());
		assertThat(swapped.sides()).extracting(RaceFact.Side::team, RaceFact.Side::won)
				.containsExactly(tuple(fixture.bravo().getShortName(), false), tuple(fixture.alpha().getShortName(), true));
	}

	private String psnId(int number) { return fixture.drivers().get(number - 1).getPsnId(); }

	private static List<String> figures(List<RaceFact> races) {
		return new RaceStatistics(races, false).top(RaceStatistics.Driver::races).stream().map(RaceStatistics.Ranked::driver).map(driver -> driver.psnId() + " "
				+ driver.races() + " races, " + driver.wins() + " wins, " + driver.poles() + " poles, " + driver.fastestLaps() + " fastest laps, " + driver.points()
				+ " points").toList();
	}

	@Test
	void givenManyRaces_whenRead_thenTheNumberOfStatementsDoesNotGrowWithThem() {
		// given
		var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
		boolean enabled = statistics.isStatisticsEnabled();
		statistics.setStatisticsEnabled(true);
		try {
			// when
			long one = statements(statistics, fixture.earlier().getId());
			long many = statements(statistics, fixture.later().getId());

			// then
			assertThat(many).as("14 races instead of 1").isEqualTo(one);
		} finally {
			statistics.setStatisticsEnabled(enabled);
		}
	}

	@ParameterizedTest
	@CsvSource({"none,''", "' None ',''", "'RS, RM','RS + RM'", "'RH, RS','RS + RH'", "Soft,RS", "'RS, RS','RS, RS'", "Slicks,Slicks"})
	void givenStoredTyres_whenRead_thenKnownOnesAreSortedAndOthersStay(String stored, String shown) {
		assertThat(RaceStatisticsService.tyres(stored)).isEqualTo(shown);
	}

	private long statements(org.hibernate.stat.Statistics statistics, UUID seasonId) {
		return transactions.execute(status -> {
			var season = seasons.findById(seasonId).orElseThrow();
			statistics.clear();
			service.races(List.of(season), Matchday::getLabel, List.of());
			return statistics.getPrepareStatementCount();
		});
	}

	private List<RaceFact> races() {
		return service.races(List.of(fixture.later(), fixture.earlier(), fixture.empty()), Matchday::getLabel, List.of("NIGHT", "DAWN"));
	}
}
