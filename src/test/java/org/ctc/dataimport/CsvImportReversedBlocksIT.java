package org.ctc.dataimport;

import jakarta.persistence.EntityManager;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.admin.service.HomeSideSwapService;
import org.ctc.dataimport.exception.ImportRejectedException;
import org.ctc.domain.model.AttachmentType;
import org.ctc.domain.model.Car;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceAttachment;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.Track;
import org.ctc.domain.repository.CarRepository;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TrackRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Imports scorecards whose team blocks come in A/B and B/A order and checks that they form one
 * pairing whose legs keep their orientation.
 */
@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class CsvImportReversedBlocksIT {

	@Autowired CsvImportService csvImportService;
	@Autowired TestHelper testHelper;
	@Autowired org.ctc.domain.service.RecordedIncidentService recordedIncidents;
	@Autowired SeasonRepository seasonRepository;
	@Autowired MatchRepository matchRepository;
	@Autowired RaceRepository raceRepository;
	@Autowired EntityManager entityManager;

	@Autowired HomeSideSwapService swaps;
	@Autowired TrackRepository tracks;
	@Autowired CarRepository cars;

	private static final Instant RACED = Instant.parse("2031-02-03T20:00:00Z");

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private Season season;
	private Matchday matchday;
	private Track track;
	private Car car;
	private Team alpha;
	private Team bravo;
	private Driver alphaDriver;
	private Driver bravoDriver;

	@BeforeEach
	void createSeasonWithTwoTeams() {
		season = testHelper.createSeason("Test_Reversed_" + id);
		alpha = testHelper.createTeam("Test Reversed Alpha " + id, "Test_RVA_" + id);
		bravo = testHelper.createTeam("Test Reversed Bravo " + id, "Test_RVB_" + id);
		season.addTeam(alpha);
		season.addTeam(bravo);
		seasonRepository.save(season);
		track = tracks.save(new Track("Test reversed track " + id));
		car = cars.save(new Car("Test reversed", "Car " + id));
		season.getTracks().add(track);
		season.getCars().add(car);
		seasonRepository.save(season);
		matchday = testHelper.createMatchdayInRegularPhase(season, "Test_Reversed MD " + id, 1);
		alphaDriver = testHelper.createDriver("Test_Reversed_" + id + "_A", "Test Reversed Alpha Driver");
		bravoDriver = testHelper.createDriver("Test_Reversed_" + id + "_B", "Test Reversed Bravo Driver");
		testHelper.createSeasonDriver(season, alphaDriver, alpha);
		testHelper.createSeasonDriver(season, bravoDriver, bravo);
	}

	@Test
	void givenTwoLegsWithReversedBlockOrder_whenImportedTogether_thenOnePairingWithCorrectlyOrientedLegs() throws Exception {
		// when
		ImportCalls.execute(csvImportService, List.of(preview(alpha, bravo), preview(bravo, alpha)),
				Map.of(), Set.of(), false);

		// then
		var match = singleMatch();
		assertThat(match.getHomeTeam().getId()).as("the first leg sets the pairing's home team").isEqualTo(alpha.getId());
		var legs = legsOf(match);
		assertThat(legs).as("both scorecards are legs of one pairing").hasSize(2);
		assertThat(legs.get(0).getHomeTeam().getId()).as("leg 1 home").isEqualTo(alpha.getId());
		assertThat(legs.get(1).getHomeTeam().getId()).as("leg 2 home, reversed by its block order").isEqualTo(bravo.getId());
		assertThat(legs.get(1).getAwayTeam().getId()).as("leg 2 away").isEqualTo(alpha.getId());
		assertThat(match.getHomeScore()).as("alpha wins leg 1 and loses leg 2: 25 + 19").isEqualTo(44);
		assertThat(match.getAwayScore()).as("bravo: 19 + 25").isEqualTo(44);
	}

	@Test
	void givenImportedPairing_whenReimportedWithReversedBlocks_thenTheReplacementIsNamedAndRejected() throws Exception {
		// given
		ImportCalls.execute(csvImportService, List.of(preview(alpha, bravo)), Map.of(), Set.of(), false);
		var reversed = preview(bravo, alpha);

		// when / then
		assertThat(csvImportService.inspectTarget(List.of(reversed)).replacements()).as("reversed reimport replaces the results").hasSize(1);
		assertThatThrownBy(() -> ImportCalls.execute(csvImportService, List.of(reversed), Map.of(), Set.of(), false))
				.isInstanceOf(ImportRejectedException.class);
		assertThat(matchRepository.findByMatchdayId(matchday.getId())).as("no second pairing").hasSize(1);
	}

	@Test
	void givenImportedPairing_whenOverwrittenWithReversedBlocks_thenTheRaceAndItsSidesStay() throws Exception {
		// given
		ImportCalls.execute(csvImportService, List.of(preview(alpha, bravo)), Map.of(), Set.of(), false);
		var race = legsOf(singleMatch()).getFirst().getId();

		// when
		ImportCalls.execute(csvImportService, List.of(preview(bravo, alpha)), Map.of(), Set.of(), true);

		// then
		var match = singleMatch();
		assertThat(match.getHomeTeam().getId()).as("canonical pairing home").isEqualTo(alpha.getId());
		var legs = legsOf(match);
		assertThat(legs).as("the overwrite keeps the race").extracting(Race::getId).containsExactly(race);
		assertThat(legs.getFirst().getHomeTeam().getId()).as("a scorecard never turns a stored race").isEqualTo(alpha.getId());
		assertThat(match.getHomeScore()).as("alpha finished second").isEqualTo(19);
		assertThat(match.getAwayScore()).isEqualTo(25);
	}

	@Test
	void givenARaceWithItsSetup_whenSwappedAndOverwritten_thenTheSetupAndTheSwappedSidesStay() throws Exception {
		// given
		ImportCalls.execute(csvImportService, List.of(preview(alpha, bravo)), Map.of(), Set.of(), false);
		var race = legsOf(singleMatch()).getFirst();
		setUp(race, RACED);
		swap(race.getMatch().getId());

		// when
		ImportCalls.execute(csvImportService, List.of(preview(alpha, bravo)), Map.of(), Set.of(), true);

		// then
		var match = singleMatch();
		assertThat(legsOf(match)).singleElement().satisfies(kept -> {
			assertThat(kept.getId()).isEqualTo(race.getId());
			assertThat(kept.getHomeTeam().getId()).as("the side set by hand").isEqualTo(bravo.getId());
			assertSetup(kept, RACED);
			assertThat(kept.getResults()).hasSize(2);
		});
		assertThat(match.getHomeScore()).as("bravo finished second").isEqualTo(19);
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void givenTwoRaces_whenSwappedAndOverwritten_thenRejectedUntilTheSidesAreSwappedBack(boolean started) throws Exception {
		// given
		var files = List.of(preview(alpha, bravo, 1, 2), preview(bravo, alpha, 3, 4));
		ImportCalls.execute(csvImportService, files, Map.of(), Set.of(), false);
		var races = legsOf(singleMatch()).stream().map(Race::getId).toList();
		legsOf(singleMatch()).forEach(race -> setUp(race, !started ? null
				: race.getId().equals(races.getFirst()) ? RACED : RACED.plusSeconds(3600)));
		var matchId = singleMatch().getId();
		swap(matchId);
		entityManager.flush();
		entityManager.clear();

		// when / then
		assertThatThrownBy(() -> ImportCalls.execute(csvImportService, files, Map.of(), Set.of(), true))
				.isInstanceOf(ImportRejectedException.class)
				.hasMessageContaining(bravo.getShortName() + " is at home in the first race")
				.hasMessageContaining("swap them back");
		assertThat(positionsOf(races.getFirst())).as("nothing was written").containsExactly(1, 2);

		// when
		swap(matchId);
		ImportCalls.execute(csvImportService, List.of(preview(alpha, bravo, 5, 6), preview(bravo, alpha, 7, 8)), Map.of(), Set.of(), true);

		// then
		assertThat(positionsOf(races.getFirst())).containsExactly(5, 6);
		assertThat(positionsOf(races.getLast())).containsExactly(7, 8);
		for (var race : races) assertSetup(raceRepository.findById(race).orElseThrow(), !started ? null
				: race.equals(races.getFirst()) ? RACED : RACED.plusSeconds(3600));
	}

	@Test
	void givenRacesWithTheirSetup_whenTheScorecardsDoNotTellThemApart_thenRejectedInsteadOfReplaced() throws Exception {
		// given
		ImportCalls.execute(csvImportService, List.of(preview(alpha, bravo), preview(bravo, alpha)), Map.of(), Set.of(), false);
		var races = legsOf(singleMatch());
		setUp(races.getFirst(), null);
		entityManager.flush();

		// when / then
		var alike = List.of(preview(alpha, bravo), preview(alpha, bravo));
		assertThatThrownBy(() -> ImportCalls.execute(csvImportService, alike, Map.of(), Set.of(), true))
				.isInstanceOf(ImportRejectedException.class)
				.hasMessageContaining(alpha.getShortName() + " vs " + bravo.getShortName())
				.hasMessageContaining("race editor").hasMessageNotContaining("different home team");
		assertThatThrownBy(() -> ImportCalls.execute(csvImportService, List.of(preview(alpha, bravo)), Map.of(), Set.of(), true))
				.isInstanceOf(ImportRejectedException.class).hasMessageContaining("Choose the race");
		assertThat(legsOf(singleMatch())).extracting(Race::getId).containsExactlyElementsOf(races.stream().map(Race::getId).toList());
	}

	@Test
	void givenRacesWithoutSetup_whenTheScorecardsWouldChangeTheirNumberOrHomeTeams_thenRejectedAndTheRacesStay() throws Exception {
		// given
		ImportCalls.execute(csvImportService, List.of(preview(alpha, bravo), preview(bravo, alpha)), Map.of(), Set.of(), false);
		var races = legsOf(singleMatch()).stream().map(Race::getId).toList();

		for (var files : List.of(List.of(preview(alpha, bravo), preview(alpha, bravo)),
				List.of(preview(alpha, bravo), preview(bravo, alpha), preview(alpha, bravo)))) {
			// when / then
			assertThatThrownBy(() -> ImportCalls.execute(csvImportService, files, Map.of(), Set.of(), true))
					.isInstanceOf(ImportRejectedException.class).hasMessageContaining("race editor");
			assertThat(legsOf(singleMatch())).extracting(Race::getId).containsExactlyElementsOf(races);
		}
	}

	@Test
	void givenASwappedRaceWithoutSetup_whenOverwrittenWithTwoScorecards_thenRejectedAndTheSwapStays() throws Exception {
		// given
		ImportCalls.execute(csvImportService, List.of(preview(alpha, bravo)), Map.of(), Set.of(), false);
		swap(singleMatch().getId());

		// when / then
		assertThatThrownBy(() -> ImportCalls.execute(csvImportService, List.of(preview(alpha, bravo), preview(bravo, alpha)),
				Map.of(), Set.of(), true)).isInstanceOf(ImportRejectedException.class).hasMessageContaining("race editor");
		assertThat(legsOf(singleMatch())).singleElement().satisfies(race -> assertThat(race.getHomeTeam().getId()).isEqualTo(bravo.getId()));
	}

	@Test
	void givenThreeRacesWithStartTimes_whenOverwritten_thenTheyMapByRaceOrderUnlessTheSidesDiffer() throws Exception {
		// given
		season.setHomeSelectionsOnce(false);
		seasonRepository.save(season);
		var files = List.of(preview(alpha, bravo, 1, 2), preview(bravo, alpha, 3, 4), preview(alpha, bravo, 5, 6));
		ImportCalls.execute(csvImportService, files, Map.of(), Set.of(), false);
		var stored = legsOf(singleMatch());
		setUp(stored.get(0), RACED);
		setUp(stored.get(2), RACED.plusSeconds(3600));
		setUp(stored.get(1), RACED.plusSeconds(7200));
		var races = List.of(stored.get(0).getId(), stored.get(2).getId(), stored.get(1).getId());

		// when
		ImportCalls.execute(csvImportService, List.of(preview(alpha, bravo, 7, 8), preview(bravo, alpha, 9, 10), preview(alpha, bravo, 11, 12)),
				Map.of(), Set.of(), true);

		// then
		assertThat(races).extracting(this::positionsOf).containsExactly(List.of(7, 8), List.of(9, 10), List.of(11, 12));
		for (int i = 0; i < 3; i++) assertSetup(raceRepository.findById(races.get(i)).orElseThrow(), RACED.plusSeconds(3600L * i));

		// when / then
		assertThatThrownBy(() -> ImportCalls.execute(csvImportService, List.of(preview(alpha, bravo), preview(alpha, bravo), preview(bravo, alpha)),
				Map.of(), Set.of(), true)).isInstanceOf(ImportRejectedException.class)
				.hasMessageContaining("race editor").hasMessageNotContaining("different home team");

		// when
		swap(singleMatch().getId());

		// then
		assertThatThrownBy(() -> ImportCalls.execute(csvImportService, files, Map.of(), Set.of(), true))
				.isInstanceOf(ImportRejectedException.class).hasMessageContaining("swap them back");
		assertThat(races).extracting(this::positionsOf).containsExactly(List.of(7, 8), List.of(9, 10), List.of(11, 12));
	}

	@Test
	void givenRecordedIncident_whenOverwritingTheResults_thenTheRaceAndItsIncidentStay() throws Exception {
		// given
		ImportCalls.execute(csvImportService, List.of(preview(alpha, bravo)), Map.of(), Set.of(), false);
		var raceId = legsOf(singleMatch()).getFirst().getId();
		var incident = recordedIncidents.create(raceId, alpha.getId(), org.ctc.domain.incidents.RecordedIncidentValues.of(null, null, "Test report", null, null, null, null, null));

		// when
		ImportCalls.execute(csvImportService, List.of(preview(bravo, alpha)), Map.of(), Set.of(), true);

		// then
		assertThat(legsOf(singleMatch())).extracting(org.ctc.domain.model.Race::getId).containsExactly(raceId);
		assertThat(entityManager.find(org.ctc.domain.model.RecordedIncident.class, incident.getId()).getRace().getId()).isEqualTo(raceId);
	}

	@Test
	void givenTwoTeamsWhoseShortNamesDifferOnlyInSpelling_whenImported_thenTheyFormOnePairingOfBothTeams() throws Exception {
		// given
		var underscored = testHelper.createTeam("Test Spelling Underscore " + id, "Test_SP_" + id);
		var spaced = testHelper.createTeam("Test Spelling Space " + id, "test sp " + id);
		season.addTeam(underscored);
		season.addTeam(spaced);
		seasonRepository.save(season);
		var underscoredDriver = testHelper.createDriver("Test_Spelling_" + id + "_U", "Test Spelling Underscore Driver");
		var spacedDriver = testHelper.createDriver("Test_Spelling_" + id + "_S", "Test Spelling Space Driver");
		testHelper.createSeasonDriver(season, underscoredDriver, underscored);
		testHelper.createSeasonDriver(season, spacedDriver, spaced);

		// when
		ImportCalls.execute(csvImportService, List.of(preview(underscored, spaced, underscoredDriver, spacedDriver)),
				Map.of(), Set.of(), false);

		// then
		var match = singleMatch();
		assertThat(match.getHomeTeam().getId()).as("home is the underscored team").isEqualTo(underscored.getId());
		assertThat(match.getAwayTeam().getId()).as("away is the spaced team, not a self-match").isEqualTo(spaced.getId());
	}

	private void setUp(Race race, Instant start) {
		race.setTrack(track);
		race.setCar(car);
		race.setDateTime(start);
		race.setSettings(testHelper.completeRaceSettings(race));
		race.getAttachments().add(new RaceAttachment(race, AttachmentType.LINK, "Test replay", "https://example.org/replay"));
		raceRepository.saveAndFlush(race);
	}

	private void assertSetup(Race race, Instant start) {
		assertThat(race.getTrack().getId()).isEqualTo(track.getId());
		assertThat(race.getCar().getId()).isEqualTo(car.getId());
		assertThat(race.getDateTime()).isEqualTo(start);
		assertThat(race.getSettings().getNumberOfLaps()).isEqualTo(5);
		assertThat(race.getAttachments()).extracting(RaceAttachment::getName).containsExactly("Test replay");
	}

	private void swap(UUID matchId) {
		swaps.swapMatch(matchId, matchRepository.findById(matchId).orElseThrow().homeTeamOfFirstRace().getId());
	}

	private List<Integer> positionsOf(UUID race) {
		entityManager.flush();
		entityManager.clear();
		return raceRepository.findById(race).orElseThrow().getResults().stream().map(RaceResult::getPosition).sorted().toList();
	}

	private CsvImportService.ImportPreview preview(Team first, Team second, int firstPosition, int secondPosition) throws Exception {
		return preview(first, second, first.equals(alpha) ? alphaDriver : bravoDriver, first.equals(alpha) ? bravoDriver : alphaDriver,
				firstPosition, secondPosition);
	}

	private CsvImportService.ImportPreview preview(Team first, Team second) throws Exception {
		return first.equals(alpha)
				? preview(first, second, alphaDriver, bravoDriver)
				: preview(first, second, bravoDriver, alphaDriver);
	}

	private CsvImportService.ImportPreview preview(Team first, Team second, Driver firstDriver, Driver secondDriver)
			throws Exception {
		return preview(first, second, firstDriver, secondDriver, 1, 2);
	}

	private CsvImportService.ImportPreview preview(Team first, Team second, Driver firstDriver, Driver secondDriver,
			int firstPosition, int secondPosition) throws Exception {
		String csv = """
				Team,PSN ID,Position,Quali,FL
				%s,%s,%d,1,true
				%s,%s,%d,2,false
				""".formatted(first.getShortName(), firstDriver.getPsnId(), firstPosition, second.getShortName(), secondDriver.getPsnId(), secondPosition);
		return csvImportService.parseAndPreview(new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)),
				new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId()));
	}

	private Match singleMatch() {
		entityManager.flush();
		entityManager.clear();
		var matches = matchRepository.findByMatchdayId(matchday.getId());
		assertThat(matches).as("pairings on the matchday").hasSize(1);
		return matches.getFirst();
	}

	private List<Race> legsOf(Match match) {
		return raceRepository.findByMatchId(match.getId()).stream()
				.sorted(Comparator.comparing(Race::hasTeamOverrides))
				.toList();
	}
}
