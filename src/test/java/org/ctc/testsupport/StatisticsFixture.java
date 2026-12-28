package org.ctc.testsupport;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.ctc.TestHelper;
import org.ctc.domain.model.Car;
import org.ctc.domain.model.CarCategory;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceDistanceUnit;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceOutcome;
import org.ctc.domain.model.RacePenaltyRevision;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.RaceSettings;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.Track;
import org.ctc.domain.repository.CarRepository;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RacePenaltyRevisionRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TrackRepository;
import org.ctc.domain.service.PlayoffService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Three committed seasons for the public statistics, Alpha against Bravo, a sub-team, in every race. The later one has
 * 14 races that count: Alpha wins races 1 to 8 and the playoff race, Bravo races 9 to 12 and, through a penalty, race 13,
 * which drives car and track 1 again. Its walkover and its race without a result do not count. The earlier one has one
 * race over minutes, won by Bravo, the empty one none.
 */
@Component
@RequiredArgsConstructor
public class StatisticsFixture {

	public static final int CARS = 12;
	private static final int[] POINTS = {20, 17, 14, 12};
	private static final List<String> WEATHER = List.of("Preset S01", "Preset C02", "Preset R03", "Custom S01; C02; ?; S01; S01; S01", "Preset S04");

	private final TestHelper helper;
	private final TransactionTemplate transactions;
	private final SeasonRepository seasons;
	private final PhaseTeamRepository phaseTeams;
	private final RaceRepository races;
	private final RaceResultRepository results;
	private final RaceLineupRepository lineups;
	private final RacePenaltyRevisionRepository penalties;
	private final PlayoffMatchupRepository matchups;
	private final PlayoffService playoffs;
	private final CarRepository cars;
	private final TrackRepository tracks;

	/** {@code drivers} are two of Alpha and two of Bravo; {@code uncounted} names what must not reach the page. */
	public record Fixture(String id, Season earlier, Season later, Season empty, Team alpha, Team bravoParent, Team bravo, List<Driver> drivers,
	                      List<Car> cars, List<Track> tracks, Race penalised, Race playoffRace, List<String> uncounted) {
	}

	/** Commits the seasons; {@code picture} becomes the image of car 1. {@link TestHelper#deleteCreated()} removes them. */
	public Fixture create(String picture) {
		return transactions.execute(status -> {
			var id = UUID.randomUUID().toString().substring(0, 6);
			var alpha = helper.createTeam("Test Alpha " + id, "T-A" + id);
			var bravoParent = helper.createTeam("Test Bravo " + id, "T-B" + id);
			var bravo = helper.createSubTeam("Test Bravo Two " + id, "T-B2" + id, bravoParent);
			var drivers = IntStream.rangeClosed(1, 4).mapToObj(number -> helper.createDriver("Test_Stat_" + id + "_" + number, "Test driver " + number)).toList();
			var garage = IntStream.rangeClosed(1, CARS).mapToObj(number -> car("Test Maker " + id, "Car %02d".formatted(number),
					number <= 6 ? CarCategory.GR_3 : number < CARS ? CarCategory.GR_4 : null, number == 1 ? picture : null)).toList();
			var circuits = IntStream.rangeClosed(1, CARS).mapToObj(number -> track("Test Ring %s %02d".formatted(id, number))).toList();

			var earlier = season("Test_Statistics_Early_" + id, 2097, alpha, bravo, drivers);
			earlier.setRaceDistanceUnit(RaceDistanceUnit.MINUTES);
			settle(race(earlier, 1, alpha, bravo, garage.get(1), circuits.getFirst()), alpha, bravo, drivers, false);

			var later = season("Test_Statistics_" + id, 2098, alpha, bravo, drivers);
			for (int number = 1; number <= CARS; number++) {
				settle(race(later, number, alpha, bravo, garage.get(number - 1), circuits.get(number - 1)), alpha, bravo, drivers, number <= 8);
			}
			var penalised = settle(race(later, 13, alpha, bravo, garage.getFirst(), circuits.getFirst()), alpha, bravo, drivers, true);
			penalties.save(new RacePenaltyRevision(penalised, 1, 10, 0, 34, 29, "Test penalty", "test", "a".repeat(64)));
			var forfeited = race(later, 14, alpha, bravo, car("Test Maker " + id, "Forfeited", CarCategory.GR_1, null), circuits.getFirst());
			forfeited.getMatch().setWalkoverTeam(bravo);
			settle(forfeited, alpha, bravo, drivers, true);
			race(later, 15, alpha, bravo, car("Test Maker " + id, "Private", CarCategory.GR_1, null), circuits.getFirst());

			var matchup = helper.createPlayoffInPhase(later, "Test Playoff " + id, 2).getRounds().getFirst().getMatchups().getFirst();
			matchup.setTeam1(alpha);
			matchup.setTeam2(bravo);
			matchups.save(matchup);
			var last = playoffs.addRaceToMatchup(matchup.getId(), null, null, Instant.parse("2098-12-01T20:00:00Z"));
			last.setCar(garage.getFirst());
			last.setTrack(circuits.get(1));
			settle(last, alpha, bravo, drivers, true);

			var empty = season("Test_Statistics_Empty_" + id, 2099, alpha, bravo, drivers);
			return new Fixture(id, earlier, later, empty, alpha, bravoParent, bravo, drivers, garage, circuits, penalised, last,
					List.of("Test Maker " + id + " Forfeited", "Test Maker " + id + " Private"));
		});
	}

