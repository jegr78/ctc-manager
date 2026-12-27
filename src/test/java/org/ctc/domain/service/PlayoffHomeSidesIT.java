package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Car;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RacePenaltyRevision;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TieBreakRule;
import org.ctc.domain.model.Track;
import org.ctc.domain.repository.CarRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TrackRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/** Both teams of a playoff matchup are at home once: team 1 in the odd races, team 2 in the even ones. */
@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class PlayoffHomeSidesIT {

	private static final Instant EARLY = Instant.parse("2035-01-01T19:00:00Z");
	private static final Instant LATE = Instant.parse("2035-01-01T20:00:00Z");
	private static final Instant NEXT_WEEK = Instant.parse("2035-01-08T19:00:00Z");

	@Autowired private PlayoffService playoffService;
	@Autowired private PlayoffSeedingService seeding;
	@Autowired private RaceService raceService;
	@Autowired private RaceFormDataService raceForms;
	@Autowired private MatchService matchService;
	@Autowired private MatchdayService matchdayService;
	@Autowired private ScoringService scoringService;
	@Autowired private TestHelper testHelper;
	@Autowired private SeasonRepository seasonRepository;
	@Autowired private PlayoffMatchupRepository matchupRepository;
	@Autowired private RaceRepository raceRepository;
	@Autowired private CarRepository carRepository;
	@Autowired private TrackRepository trackRepository;
	@Autowired private EntityManager entityManager;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private Season season;
	private Team alpha;
	private Team bravo;
	private Team charlie;
	private Team delta;
	private Track track;
	private Car car;
	private Playoff playoff;
	private PlayoffMatchup semi;
	private PlayoffMatchup otherSemi;
	private PlayoffMatchup finale;

	@BeforeEach
	void createSeededFourTeamBracket() {
		season = testHelper.createSeason("Test_HomeSides_" + id);
		alpha = testHelper.createTeam("Test HomeSides Alpha " + id, "Test_HSA_" + id);
		bravo = testHelper.createTeam("Test HomeSides Bravo " + id, "Test_HSB_" + id);
		charlie = testHelper.createTeam("Test HomeSides Charlie " + id, "Test_HSC_" + id);
		delta = testHelper.createTeam("Test HomeSides Delta " + id, "Test_HSD_" + id);
		List.of(alpha, bravo, charlie, delta).forEach(season::addTeam);
		track = trackRepository.save(new Track("Test HomeSides Track " + id));
		car = carRepository.save(new Car("Test HomeSides", "Car " + id));
		season.getTracks().add(track);
		season.getCars().add(car);
		seasonRepository.saveAndFlush(season);
		playoff = playoffService.createPlayoff(season.getId(), "Test HomeSides " + id, 4);
		var matchups = matchupRepository.findByRoundPlayoffId(playoff.getId()).stream()
				.sorted(Comparator.comparing((PlayoffMatchup m) -> m.getRound().getRoundIndex())
						.thenComparing(PlayoffMatchup::getBracketPosition)).toList();
		semi = matchups.get(0);
		otherSemi = matchups.get(1);
		finale = matchups.get(2);
		playoffService.setRoundLegs(semi.getRound().getId(), 2);
		playoffService.setRoundLegs(finale.getRound().getId(), 2);
		seat(semi, alpha, bravo);
		seat(otherSemi, charlie, delta);
	}

	@Test
	void givenTheFirstTeamUsedTheTrackAtHome_whenTheSecondTeamChoosesItForRaceTwo_thenItIsSaved() {
		// given
		regularHomeRace(alpha, track, null);
		addRace(semi);
		var second = addRace(semi);

		// when
		var saved = save(second, track, null, null);

		// then
		assertThat(saved.success()).as(saved.message()).isTrue();
		assertHomes(semi, alpha, bravo);
	}

	@Test
	void givenTheFirstFinalistUsedTheCarAtHome_whenTheSecondFinalistChoosesItForRaceTwo_thenItIsSaved() {
		// given
		regularHomeRace(alpha, null, car);
		playoffService.setWinnerManually(semi.getId(), alpha.getId(), "Test adjudication");
		playoffService.setWinnerManually(otherSemi.getId(), charlie.getId(), "Test adjudication");
		addRace(finale);
		var second = addRace(finale);

		// when
		var saved = save(second, null, car, null);

		// then
		assertThat(saved.success()).as(saved.message()).isTrue();
		assertHomes(finale, alpha, charlie);
	}

	@Test
	void givenTheSecondTeamUsedTrackAndCarAtHome_whenItChoosesThemForRaceTwo_thenBothAreRefusedAndMarkedAsUsed() {
		// given
		regularHomeRace(bravo, track, car);
		addRace(semi);
		var second = addRace(semi);

		// when
		var withTrack = save(second, track, null, null);
		var withCar = save(second, null, car, null);

		// then
		assertThat(withTrack.message()).isEqualTo(bravo.getShortName() + " has already used " + track.getName() + " this season");
		assertThat(withCar.message()).isEqualTo(bravo.getShortName() + " has already used " + car.getDisplayName() + " this season");
		var form = raceForms.getRaceFormData(second.getId());
		assertThat(form.usedTrackIds()).as("tracks the form blocks").containsExactly(track.getId());
		assertThat(form.usedCarIds()).as("cars the form blocks").containsExactly(car.getId());
	}

	@Test
	void givenTwoRaces_whenTheFirstIsDeletedAndAddedAgain_thenTheSidesFollowTheRaceNumbers() {
		// given
		var first = addRace(semi);
		var second = addRace(semi);

		// when
		raceService.deleteRace(first.getId());

		// then
		assertHomes(semi, alpha);
		assertThat(stored(second).hasTeamOverrides()).as("override of the only race").isFalse();

		// when
		addRace(semi);

		// then
		assertHomes(semi, alpha, bravo);
		assertThat(legs(semi).get(1).getId()).isEqualTo(second.getId());
	}

	@Test
	void givenThreeRaces_whenTheFirstMatchdayIsDeleted_thenTheRemainingSidesMoveUp() {
		// given
		playoffService.setRoundLegs(semi.getRound().getId(), 3);
		var first = addRace(semi);
		addRace(semi);
		addRace(semi);
		assertHomes(semi, alpha, bravo, alpha);
		entityManager.flush();
		entityManager.clear();

		// when
		matchdayService.deleteMatchday(first.getMatchday().getId());

		// then
		assertHomes(semi, alpha, bravo);
	}

	@Test
	void givenRaceTwoOnATrackTheFirstTeamUsed_whenRaceOneIsDeleted_thenRefusedWithTheReason() {
		// given
		regularHomeRace(alpha, track, null);
		var first = addRace(semi);
		var second = addRace(semi);
		assertThat(save(second, track, null, null).success()).isTrue();

		// when / then
		assertThatThrownBy(() -> raceService.deleteRace(first.getId())).isInstanceOf(BusinessRuleException.class)
				.hasMessageStartingWith(alpha.getShortName() + " has already used " + track.getName() + " this season")
				.hasMessageContaining("Clear the track and car");
	}

	@Test
	void givenAFinalWithTwoRaces_whenItsTeamsChange_thenNoOldTeamStaysInAnyRace() {
		// given
		playoffService.setWinnerManually(semi.getId(), alpha.getId(), "Test adjudication");
		playoffService.setWinnerManually(otherSemi.getId(), charlie.getId(), "Test adjudication");
		addRace(finale);
		addRace(finale);

		// when
		playoffService.reopen(otherSemi.getId(), "Test correction");

		// then
		assertThat(legs(finale)).as("overrides while a team is unknown").noneMatch(Race::hasTeamOverrides);

		// when
		playoffService.setWinnerManually(otherSemi.getId(), delta.getId(), "Test adjudication");

		// then
		assertHomes(finale, alpha, delta);

		// when
		playoffService.reopen(semi.getId(), "Test correction");
		playoffService.declareWalkover(semi.getId(), alpha.getId(), null);

		// then
		assertHomes(finale, bravo, delta);
	}

	@Test
	void givenASemifinalWithTwoRaces_whenSeedingChanges_thenTheSidesFollow() {
		// given
		addRace(semi);
		addRace(semi);

		// when / then
		seeding.saveSeed(playoff.getId(), List.of(new PlayoffSeedingService.SeedEntry(semi.getId(), 1, bravo.getId(), null),
				new PlayoffSeedingService.SeedEntry(semi.getId(), 2, alpha.getId(), null)));
		assertHomes(semi, bravo, alpha);

		// when / then
		seeding.seedTeam(semi.getId(), null, 2);
		assertThat(legs(semi)).as("overrides while a team is unknown").noneMatch(Race::hasTeamOverrides);

		// when / then
		seeding.saveSeedNumbers(playoff.getId(), Map.of(alpha.getId(), 1, bravo.getId(), 2, charlie.getId(), 3, delta.getId(), 4));
		seeding.autoSeedBracket(playoff.getId());
		assertHomes(semi, alpha, delta);
	}

	@Test
	void givenConfiguredRaceTwo_whenAnotherSecondTeamThatUsedTheTrackIsSeeded_thenRefused() {
		// given
		regularHomeRace(delta, track, null);
		addRace(semi);
		var second = addRace(semi);
		assertThat(save(second, track, null, null).success()).isTrue();
		seeding.seedTeam(otherSemi.getId(), null, 2);

		// when / then
		assertThatThrownBy(() -> seeding.seedTeam(semi.getId(), delta.getId(), 2)).isInstanceOf(BusinessRuleException.class)
				.hasMessageContaining(delta.getShortName() + " has already used " + track.getName());
	}

	@Test
	void givenTwoUndatedRaces_whenRaceTwoGetsItsStartFirst_thenItStaysTheHomeRaceOfTheSecondTeam() {
		// given
		regularHomeRace(alpha, track, null);
		var first = addRace(semi);
		var second = addRace(semi);

		// when
		var saved = save(second, track, null, LATE);

		// then
		assertThat(saved.success()).as(saved.message()).isTrue();
		assertThat(stored(second).getHomeTeam().getId()).isEqualTo(bravo.getId());

		// when
		save(first, null, null, EARLY);

		// then
		assertHomes(semi, alpha, bravo);
	}

	@Test
	void givenTwoDatedRaces_whenRaceOneMovesBehindRaceTwo_thenTheSidesFollowTheNewOrder() {
		// given
		var first = addRace(semi);
		var second = addRace(semi);
		save(first, null, null, EARLY);
		save(second, null, null, LATE);

		// when
		var saved = save(first, null, null, NEXT_WEEK);

		// then
		assertThat(saved.success()).as(saved.message()).isTrue();
		assertThat(saved.message()).contains("home and away");
		assertThat(legs(semi)).extracting(Race::getId).containsExactly(second.getId(), first.getId());
		assertHomes(semi, alpha, bravo);
	}

	@Test
	void givenRaceTwoOnATrackTheFirstTeamUsed_whenRaceOneMovesBehindIt_thenRefusedWithoutAChange() {
		// given
		regularHomeRace(alpha, track, null);
		var first = addRace(semi);
		var second = addRace(semi);
		save(first, null, null, EARLY);
		save(second, track, null, LATE);

		// when
		var saved = save(first, null, null, NEXT_WEEK);

		// then
		assertThat(saved.success()).isFalse();
		assertThat(saved.message()).startsWith(alpha.getShortName() + " has already used " + track.getName() + " this season")
				.contains("start time");
		assertThat(stored(first).getDateTime()).isEqualTo(EARLY);
		assertHomes(semi, alpha, bravo);
	}

	@Test
	void givenUndatedRaces_whenTheSortOrderOfTheirMatchdaysTurns_thenTheSidesFollow() {
		// given
		var first = addRace(semi);
		var second = addRace(semi);
		var day = first.getMatchday();

		// when
		matchdayService.saveMatchday(day.getLabel(), 190, season.getId(), day.getId(), null);

		// then
		assertThat(legs(semi)).extracting(Race::getId).containsExactly(second.getId(), first.getId());
		assertHomes(semi, alpha, bravo);
	}

	@Test
	void givenRaceTwoWithPenaltyHistory_whenRaceOneIsDeletedAndTheOrderTurns_thenItKeepsItsTeams() {
		// given
		var first = addRace(semi);
		var second = addRace(semi);
		save(second, null, null, LATE);
		penalty(second, 0, 20);

		// when
		raceService.deleteRace(first.getId());

		// then
		assertHomes(semi, bravo);

		// when
		var again = addRace(semi);
		save(again, null, null, NEXT_WEEK);

		// then
		assertThat(legs(semi)).extracting(Race::getId).containsExactly(second.getId(), again.getId());
		assertHomes(semi, bravo, alpha);
	}

	@Test
	void givenRaceTwoWithResultsAndPenalty_whenScored_thenTheTotalsStayInTheOrderOfTheMatchup() {
		// given
		var alphaDriver = testHelper.createDriver("Test_HomeSides_A_" + id, "Test Alpha");
		var bravoDriver = testHelper.createDriver("Test_HomeSides_B_" + id, "Test Bravo");
		testHelper.createSeasonDriver(season, alphaDriver, alpha);
		testHelper.createSeasonDriver(season, bravoDriver, bravo);
		entityManager.flush();
		entityManager.clear();
		addRace(semi);
		var second = addRace(semi);
		raceService.saveResults(second.getId(), List.of(
				new RaceService.RaceResultData(bravoDriver.getId(), bravoDriver.getPsnId(), "", 1, 1, true),
				new RaceService.RaceResultData(alphaDriver.getId(), alphaDriver.getPsnId(), "", 2, 2, false)));
		var plain = stored(semi);
		int alphaPoints = plain.getHomeScore();
		int bravoPoints = plain.getAwayScore();
		assertThat(bravoPoints).as("the winner of race 2 is team 2").isGreaterThan(alphaPoints);

		// when
		penalty(second, 3, 0);
		scoringService.recomputePlayoffMatchupScores(stored(semi));

		// then
		assertThat(stored(semi).getHomeScore()).as("team 1 has no penalty").isEqualTo(alphaPoints);
		assertThat(stored(semi).getAwayScore()).as("team 2 is at home in race 2 and pays the home penalty").isEqualTo(bravoPoints - 3);
		var ofRace = scoringService.calculateRaceTotals(stored(second), stored(second).getHomeTeam().getId());
		assertThat(ofRace.home().official()).isEqualTo(bravoPoints - 3);
		assertThat(ofRace.away().official()).isEqualTo(alphaPoints);
	}

	private void penalty(Race race, int home, int away) {
		entityManager.persist(new RacePenaltyRevision(stored(race), 1, home, away, 0, 0, "Test penalty", "Test manager", "0".repeat(64)));
		entityManager.flush();
		entityManager.clear();
	}

	private void seat(PlayoffMatchup matchup, Team first, Team second) {
		seeding.seedTeam(matchup.getId(), first.getId(), 1);
		seeding.seedTeam(matchup.getId(), second.getId(), 2);
	}

	private Race addRace(PlayoffMatchup matchup) {
		return playoffService.addRaceToMatchup(matchup.getId(), null, null, null);
	}

	private void regularHomeRace(Team home, Track usedTrack, Car usedCar) {
		var day = testHelper.createMatchday(season, "Test HomeSides MD " + id, 1);
		var match = matchService.createMatchWithLegs(day, home, charlie.equals(home) ? alpha : charlie, false);
		var race = raceRepository.findByMatchId(match.getId()).getFirst();
		race.setTrack(usedTrack);
		race.setCar(usedCar);
		raceRepository.saveAndFlush(race);
	}

	private RaceService.SaveResult save(Race race, Track chosenTrack, Car chosenCar, Instant start) {
		var current = stored(race);
		return raceService.saveRace(current.getId(), current.getMatchday().getId(), current.getHomeTeam().getId(), current.getAwayTeam().getId(),
				chosenTrack == null ? null : chosenTrack.getId(), chosenCar == null ? null : chosenCar.getId(), start,
				null, null, null, null, null, null, null, null, null, null, null);
	}

	private void assertHomes(PlayoffMatchup matchup, Team... homes) {
		var legs = legs(matchup);
		assertThat(legs).as("home team by race").extracting(race -> race.getHomeTeam().getShortName())
				.containsExactly(java.util.Arrays.stream(homes).map(Team::getShortName).toArray(String[]::new));
		var teams = List.of(matchup(matchup).getTeam1().getId(), matchup(matchup).getTeam2().getId());
		assertThat(legs).as("both teams race each other").allSatisfy(race ->
				assertThat(List.of(race.getHomeTeam().getId(), race.getAwayTeam().getId())).containsExactlyInAnyOrderElementsOf(teams));
	}

	private List<Race> legs(PlayoffMatchup matchup) {
		entityManager.flush();
		entityManager.clear();
		return TieBreakRule.ordered(raceRepository.findByPlayoffMatchupId(matchup.getId()));
	}

	private PlayoffMatchup matchup(PlayoffMatchup matchup) {
		return matchupRepository.findById(matchup.getId()).orElseThrow();
	}

	private PlayoffMatchup stored(PlayoffMatchup matchup) {
		entityManager.flush();
		entityManager.clear();
		return matchup(matchup);
	}

	private Race stored(Race race) {
		return raceRepository.findById(race.getId()).orElseThrow();
	}
}
