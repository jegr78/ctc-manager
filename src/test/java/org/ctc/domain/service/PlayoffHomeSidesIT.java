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
import org.ctc.domain.model.Driver;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/** Both teams of a playoff matchup are at home in turn, and a race keeps its side once it is added. */
@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class PlayoffHomeSidesIT {

	private static final Instant EARLY = Instant.parse("2035-01-01T19:00:00Z");
	private static final Instant LATE = Instant.parse("2035-01-01T20:00:00Z");
	private static final Instant NEXT_WEEK = Instant.parse("2035-01-08T19:00:00Z");

	@Autowired private PlayoffService playoffService;
	@Autowired private PlayoffSeedingService seeding;
	@Autowired private org.ctc.admin.service.HomeSideSwapService swaps;
	@Autowired private PlayoffCarSelectionService selections;
	@Autowired private org.ctc.live.LiveTelemetryMemory telemetry;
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
	private Driver alphaDriver;
	private Driver bravoDriver;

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
	void givenTwoRacesWithResults_whenRaceOneIsPostponedAndResorted_thenSidesAndUsedTracksStay() {
		// given
		regularHomeRace(alpha, track, null);
		var first = addRace(semi);
		var second = addRace(semi);
		save(first, null, null, EARLY);
		assertThat(save(second, track, null, LATE).success()).isTrue();
		score(first);
		score(second);

		// when
		var saved = save(first, null, null, NEXT_WEEK);
		var day = stored(first).getMatchday();
		matchdayService.saveMatchday(day.getLabel(), 190, season.getId(), day.getId(), null);

		// then
		assertThat(saved.success()).as(saved.message()).isTrue();
		assertThat(legs(semi)).extracting(Race::getId).as("order by start").containsExactly(second.getId(), first.getId());
		assertHome(first, alpha);
		assertHome(second, bravo);
		assertThat(raceForms.getRaceFormData(first.getId()).usedTrackIds()).as("tracks of team 1").containsExactly(track.getId());
		assertThat(raceForms.getRaceFormData(second.getId()).usedTrackIds()).as("tracks of team 2").isEmpty();
	}

	@Test
	void givenRaceTwoWasRunBeforeRaceOne_whenBothTrueStartsAreEntered_thenBothAreSavedAndNoSideChanges() {
		// given
		regularHomeRace(alpha, track, null);
		var first = addRace(semi);
		var second = addRace(semi);
		score(first);
		score(second);

		// when
		var savedSecond = save(second, track, null, EARLY);
		var savedFirst = save(first, null, null, LATE);

		// then
		assertThat(savedSecond.success()).as(savedSecond.message()).isTrue();
		assertThat(savedFirst.success()).as(savedFirst.message()).isTrue();
		assertHome(first, alpha);
		assertHome(second, bravo);
	}

	@Test
	void givenTwoRaces_whenTheFirstIsDeletedAndAddedAgain_thenItIsTheHomeRaceOfTheFirstTeamAgain() {
		// given
		regularHomeRace(alpha, track, null);
		var first = addRace(semi);
		var second = addRace(semi);
		assertThat(save(second, track, null, null).success()).isTrue();

		// when
		raceService.deleteRace(first.getId());

		// then
		assertHome(second, bravo);

		// when
		var again = addRace(semi);

		// then
		assertHome(again, alpha);
		assertHome(second, bravo);
	}

	@Test
	void givenThreeRaces_whenTheMatchdayOfTheSecondIsDeleted_thenTheNextRaceBelongsToTheSecondTeam() {
		// given
		playoffService.setRoundLegs(semi.getRound().getId(), 3);
		addRace(semi);
		var second = addRace(semi);
		addRace(semi);
		assertHomes(semi, alpha, bravo, alpha);

		// when
		matchdayService.deleteMatchday(second.getMatchday().getId());

		// then
		assertHomes(semi, alpha, alpha);

		// when
		addRace(semi);

		// then
		assertHomes(semi, alpha, bravo, alpha);
	}

	@Test
	void givenOnlyRaceTwoIsLeftInTheFinal_whenATeamLeavesAndAnotherArrives_thenItIsAgainTheHomeRaceOfTheSecondTeam() {
		// given
		playoffService.setWinnerManually(semi.getId(), alpha.getId(), "Test adjudication");
		playoffService.setWinnerManually(otherSemi.getId(), charlie.getId(), "Test adjudication");
		var first = addRace(finale);
		var second = addRace(finale);
		raceService.deleteRace(first.getId());

		// when
		playoffService.reopen(semi.getId(), "Test correction");
		playoffService.setWinnerManually(semi.getId(), bravo.getId(), "Test adjudication");

		// then
		assertHome(second, charlie);
		assertThat(stored(second).getAwayTeam().getId()).isEqualTo(bravo.getId());
	}

	@Test
	void givenRaceTwoInTheFinalOnATrackTheFirstTeamUsed_whenTheSecondTeamLeaves_thenRefusedNamingTheFinal() {
		// given
		regularHomeRace(alpha, track, null);
		playoffService.setWinnerManually(semi.getId(), alpha.getId(), "Test adjudication");
		playoffService.setWinnerManually(otherSemi.getId(), charlie.getId(), "Test adjudication");
		addRace(finale);
		assertThat(save(addRace(finale), track, null, null).success()).isTrue();

		// when / then
		assertThatThrownBy(() -> playoffService.reopen(otherSemi.getId(), "Test correction")).isInstanceOf(BusinessRuleException.class)
				.hasMessage("%s has already used %s this season. This takes a team out of the %s, and until the next one arrives all its races "
						.formatted(alpha.getShortName(), track.getName(), finale.getRound().getLabel())
						+ "count as home races of the first team. Clear the track and car of those races first");
	}

	@Test
	void givenRacesThatSwapTheirSortOrder_whenTheSeedsSwap_thenEachRaceKeepsItsSide() {
		// given
		var first = addRace(semi);
		var second = addRace(semi);
		var day = first.getMatchday();
		matchdayService.saveMatchday(day.getLabel(), 190, season.getId(), day.getId(), null);

		// when
		seeding.saveSeed(playoff.getId(), List.of(new PlayoffSeedingService.SeedEntry(semi.getId(), 1, bravo.getId(), null),
				new PlayoffSeedingService.SeedEntry(semi.getId(), 2, alpha.getId(), null)));

		// then
		assertHome(first, bravo);
		assertHome(second, alpha);
	}

	@Test
	void givenRaceTwoWithResultsAndPenalty_whenScored_thenTheTotalsStayInTheOrderOfTheMatchup() {
		// given
		addRace(semi);
		var second = addRace(semi);
		score(second);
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

	@Test
	void givenTheSecondSlotHoldsTheBetterSeed_whenRacesAreAdded_thenItIsAtHomeInRaceOneAndTheRacesAlternate() {
		// given
		seeds(3, 1, 2, 4);

		// when
		addRace(semi);
		addRace(semi);

		// then
		assertHomes(semi, bravo, alpha);
	}

	@Test
	void givenRacesInALaterRound_whenBetterSeedsArrive_thenTheyAreAtHomeInRaceOne() {
		// given
		seeds(2, 3, 1, 4);
		playoffService.setWinnerManually(semi.getId(), alpha.getId(), "Test adjudication");
		playoffService.setWinnerManually(otherSemi.getId(), delta.getId(), "Test adjudication");
		addRace(finale);
		addRace(finale);
		assertHomes(finale, alpha, delta);

		// when
		playoffService.reopen(otherSemi.getId(), "Test correction");
		playoffService.setWinnerManually(otherSemi.getId(), charlie.getId(), "Test adjudication");

		// then
		assertHomes(finale, charlie, alpha);
	}

	@Test
	void givenAMatchOfTheBeatenTeams_whenItsRaceIsAdded_thenTheBetterSeedIsAtHome() {
		// given
		seeds(1, 4, 2, 3);
		playoffService.addPlacementMatches(playoff.getId(), org.ctc.domain.model.PlacementMatches.ALL);
		playoffService.setWinnerManually(semi.getId(), alpha.getId(), "Test adjudication");
		playoffService.setWinnerManually(otherSemi.getId(), charlie.getId(), "Test adjudication");
		var thirdPlace = stored(semi).getLoserNextMatchup();

		// when
		addRace(thirdPlace);

		// then
		assertHomes(thirdPlace, delta);
	}

	@Test
	void givenRacesWithoutResults_whenOnlyTheSeedNumbersChange_thenTheBetterSeedIsAtHomeInRaceOne() {
		// given
		seeds(1, 2, 3, 4);
		addRace(semi);
		addRace(semi);
		assertHomes(semi, alpha, bravo);

		// when
		seeds(2, 1, 3, 4);

		// then
		assertHomes(semi, bravo, alpha);
	}

	@Test
	void givenOlderRacesWithTheWorseSeedAtHome_whenTheSameSeedingIsSavedAgain_thenTheirSidesStay() {
		// given
		seeds(2, 1, 3, 4);
		addRace(semi);
		addRace(semi);
		legs(semi).forEach(race -> race.seatPlayoffTeams(!race.hasTeamOverrides()));
		assertHomes(semi, alpha, bravo);

		// when
		seeds(2, 1, 4, 3);

		// then
		assertHomes(semi, alpha, bravo);
	}

	@Test
	void givenNoRaces_whenTheSidesAreSwapped_thenTheRacesAddedLaterStartWithTheOtherTeam() {
		// given
		seeds(1, 2, 3, 4);

		// when
		var swapped = swap(semi);
		addRace(semi);
		addRace(semi);

		// then
		assertThat(swapped.homeTeam()).isEqualTo(bravo.getShortName());
		assertHomes(semi, bravo, alpha);
		assertThat(playoffService.getMatchupDetail(semi.getId()).homeSide().sentence())
				.isEqualTo(bravo.getShortName() + " is at home in race 1, set by hand.");
	}

	@Test
	void givenADecidedMatchupWithResultsAndAPenalty_whenSwapped_thenAllRacesTurnAndEverythingElseStays() {
		// given
		var first = addRace(semi);
		var second = addRace(semi);
		score(first);
		score(second);
		penalty(second, 3, 0);
		scoringService.recomputePlayoffMatchupScores(stored(semi));
		playoffService.determineWinner(semi.getId());
		var before = stored(semi);
		assertThat(before.getWinner().getId()).isEqualTo(bravo.getId());
		int alphaPoints = before.getHomeScore();
		int bravoPoints = before.getAwayScore();

		// when
		swap(semi);

		// then
		assertHomes(semi, bravo, alpha);
		scoringService.recomputePlayoffMatchupScores(stored(semi));
		var after = stored(semi);
		assertThat(List.of(after.getTeam1().getId(), after.getTeam2().getId())).as("bracket slots").containsExactly(alpha.getId(), bravo.getId());
		assertThat(List.of(after.getHomeScore(), after.getAwayScore())).as("scores of the slots").containsExactly(alphaPoints, bravoPoints);
		assertThat(after.getWinner().getId()).isEqualTo(bravo.getId());
		assertThat(stored(finale).getTeam1().getId()).as("the winner moved on").isEqualTo(bravo.getId());
		var ofRace = scoringService.calculateRaceTotals(stored(second), alpha.getId());
		assertThat(ofRace.away().penalty()).as("the penalty stays with the second team").isEqualTo(3);
	}

	@Test
	void givenSidesSwappedByHand_whenTheOpponentLeavesAndABetterSeedArrives_thenTheRulesLeaveThemAlone() {
		// given
		seeds(2, 3, 1, 4);
		playoffService.setWinnerManually(semi.getId(), alpha.getId(), "Test adjudication");
		playoffService.setWinnerManually(otherSemi.getId(), delta.getId(), "Test adjudication");
		addRace(finale);
		addRace(finale);
		swap(finale);
		swap(finale);
		swap(finale);
		assertHomes(finale, delta, alpha);

		// when
		playoffService.reopen(semi.getId(), "Test correction");
		playoffService.setWinnerManually(semi.getId(), bravo.getId(), "Test adjudication");

		// then
		assertHomes(finale, delta, bravo);
	}

	@Test
	void givenSidesSwappedThereAndBack_whenABetterSeedArrives_thenTheSeedsDecideAgain() {
		// given
		seeds(2, 3, 1, 4);
		playoffService.setWinnerManually(semi.getId(), alpha.getId(), "Test adjudication");
		playoffService.setWinnerManually(otherSemi.getId(), delta.getId(), "Test adjudication");
		addRace(finale);
		swap(finale);
		swap(finale);

		// when
		playoffService.reopen(otherSemi.getId(), "Test correction");
		playoffService.setWinnerManually(otherSemi.getId(), charlie.getId(), "Test adjudication");

		// then
		assertHomes(finale, charlie);
	}

	@Test
	void givenSidesSwappedByHand_whenTheSeedNumbersChange_thenTheyStay() {
		// given
		seeds(1, 2, 3, 4);
		addRace(semi);
		swap(semi);

		// when / then
		seeds(2, 1, 3, 4);
		assertHomes(semi, bravo);
		seeds(1, 2, 3, 4);
		assertHomes(semi, bravo);
	}

	@Test
	void givenAnImportedRaceBesideAnOwnOne_whenSwappedFromEitherPage_thenBothTurnWithTheMatch() {
		// given
		var imported = stored(addRace(semi));
		var match = matchService.createMatchWithLegs(imported.getMatchday(), alpha, bravo, false);
		raceRepository.findByMatchId(match.getId()).forEach(raceRepository::delete);
		imported.setMatch(match);
		match.setHomeScore(40);
		match.setAwayScore(60);
		addRace(semi);
		assertHomes(semi, alpha, bravo);

		// when
		swap(semi);

		// then
		assertHomes(semi, bravo, alpha);
		assertThat(stored(imported).getMatch().getHomeScore()).isEqualTo(60);

		// when
		swaps.swapMatch(match.getId(), bravo.getId());

		// then
		assertHomes(semi, alpha, bravo);
	}

	@Test
	void givenTheNewHomeTeamUsedTheTrack_whenSwapped_thenRefusedAndNothingChanges() {
		// given
		regularHomeRace(bravo, track, null);
		var first = addRace(semi);
		assertThat(save(first, track, null, null).success()).isTrue();

		// when / then
		assertThatThrownBy(() -> swap(semi)).isInstanceOf(BusinessRuleException.class)
				.hasMessage("%1$s cannot be at home in Race 1 with %2$s: %1$s has already used %2$s this season".formatted(bravo.getShortName(), track.getName()));
		assertHome(first, alpha);
		assertThat(stored(semi).getManualTeam2Home()).isNull();
	}

	@Test
	void givenAMissingTeam_whenSwapped_thenRefused() {
		// when / then
		assertThatThrownBy(() -> swap(finale)).isInstanceOf(BusinessRuleException.class)
				.hasMessage("Home and away can only be swapped between two teams");
	}

	@Test
	void givenAPageOpenedBeforeASwap_whenSwappedFromItAgain_thenTheSidesDoNotSwapBack() {
		// given
		addRace(semi);
		swap(semi);

		// when / then
		assertThatThrownBy(() -> swaps.swapMatchup(semi.getId(), alpha.getId())).isInstanceOf(BusinessRuleException.class)
				.hasMessageContaining("sides have changed").hasMessageEndingWith(bravo.getShortName() + " is at home now");
		assertThatThrownBy(() -> swaps.confirmMatchup(semi.getId(), alpha.getId())).isInstanceOf(BusinessRuleException.class);
		assertHomes(semi, bravo);
	}

	@Test
	void givenSidesConfirmedByHand_whenTheSeedNumbersChange_thenTheyStayAndTheSaveSaysSo() {
		// given
		seeds(1, 2, 3, 4);
		addRace(semi);

		// when
		var message = swaps.confirmMatchup(semi.getId(), alpha.getId());

		// then
		assertThat(message).isEqualTo(alpha.getShortName() + " stays at home in race 1, whatever the seeds say");
		assertThat(playoffService.getMatchupDetail(semi.getId()).homeSide().byHand()).isTrue();

		// when
		var changes = seeds(2, 1, 3, 4);

		// then
		assertHomes(semi, alpha);
		assertThat(changes.turned()).isEmpty();
		assertThat(changes.kept()).containsExactly(name(semi, alpha, bravo) + " (set by hand)");
	}

	@Test
	void givenResultsAWalkoverAndAnOpenMatchup_whenTheNumbersChange_thenOnlyTheOpenOneTurns() {
		// given
		score(addRace(semi));
		addRace(otherSemi);
		playoffService.declareWalkover(otherSemi.getId(), charlie.getId(), null);
		stored(finale).setTeam1(alpha);
		stored(finale).setTeam2(delta);
		addRace(finale);
		addRace(finale);
		assertHomes(finale, alpha, delta);

		// when
		var changes = selections.turnForSeeds(stored(semi).getRound().getPlayoff(), new PlayoffCarSelectionService.Seeds(
				Map.of(alpha.getId(), 1, bravo.getId(), 2, charlie.getId(), 3, delta.getId(), 4),
				Map.of(alpha.getId(), 4, bravo.getId(), 3, charlie.getId(), 2, delta.getId(), 1)), List.of());

		// then
		assertHomes(semi, alpha);
		assertHomes(otherSemi, charlie);
		assertHomes(finale, delta, alpha);
		assertThat(changes.kept()).containsExactly(name(semi, alpha, bravo) + " (has results)", name(otherSemi, charlie, delta) + " (decided)");
		assertThat(changes.turned()).containsExactly(name(finale, alpha, delta));
		assertThat(changes.sentences()).startsWith(". Home and away turned: ").contains(". Home and away kept: ");
	}

	@Test
	void givenAStartedBracket_whenEveryBetterSeedChanges_thenOnlyTheOpenMatchupWithoutResultsTurns() {
		// given
		var teams = java.util.stream.IntStream.range(0, 8).mapToObj(i -> testHelper.createTeam("Test HomeSides Started " + i + " " + id, "Test_HS" + i + "_" + id)).toList();
		var other = testHelper.createSeason("Test_HomeSidesStarted_" + id);
		teams.forEach(other::addTeam);
		seasonRepository.saveAndFlush(other);
		var bracket = playoffService.createPlayoff(other.getId(), "Test HomeSides Started " + id, 8);
		var quarterfinals = bracket.getRounds().getFirst().getMatchups();
		assertThat(startedSeeds(bracket, quarterfinals, teams, 1, 5, 2, 6, 3, 7, 4, 8).turned()).isEmpty();
		var decided = quarterfinals.get(0);
		var walkover = quarterfinals.get(1);
		var driven = quarterfinals.get(2);
		var byHand = quarterfinals.get(3);
		for (var matchup : List.of(decided, walkover, driven, byHand)) addRace(matchup);
		playoffService.setWinnerManually(decided.getId(), teams.get(0).getId(), "Test");
		playoffService.declareWalkover(walkover.getId(), teams.get(2).getId(), null);
		var race = legs(driven).getFirst();
		entityManager.persist(new org.ctc.domain.model.RaceResult(race, testHelper.createDriver("Test_HomeSides_S_" + id, "Test Started"), 1, 1, false));
		swaps.confirmMatchup(byHand.getId(), teams.get(6).getId());
		var open = stored(decided).getNextMatchup();
		playoffService.setRoundLegs(open.getRound().getId(), 2);
		addRace(open);
		addRace(open);
		assertHomes(open, teams.get(0), teams.get(3));

		// when
		var changes = startedSeeds(bracket, quarterfinals, teams, 5, 1, 6, 2, 7, 3, 8, 4);

		// then
		assertHomes(decided, teams.get(0));
		assertHomes(walkover, teams.get(2));
		assertHomes(driven, teams.get(4));
		assertHomes(byHand, teams.get(6));
		assertHomes(open, teams.get(3), teams.get(0));
		assertThat(changes.turned()).containsExactly(name(stored(open), teams.get(0), teams.get(3)));
		assertThat(changes.kept()).containsExactly(name(decided, teams.get(0), teams.get(1)) + " (decided)", name(walkover, teams.get(2), teams.get(3)) + " (decided)",
				name(driven, teams.get(4), teams.get(5)) + " (has results)", name(byHand, teams.get(6), teams.get(7)) + " (set by hand)");
		assertThat(seeding.getSeedingData(bracket.getId()).seedNumber(teams.get(1).getId())).isEqualTo(1);
		assertThat(stored(race).getResults()).as("the result stays").hasSize(1);
	}

	@Test
	void givenASeedStoredForAReplacedTeam_whenARaceIsAdded_thenTheSuccessorIsAtHomeByIt() {
		// given
		var successor = testHelper.createTeam("Test HomeSides Successor " + id, "Test_HSX_" + id);
		season = seasonRepository.findById(season.getId()).orElseThrow();
		season.addTeam(successor);
		seasonRepository.saveAndFlush(season);
		seeds(2, 1, 3, 4);
		var places = season.getSeasonTeams();
		places.stream().filter(place -> place.getTeam().getId().equals(bravo.getId())).findFirst().orElseThrow()
				.setSuccessor(places.stream().filter(place -> place.getTeam().getId().equals(successor.getId())).findFirst().orElseThrow());
		stored(semi).setTeam2(successor);
		entityManager.flush();

		// when
		addRace(semi);

		// then
		assertHomes(semi, successor);
	}

	@Test
	void givenAMatchupThatCannotTurn_whenTheNumbersChange_thenTheyAreSavedAndItKeepsItsSides() {
		// given
		seeds(1, 2, 3, 4);
		regularHomeRace(bravo, track, null);
		var blocked = addRace(semi);
		assertThat(save(blocked, track, null, null).success()).isTrue();
		var live = addRace(otherSemi);
		telemetry.remember(live.getId(), Map.of(UUID.randomUUID(), 1), java.util.Set.of(), false, null);

		// when
		SideChanges changes;
		try {
			changes = seeds(2, 1, 4, 3);
		} finally {
			telemetry.forget(live.getId());
		}

		// then
		assertHomes(semi, alpha);
		assertHomes(otherSemi, charlie);
		assertThat(changes.kept()).containsExactly(
				name(semi, alpha, bravo) + " (%1$s cannot be at home in Race 1 with %2$s: %1$s has already used %2$s this season)".formatted(bravo.getShortName(), track.getName()),
				name(otherSemi, charlie, delta) + " (Live scoring of Race 1 is running. Save its results first)");
		assertThat(seeding.getSeedingData(playoff.getId()).seedNumbers()).containsEntry(bravo.getId(), 1).containsEntry(delta.getId(), 3);
	}

	@Test
	void givenTwoMatchupsThatWouldGiveOneTeamATrackTwice_whenTheNumbersChange_thenOnlyTheFirstTurns() {
		// given
		var first = addRace(semi);
		stored(finale).setTeam1(bravo);
		stored(finale).setTeam2(charlie);
		var last = addRace(finale);
		last.seatPlayoffTeams(true);
		raceRepository.saveAndFlush(last);
		assertThat(save(first, track, null, null).success()).isTrue();
		var saved = save(last, track, null, null);
		assertThat(saved.success()).as(saved.message()).isTrue();

		// when
		var changes = selections.turnForSeeds(stored(semi).getRound().getPlayoff(), new PlayoffCarSelectionService.Seeds(
				Map.of(alpha.getId(), 1, bravo.getId(), 3, charlie.getId(), 2), Map.of(alpha.getId(), 3, bravo.getId(), 1, charlie.getId(), 2)), List.of());

		// then
		assertHomes(semi, bravo);
		assertHomes(finale, charlie);
		assertThat(changes.turned()).hasSize(1);
		assertThat(changes.kept()).singleElement().asString().contains(bravo.getShortName() + " has already used " + track.getName());
	}

	private static String name(PlayoffMatchup matchup, Team first, Team second) {
		return "%s %s vs %s".formatted(matchup.getRound().getLabel(), first.getShortName(), second.getShortName());
	}

	private org.ctc.admin.service.HomeSideSwapService.Swapped swap(PlayoffMatchup matchup) {
		var home = playoffService.getMatchupDetail(matchup.getId()).homeSide();
		return swaps.swapMatchup(matchup.getId(), home == null ? UUID.randomUUID() : home.teamId());
	}

	private SideChanges startedSeeds(Playoff bracket, List<PlayoffMatchup> matchups, List<Team> teams, int... numbers) {
		return seeding.saveSeed(bracket.getId(), java.util.stream.IntStream.range(0, numbers.length)
				.mapToObj(i -> new PlayoffSeedingService.SeedEntry(matchups.get(i / 2).getId(), i % 2 + 1, teams.get(i).getId(), numbers[i])).toList());
	}

	private SideChanges seeds(int ofAlpha, int ofBravo, int ofCharlie, int ofDelta) {
		return seeding.saveSeed(playoff.getId(), List.of(new PlayoffSeedingService.SeedEntry(semi.getId(), 1, alpha.getId(), ofAlpha),
				new PlayoffSeedingService.SeedEntry(semi.getId(), 2, bravo.getId(), ofBravo),
				new PlayoffSeedingService.SeedEntry(otherSemi.getId(), 1, charlie.getId(), ofCharlie),
				new PlayoffSeedingService.SeedEntry(otherSemi.getId(), 2, delta.getId(), ofDelta)));
	}

	private void score(Race race) {
		if (alphaDriver == null) {
			alphaDriver = testHelper.createDriver("Test_HomeSides_A_" + id, "Test Alpha");
			bravoDriver = testHelper.createDriver("Test_HomeSides_B_" + id, "Test Bravo");
			testHelper.createSeasonDriver(season, alphaDriver, alpha);
			testHelper.createSeasonDriver(season, bravoDriver, bravo);
			entityManager.flush();
			entityManager.clear();
		}
		raceService.saveResults(race.getId(), List.of(
				new RaceService.RaceResultData(bravoDriver.getId(), bravoDriver.getPsnId(), "", 1, 1, true),
				new RaceService.RaceResultData(alphaDriver.getId(), alphaDriver.getPsnId(), "", 2, 2, false)));
	}

	private void assertHome(Race race, Team home) {
		entityManager.flush();
		entityManager.clear();
		assertThat(stored(race).getHomeTeam().getShortName()).as("home team").isEqualTo(home.getShortName());
	}

	private void penalty(Race race, int home, int away) {
		entityManager.persist(new RacePenaltyRevision(stored(race), 1, home, away, 0, 0, "Test penalty", "Test manager", "0".repeat(64)));
		entityManager.flush();
		entityManager.clear();
	}

	@Test
	void givenABroadcast_whenTheSeedingIsSaved_thenOnlyAnotherPairLosesIt() {
		// given
		var first = stored(semi);
		first.setStreamLink("https://example.test/a");
		first.setStreamer("Test streamer");
		var other = stored(otherSemi);
		other.setStreamLink("https://example.test/b");
		entityManager.flush();
		entityManager.clear();

		// when
		var swapped = seeding.saveSeed(playoff.getId(), slots(bravo, alpha, charlie, delta));

		// then
		assertThat(swapped.withoutBroadcast()).as("the same pair").isEmpty();
		assertThat(stored(semi).getStreamLink()).isEqualTo("https://example.test/a");

		// when
		var changed = seeding.saveSeed(playoff.getId(), slots(bravo, charlie, alpha, delta));

		// then
		assertThat(changed.withoutBroadcast()).hasSize(2);
		assertThat(changed.sentences()).contains("Stream link and streamer of the former teams removed", bravo.getShortName() + " vs " + alpha.getShortName());
		assertThat(stored(semi).hasBroadcast()).isFalse();
		assertThat(stored(otherSemi).hasBroadcast()).isFalse();
	}

	@Test
	void givenABroadcastOfAMatchWithoutBothTeams_whenTheTeamsArrive_thenItStays() {
		// given
		stored(finale).setStreamLink("https://example.test/final");
		entityManager.flush();
		entityManager.clear();

		// when
		playoffService.setWinnerManually(semi.getId(), alpha.getId(), "Test adjudication");
		playoffService.setWinnerManually(otherSemi.getId(), charlie.getId(), "Test adjudication");

		// then
		assertThat(stored(finale).isReady()).isTrue();
		assertThat(stored(finale).getStreamLink()).isEqualTo("https://example.test/final");
	}

	@Test
	void givenABroadcast_whenATeamLeavesItsSlotInTheSeeding_thenItIsRemoved() {
		// given
		broadcast(semi);

		// when
		var cleared = seeding.saveSeed(playoff.getId(), List.of(new PlayoffSeedingService.SeedEntry(semi.getId(), 2, null, null)));

		// then
		assertThat(cleared.sentences()).contains(alpha.getShortName() + " vs " + bravo.getShortName());
		assertThat(stored(semi).hasBroadcast()).isFalse();
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void givenABroadcastOfTheFinal_whenASemifinalIsReopenedAndDecidedAgain_thenTheUndoRemovesIt(boolean sameWinner) {
		// given
		decideSemifinals();
		broadcast(finale);

		// when
		playoffService.reopen(semi.getId(), "Test correction");

		// then
		assertThat(stored(finale).hasBroadcast()).as("a known team left").isFalse();

		// when
		playoffService.setWinnerManually(semi.getId(), (sameWinner ? alpha : bravo).getId(), "Test adjudication");

		// then
		assertThat(stored(finale).isReady()).isTrue();
		assertThat(stored(finale).hasBroadcast()).isFalse();
	}

	@Test
	void givenABroadcastOfTheFinal_whenTheScoreOfASemifinalIsCorrectedWithTheSameWinner_thenOnlyTheMatchThatKeptItsTeamsKeepsIt() {
		// given
		playoffService.setRoundLegs(semi.getRound().getId(), 1);
		var race = addRace(semi);
		score(race);
		playoffService.determineWinner(semi.getId());
		playoffService.setWinnerManually(otherSemi.getId(), charlie.getId(), "Test adjudication");
		broadcast(semi);
		broadcast(finale);

		// when / then
		assertThatThrownBy(() -> score(race)).hasMessageContaining("Reopen it before");
		assertThat(stored(finale).getStreamLink()).as("a refused correction").isEqualTo("https://example.test/a");

		// when
		playoffService.reopen(semi.getId(), "Test correction");
		raceService.saveResults(race.getId(), List.of(
				new RaceService.RaceResultData(bravoDriver.getId(), bravoDriver.getPsnId(), "", 1, 2, false),
				new RaceService.RaceResultData(alphaDriver.getId(), alphaDriver.getPsnId(), "", 3, 1, true)));
		playoffService.determineWinner(semi.getId());

		// then
		assertThat(stored(semi).getWinner().getId()).isEqualTo(bravo.getId());
		assertThat(stored(semi).getStreamLink()).as("its teams never changed").isEqualTo("https://example.test/a");
		assertThat(stored(semi).getStreamer()).isEqualTo("Test streamer");
		assertThat(stored(finale).isReady()).isTrue();
		assertThat(stored(finale).hasBroadcast()).as("the reopened winner had left the final").isFalse();
	}

	private void decideSemifinals() {
		playoffService.setWinnerManually(semi.getId(), alpha.getId(), "Test adjudication");
		playoffService.setWinnerManually(otherSemi.getId(), charlie.getId(), "Test adjudication");
	}

	private void broadcast(PlayoffMatchup matchup) {
		playoffService.updateBroadcast(matchup.getId(), "https://example.test/a", "Test streamer");
		entityManager.flush();
		entityManager.clear();
	}

	private List<PlayoffSeedingService.SeedEntry> slots(Team first, Team second, Team third, Team fourth) {
		return List.of(new PlayoffSeedingService.SeedEntry(semi.getId(), 1, first.getId(), null), new PlayoffSeedingService.SeedEntry(semi.getId(), 2, second.getId(), null),
				new PlayoffSeedingService.SeedEntry(otherSemi.getId(), 1, third.getId(), null), new PlayoffSeedingService.SeedEntry(otherSemi.getId(), 2, fourth.getId(), null));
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