	/**
	 * Adds two races to the earlier season. In the first the winner, driver 1, is disqualified, so driver 3 moves up; driver
	 * 2 retires with the fastest lap and driver 4 does not start. The second has the sides swapped and
	 * is won by Alpha.
	 */
	public void addIncidentsAndSwappedSides(Fixture fixture) {
		transactions.executeWithoutResult(status -> {
			var season = seasons.findById(fixture.earlier().getId()).orElseThrow();
			var car = fixture.cars().get(2);
			var track = fixture.tracks().get(2);
			var incidents = race(season, 2, fixture.alpha(), fixture.bravo(), car, track);
			result(incidents, fixture.alpha(), fixture.drivers().getFirst(), 1, 2, 0, RaceOutcome.FINISHED).setDisqualified(true);
			result(incidents, fixture.bravo(), fixture.drivers().get(2), 2, 3, 20, RaceOutcome.FINISHED);
			result(incidents, fixture.alpha(), fixture.drivers().get(1), 3, 4, 2, RaceOutcome.DNF).setFastestLap(true);
			result(incidents, fixture.bravo(), fixture.drivers().getLast(), 0, 0, 0, RaceOutcome.DNS);
			var swapped = race(season, 3, fixture.alpha(), fixture.bravo(), car, track);
			swapped.setHomeTeamOverride(fixture.bravo());
			swapped.setAwayTeamOverride(fixture.alpha());
			settle(swapped, fixture.alpha(), fixture.bravo(), fixture.drivers(), true);
		});
	}

	private RaceResult result(Race race, Team team, Driver driver, int position, int qualifying, int points, RaceOutcome outcome) {
		lineups.save(new RaceLineup(race, driver, team));
		var result = new RaceResult(race, driver, position, qualifying, false);
		result.setPointsTotal(points);
		result.setOutcome(outcome);
		race.getResults().add(results.save(result));
		return result;
	}

	private Season season(String name, int year, Team alpha, Team bravo, List<Driver> drivers) {
		var season = helper.createSeason(name, year, 1);
		var field = List.of(alpha, bravo);
		field.forEach(season::addTeam);
		var saved = seasons.save(season);
		field.forEach(team -> phaseTeams.save(new PhaseTeam(saved.getPhases().getFirst(), team)));
		for (int index = 0; index < drivers.size(); index++) helper.createSeasonDriver(saved, drivers.get(index), index < 2 ? alpha : bravo);
		return saved;
	}

	private Race race(Season season, int number, Team alpha, Team bravo, Car car, Track track) {
		var day = helper.createMatchdayInRegularPhase(season, "Test day " + number, number);
		Match match = helper.createMatch(day, alpha, bravo);
		var race = helper.createRace(day, match);
		race.setCar(car);
		race.setTrack(track);
		race.setDateTime(Instant.parse("2098-01-01T20:00:00Z").plusSeconds(604_800L * number));
		var settings = new RaceSettings(race);
		settings.setNumberOfLaps(10);
		settings.setWeather(WEATHER.get(number % WEATHER.size()));
		settings.setTimeOfDay(number == 5 ? "Test noon" : number % 2 == 0 ? "Night" : "Dawn");
		settings.setMandatoryTyres(number % 2 == 0 ? "None" : "RS, RM");
		race.setSettings(settings);
		return races.save(race);
	}

	/** Drivers 1 and 3 fight for the win, driver 1 has the pole and driver 4 the fastest lap. */
	private Race settle(Race race, Team alpha, Team bravo, List<Driver> drivers, boolean alphaWins) {
		int[] order = alphaWins ? new int[] {0, 2, 1, 3} : new int[] {2, 0, 3, 1};
		for (int position = 1; position <= order.length; position++) {
			int number = order[position - 1];
			lineups.save(new RaceLineup(race, drivers.get(number), number < 2 ? alpha : bravo));
			var result = new RaceResult(race, drivers.get(number), position, number + 1, number == 3);
			result.setPointsTotal(POINTS[position - 1]);
			race.getResults().add(results.save(result));
		}
		return race;
	}

	private Car car(String maker, String name, CarCategory category, String picture) {
		var car = new Car(maker, name);
		car.setCategory(category);
		car.setImageUrl(picture);
		return helper.created(cars.save(car));
	}

	private Track track(String name) {
		return helper.created(tracks.save(new Track(name, "Testland")));
	}
}
