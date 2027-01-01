package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PlacementMatches;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.PlayoffRound;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.PlayoffRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/** Plays brackets in which beaten teams play on. Team i beats every team with a higher number. */
@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class PlacementBracketIT {

	@Autowired private org.ctc.domain.service.RecordedIncidentService recordedIncidents;
	@Autowired private PlayoffService playoffService;
	@Autowired private PlayoffSeedingService seedingService;
	@Autowired private PlayoffBracketViewService bracketViews;
	@Autowired private StandingsService standingsService;
	@Autowired private TeamStatsService teamStatsService;
	@Autowired private SeasonPhaseService seasonPhaseService;
	@Autowired private PlayoffRepository playoffRepository;
	@Autowired private SeasonRepository seasonRepository;
	@Autowired private TestHelper testHelper;
	@Autowired private org.ctc.trailer.TrailerViewService trailerViews;
	@Autowired private EntityManager entityManager;
	@Autowired private PowerRankingService powerRankings;
	@Autowired private org.ctc.domain.repository.PhaseTeamRepository phaseTeams;
	@Autowired private org.ctc.domain.repository.RaceRepository raceRepository;
	@Autowired private org.ctc.domain.repository.MatchdayRepository matchdayRepository;
	@org.springframework.test.context.bean.override.mockito.MockitoSpyBean private org.ctc.domain.repository.IncidentMatchContextRepository incidentContexts;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private final List<Team> teams = new ArrayList<>();
	private Season season;

	@BeforeEach
	void createSeasonWithEightTeams() {
		season = testHelper.createSeason("Test_Placement_" + id);
		for (int i = 1; i <= 8; i++) {
			var team = testHelper.createTeam("Test Placement " + i + " " + id, "Test_P" + i + "_" + id);
			teams.add(team);
			season.addTeam(team);
		}
		seasonRepository.save(season);
	}

	@Test
	void givenTopEightWithEveryPlace_whenAllMatchupsAreDecided_thenEveryTeamHasItsPlaceAndOneIsChampion() {
		// given
		var playoff = playoff(8, PlacementMatches.ALL);
		seat(playoff, 0, 7, 3, 4, 1, 6, 2, 5);

		// when
		playAll(playoff);

		// then
		assertThat(playoff.getRounds()).extracting(PlayoffRound::getLabel).containsExactly("Quarterfinal", "Semifinal",
				"Final", "3rd Place Match", "Places 5-8", "5th Place Match", "7th Place Match");
		var view = bracketViews.getBracketView(playoff.getId());
		assertThat(view.sections()).extracting(PlayoffBracketViewService.SectionView::title)
				.containsExactly(null, "Places 3-4", "Places 5-8");
		assertThat(view.places()).extracting(PlayoffBracketViewService.PlaceView::place).containsExactly(1, 2, 3, 4, 5, 6, 7, 8);
		assertThat(view.places()).extracting(PlayoffBracketViewService.PlaceView::teamShortName)
				.containsExactlyElementsOf(teams.stream().map(Team::getShortName).toList());
		assertThat(teams).extracting(this::result).containsExactly("Champion", "Final", "3rd place", "4th place", "5th place",
				"6th place", "7th place", "8th place");
	}

	@Test
	void givenDecidedFinalFourWithoutPlacementMatches_whenAdded_thenBeatenTeamsAreSeatedAndDecisionsStay() {
		// given
		var playoff = playoff(4, PlacementMatches.NONE);
		seat(playoff, 0, 3, 1, 2);
		playAll(playoff);
		assertThat(bracketViews.getBracketView(playoff.getId()).playsForPlaces()).as("only the title is played for").isFalse();

		// when
		playoffService.addPlacementMatches(playoff.getId(), PlacementMatches.ALL);
		entityManager.flush();

		// then
		var thirdPlace = matchup(playoff, "3rd Place Match", 0);
		assertThat(thirdPlace.getTeam1()).isEqualTo(teams.get(3));
		assertThat(thirdPlace.getTeam2()).isEqualTo(teams.get(2));
		assertThat(matchup(playoff, "Final", 0).getWinner()).isEqualTo(teams.get(0));
		assertThat(playoffService.missingPlacementMatches(playoff.getId())).isEmpty();
		assertThatThrownBy(() -> playoffService.addPlacementMatches(playoff.getId(), PlacementMatches.ALL))
				.isInstanceOf(BusinessRuleException.class);
	}

	@Test
	void givenTopEightWithThirdPlaceOnly_whenEveryPlaceIsAdded_thenOnlyTheMissingRoundsAreCreated() {
		// given
		var playoff = playoff(8, PlacementMatches.NONE);
		seat(playoff, 0, 7, 3, 4, 1, 6, 2, 5);
		assertThat(playoffService.missingPlacementMatches(playoff.getId()))
				.containsExactly(PlacementMatches.ALL, PlacementMatches.THIRD_PLACE);
		playoffService.addPlacementMatches(playoff.getId(), PlacementMatches.THIRD_PLACE);
		playAll(playoff);

		// when
		playoffService.addPlacementMatches(playoff.getId(), PlacementMatches.ALL);

		// then
		assertThat(playoff.getRounds()).hasSize(7).extracting(PlayoffRound::getRoundIndex).doesNotHaveDuplicates();
		assertThat(matchup(playoff, "3rd Place Match", 0).getWinner()).isEqualTo(teams.get(2));
		assertThat(List.of(matchup(playoff, "Places 5-8", 0), matchup(playoff, "Places 5-8", 1)))
				.extracting(PlayoffMatchup::getTeam1, PlayoffMatchup::getTeam2)
				.containsExactly(org.assertj.core.groups.Tuple.tuple(teams.get(7), teams.get(4)),
						org.assertj.core.groups.Tuple.tuple(teams.get(6), teams.get(5)));
	}

	@Test
	void givenPlayoffAndPlacementRound_whenPlayed_thenPlacesFollowAndThePlayoffStaysTheSeasonsPlayoff() {
		// given
		var playoff = playoff(4, PlacementMatches.ALL);
		var placement = placement(4, 5);
		seat(playoff, 0, 3, 1, 2);
		assertThatThrownBy(() -> seedingService.autoSeedBracket(placement.getId())).hasMessageContaining("needs seed numbers");
		seat(placement, 4, 7, 5, 6);

		// when
		playAll(playoff);
		playAll(placement);

		// then
		assertThat(playoffRepository.findBySeasonId(season.getId())).contains(playoff);
		assertThat(playoffRepository.findAllBySeasonId(season.getId())).containsExactly(playoff, placement);
		assertThat(placement.getRounds()).extracting(PlayoffRound::getBestOfLegs).containsOnly(2);
		assertThat(bracketViews.getBracketView(placement.getId()).places()).extracting(PlayoffBracketViewService.PlaceView::teamShortName)
				.containsExactlyElementsOf(teams.subList(4, 8).stream().map(Team::getShortName).toList());
		assertThat(TeamStatsService.playoffResult(placement.getRounds(), teams.get(4)::equals)).isEqualTo("5th place");
		assertThat(standingsService.calculateAlltimeStandings(List.of(season)))
				.filteredOn(row -> row.getTeam().equals(teams.get(4))).singleElement()
				.satisfies(row -> assertThat(row.getWins()).as("wins in the placement round").isEqualTo(2));
		assertThat(playoffService.bracketPath(placement.getId())).isEqualTo("/admin/playoffs/" + placement.getId());
		assertThatThrownBy(() -> seasonPhaseService.delete(placement.getPhase().getId()))
				.isInstanceOf(BusinessRuleException.class).hasMessage("The bracket has decided matchups. Reopen them first.");
		assertThat(teamStatsService.bracketResult(placement.getPhase().getId(), teams.get(6).getId())).contains("7th place");
	}

	@Test
	void givenUndecidedBracketWithSeeds_whenItsPhaseIsDeleted_thenANewOneCanBeCreated() {
		// given
		var wrong = placement(4, 5);
		seat(wrong, 4, 7, 5, 6);
		seedingService.saveSeedNumbers(wrong.getId(), java.util.Map.of(teams.get(4).getId(), 1));
		UUID wrongPhase = wrong.getPhase().getId();
		entityManager.flush();
		entityManager.clear();

		// when
		seasonPhaseService.delete(wrongPhase);

		// then
		assertThat(playoffRepository.findAllBySeasonId(season.getId())).isEmpty();
		assertThat(placement(8, 9).getRounds()).hasSize(7);
	}

	@Test
	void givenABracketPhase_whenEdited_thenNameDatesAndDurationReachTheBracket() {
		// given
		var bracket = placement(4, 5);
		var phase = bracket.getPhase();
		var start = java.time.LocalDate.of(2023, 11, 1);

		// when
		seasonPhaseService.update(phase.getId(), phase.getLayout(), phase.getFormat(), null, null, start, start.plusDays(7), null, 2,
				60, "Test Renamed Round", null);

		// then
		assertThat(bracket).extracting(Playoff::getName, Playoff::getStartDate, Playoff::getEndDate, Playoff::getEventDurationMinutes)
				.containsExactly("Test Renamed Round", start, start.plusDays(7), 60);
	}

	@Test
	void givenDecidedSemifinal_whenReopened_thenBothTeamsLoseTheirNextSlots() {
		// given
		var playoff = playoff(4, PlacementMatches.ALL);
		seat(playoff, 0, 3, 1, 2);
		var semifinal = matchup(playoff, "Semifinal", 0);
		win(semifinal, teams.get(0));

		// when
		playoffService.reopen(semifinal.getId(), "Wrong winner");

		// then
		assertThat(matchup(playoff, "Final", 0).getTeam1()).isNull();
		assertThat(matchup(playoff, "3rd Place Match", 0).getTeam1()).isNull();
	}

	@Test
	void givenDecidedPlacementMatch_whenItsSemifinalIsReopened_thenRejected() {
		// given
		var playoff = playoff(4, PlacementMatches.ALL);
		seat(playoff, 0, 3, 1, 2);
		win(matchup(playoff, "Semifinal", 0), teams.get(0));
		win(matchup(playoff, "Semifinal", 1), teams.get(1));
		win(matchup(playoff, "3rd Place Match", 0), teams.get(2));

		// when / then
		assertThatThrownBy(() -> playoffService.reopen(matchup(playoff, "Semifinal", 0).getId(), "Wrong winner"))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("later matchup already has results or a winner");
	}

	@Test
	void givenByesInTheFirstRound_whenPlacementTeamsMiss_thenTheirOpponentsAdvanceOnAByeOnceNobodyCanCome() {
		// given
		var playoff = playoff(8, PlacementMatches.ALL);
		seat(playoff, 0, null, 3, 4, 1, 6, 2, 5);
		playoffService.declareBye(matchup(playoff, "Quarterfinal", 0).getId());
		var placementSemifinal = matchup(playoff, "Places 5-7", 0);
		assertThatThrownBy(() -> playoffService.declareBye(placementSemifinal.getId())).isInstanceOf(IllegalStateException.class);
		win(matchup(playoff, "Quarterfinal", 1), teams.get(3));

		// when
		playoffService.declareBye(placementSemifinal.getId());

		// then
		assertThat(matchup(playoff, "5th Place Match", 0).getTeam1()).isEqualTo(teams.get(4));
		assertThat(matchup(playoff, "7th Place Match", 0).getTeam1()).as("a bye beats nobody").isNull();
		win(matchup(playoff, "Quarterfinal", 2), teams.get(1));
		win(matchup(playoff, "Quarterfinal", 3), teams.get(2));
		win(matchup(playoff, "Places 5-7", 1), teams.get(5));
		assertThat(result(teams.get(6))).as("nobody is left for the match").isEqualTo("7th place");
		playoffService.declareBye(matchup(playoff, "7th Place Match", 0).getId());
		assertThat(result(teams.get(6))).as("a declared bye settles the same place").isEqualTo("7th place");
	}

	@Test
	void givenFiveTeamsFromPlaceNine_whenByesAreDeclaredAndReopened_thenRoundsAndMatchdaysFollow() {
		// given
		var bracket = placement(8, 9);
		seat(bracket, 0, null, 3, 4, 1, null, 2, null);
		var opening = matchup(bracket, "Places 9-16", 1);
		var race = playoffService.addRaceToMatchup(opening.getId(), null, null, null);
		var byHand = playoffService.addRaceToMatchup(opening.getId(), null, null, null).getMatchday();
		byHand.setLabel("Test Night Race");
		assertThat(race.getMatchday().getLabel()).isEqualTo("Places 9-16 - Match 2 - Race 1");
		playoffService.declareBye(matchup(bracket, "Places 9-16", 0).getId());
		playoffService.declareBye(matchup(bracket, "Places 9-16", 2).getId());
		assertThat(opening.getRound().getLabel()).as("one slot is still open").isEqualTo("Places 9-16");

		// when
		var last = matchup(bracket, "Places 9-16", 3);
		playoffService.declareBye(last.getId());

		// then
		assertThat(labels(bracket)).containsExactly("Places 9-13", "Places 9-12", "9th Place Match", "11th Place Match", "Places 13-16",
				"13th Place Match", "15th Place Match");
		assertThat(race.getMatchday().getLabel()).as("the only match has no number").isEqualTo("Places 9-13 - Race 1");
		assertThat(byHand.getLabel()).isEqualTo("Test Night Race");

		// when
		playoffService.reopen(last.getId(), "Another team joins");

		// then
		assertThat(labels(bracket)).startsWith("Places 9-16", "Places 9-12");
		assertThat(race.getMatchday().getLabel()).isEqualTo("Places 9-16 - Match 2 - Race 1");
	}

	@Test
	void givenFiveTeamsFromPlaceNine_whenPlayed_thenUnusedRoundsAreHiddenAndTheThirteenthPlaceIsSettled() {
		// given
		var bracket = fiveTeamsFromPlaceNine();

		// when
		var beaten = teams.get(4);
		win(matchup(bracket, "Places 9-13", 1), teams.get(3));

		// then
		var view = bracketViews.getBracketView(bracket.getId());
		assertThat(view.rounds()).extracting(PlayoffBracketViewService.RoundView::label)
				.containsExactly("Places 9-13", "Places 9-12", "9th Place Match", "11th Place Match");
		assertThat(view.sections()).extracting(PlayoffBracketViewService.SectionView::title).containsExactly(null, "Places 11-12");
		assertThat(playoffService.getPlayoffDetailData(bracket.getId()).roundsWithMatch()).hasSize(4);
		assertThat(view.places()).singleElement().satisfies(place -> {
			assertThat(place.place()).isEqualTo(13);
			assertThat(place.teamId()).isEqualTo(beaten.getId());
		});
		assertThat(TeamStatsService.playoffResult(bracket.getRounds(), beaten::equals)).isEqualTo("13th place");
		assertThat(PlayoffPlaces.counted(season, List.of(bracket), java.util.Map.of())).containsEntry(beaten.getId(), 13);
	}

	@Test
	void givenByesInHiddenRounds_whenTheMatchIsReopened_thenTheyAreReopenedWithIt() {
		// given
		var bracket = fiveTeamsFromPlaceNine();
		var opening = matchup(bracket, "Places 9-13", 1);
		win(opening, teams.get(3));
		playoffService.declareBye(matchup(bracket, "Places 13-16", 0).getId());
		playoffService.declareBye(matchup(bracket, "13th Place Match", 0).getId());

		// when
		playoffService.reopen(opening.getId(), "Wrong winner");

		// then
		assertThat(opening.isComplete()).isFalse();
		var hidden = List.of(matchup(bracket, "Places 13-16", 0), matchup(bracket, "13th Place Match", 0));
		assertThat(hidden).noneMatch(PlayoffMatchup::isSettled).noneMatch(match -> match.getTeam1() != null || match.getTeam2() != null);
		win(opening, teams.get(4));
		assertThat(bracketViews.getBracketView(bracket.getId()).places()).extracting(PlayoffBracketViewService.PlaceView::teamId)
				.containsExactly(teams.get(3).getId());
	}

	@Test
	void givenFiveTeamsFromPlaceNine_whenTheBracketIsPlayed_thenItsMatchdaysCountTheMatches() {
		// given
		var bracket = fiveTeamsFromPlaceNine();
		win(matchup(bracket, "Places 9-13", 1), teams.get(3));

		// when
		var first = playoffService.addRaceToMatchup(matchup(bracket, "Places 9-12", 0).getId(), null, null, null);
		var second = playoffService.addRaceToMatchup(matchup(bracket, "Places 9-12", 1).getId(), null, null, null);
		playoffService.setRoundLegs(matchup(bracket, "Places 9-12", 0).getRound().getId(), 1);

		// then
		assertThat(List.of(first, second)).extracting(race -> race.getMatchday().getLabel()).containsExactly("Places 9-12 - Match 1", "Places 9-12 - Match 2");
	}

	@Test
	void givenSixTeamsInTheMainBracket_whenAllByesAreDeclared_thenQuarterfinalsKeepTheirNumberAndTheSiteHidesTheRoundOfByes() {
		// given
		var playoff = playoff(8, PlacementMatches.ALL);
		seat(playoff, 0, null, 3, 4, 1, null, 2, 5);
		playoffService.declareBye(matchup(playoff, "Quarterfinal", 0).getId());
		playoffService.declareBye(matchup(playoff, "Quarterfinal", 2).getId());
		var quarterfinal = playoffService.addRaceToMatchup(matchup(playoff, "Quarterfinal", 1).getId(), null, null, null);

		// when
		win(matchup(playoff, "Quarterfinal", 1), teams.get(3));
		win(matchup(playoff, "Quarterfinal", 3), teams.get(2));

		// then
		assertThat(quarterfinal.getMatchday().getLabel()).isEqualTo("Quarterfinal 2");
		assertThat(labels(playoff)).containsExactly("Quarterfinal", "Semifinal", "Final", "3rd Place Match", "Places 5-6", "5th Place Match", "7th Place Match");
		var view = bracketViews.getBracketView(playoff.getId());
		assertThat(view.rounds()).extracting(PlayoffBracketViewService.RoundView::label).as("byes are declared here").contains("Places 5-6");
		assertThat(playoffService.getPlayoffDetailData(playoff.getId()).roundsWithMatch()).extracting(PlayoffRound::getLabel)
				.as("no graphics without a match").containsExactly("Quarterfinal", "Semifinal", "Final", "3rd Place Match", "5th Place Match");
		assertThat(trailerViews.forPlayoff(playoff)).as("no trailer without a match").hasSize(5)
				.doesNotContainKey(matchup(playoff, "Places 5-6", 0).getRound().getId());
		assertThat(view.withMatchesOnly().rounds()).extracting(PlayoffBracketViewService.RoundView::label).doesNotContain("Places 5-6").contains("5th Place Match");
		assertThat(view.withMatchesOnly().sections()).extracting(PlayoffBracketViewService.SectionView::title).containsExactly(null, "Places 3-4", "Places 5-6");
		assertThat(view.places()).as("both beaten teams still meet").isEmpty();
	}

	@ParameterizedTest
	@CsvSource({"1, false", "1, true", "9, false", "9, true"})
	void givenSixTeamsWithBothByesInOneHalf_whenTheLastMatchIsDecided_thenItsLoserTakesTheLastPlace(int bestPlace, boolean byeDeclared) {
		// given
		var bracket = bestPlace == 1 ? playoff(8, PlacementMatches.ALL) : placement(8, bestPlace);
		seat(bracket, 0, null, 1, null, 2, 5, 3, 4);
		var opening = bracket.getRounds().getFirst();
		for (int position : new int[] {0, 1}) playoffService.declareBye(opening.getMatchups().get(position).getId());
		for (int position : new int[] {2, 3}) win(opening.getMatchups().get(position), teams.get(position));
		var last = matchup(bracket, PlayoffRaceNames.range(bestPlace + 4, bestPlace + 5), 1);

		// when
		win(last, teams.get(4));
		if (byeDeclared) playoffService.declareBye(last.getLoserNextMatchup().getId());

		// then
		var beaten = teams.get(5);
		int sixth = bestPlace + 5;
		assertThat(PlayoffPlaces.decided(bracket)).contains(new PlayoffPlaces.Place(sixth, beaten), new PlayoffPlaces.Place(sixth - 1, teams.get(4)));
		assertThat(TeamStatsService.playoffResult(bracket.getRounds(), beaten::equals)).isEqualTo(sixth + "th place");
		assertThat(PlayoffPlaces.counted(season, List.of(bracket), java.util.Map.of())).containsEntry(beaten.getId(), sixth);
	}

	@Test
	void givenFourTeamsInEightSlots_whenAllByesAreDeclared_thenOnlyTheRoundWithMatchesHasGraphics() {
		// given
		var bracket = placement(8, 9);
		seat(bracket, 0, null, 1, null, 2, null, 3, null);

		// when
		for (var matchup : bracket.getRounds().getFirst().getMatchups()) playoffService.declareBye(matchup.getId());

		// then
		assertThat(labels(bracket)).startsWith("Places 9-12", "Places 9-12");
		assertThat(playoffService.getPlayoffDetailData(bracket.getId()).roundsWithMatch()).filteredOn(round -> round.getLabel().equals("Places 9-12"))
				.containsExactly(bracket.getRounds().get(1));
		assertThat(bracketViews.getBracketView(bracket.getId()).rounds()).extracting(PlayoffBracketViewService.RoundView::adminLabel)
				.startsWith("Places 9-12 (byes only)", "Places 9-12", "9th Place Match");
	}

	@Test
	void givenBothRacesOfAMatchOnOneMatchday_whenByesAreDeclared_thenItIsRenamedAndASharedDayStays() {
		// given
		var bracket = placement(8, 9);
		seat(bracket, 0, null, 3, 4, 1, null, 2, 5);
		var both = playoffService.addRaceToMatchup(matchup(bracket, "Places 9-16", 1).getId(), null, null, null);
		playoffService.addRaceToMatchup(matchup(bracket, "Places 9-16", 1).getId(), null, null, null).setMatchday(both.getMatchday());
		both.getMatchday().setLabel("Places 9-16 - Match 2");
		var shared = new org.ctc.domain.model.Matchday(bracket.getPhase(), "Places 9-16 - Match 4", 900);
		entityManager.persist(shared);
		for (int position : new int[] {1, 3}) {
			playoffService.setRoundLegs(bracket.getRounds().getFirst().getId(), 3);
			playoffService.addRaceToMatchup(matchup(bracket, "Places 9-16", position).getId(), null, null, null).setMatchday(shared);
		}
		entityManager.flush();

		// when
		for (int position : new int[] {0, 2}) playoffService.declareBye(matchup(bracket, "Places 9-16", position).getId());

		// then
		assertThat(both.getMatchday().getLabel()).isEqualTo("Places 9-14 - Match 1");
		assertThat(shared.getLabel()).as("races of two matchups").isEqualTo("Places 9-16 - Match 4");
	}

	@Test
	void givenRaceInAMatchupWithoutAMatch_whenByesAreDeclared_thenItsMatchdayKeepsTheName() {
		// given
		var bracket = placement(8, 9);
		seat(bracket, 0, null, 3, 4, 1, null, 2, 5);
		var bye = matchup(bracket, "Places 9-16", 0);
		playoffService.declareBye(bye.getId());
		var old = new org.ctc.domain.model.Race();
		old.setMatchday(new org.ctc.domain.model.Matchday(bracket.getPhase(), "Places 9-16 - Match 1", 900));
		old.setPlayoffMatchup(bye);
		entityManager.persist(old.getMatchday());
		entityManager.persist(old);

		// when
		playoffService.declareBye(matchup(bracket, "Places 9-16", 2).getId());

		// then
		assertThat(old.getMatchday().getLabel()).isEqualTo("Places 9-16 - Match 1");
		assertThat(PlayoffRaceNames.matchdayLabel(bye, 1)).isEqualTo("Places 9-14 - Race 1");
	}

	@Test
	void givenSixTeamsFromPlaceNine_whenAllByesAreDeclared_thenTheMatchesAreCountedWithoutThem() {
		// given
		var bracket = placement(8, 9);
		seat(bracket, 0, null, 3, 4, 1, null, 2, 5);
		var first = playoffService.addRaceToMatchup(matchup(bracket, "Places 9-16", 1).getId(), null, null, null);
		var second = playoffService.addRaceToMatchup(matchup(bracket, "Places 9-16", 3).getId(), null, null, null);
		var taken = new org.ctc.domain.model.Matchday(bracket.getPhase(), "Places 9-14 - Match 1 - Race 1", 900);
		entityManager.persist(taken);

		// when
		playoffService.declareBye(matchup(bracket, "Places 9-16", 0).getId());
		playoffService.declareBye(matchup(bracket, "Places 9-16", 2).getId());

		// then
		assertThat(List.of(first, second)).extracting(race -> race.getMatchday().getLabel())
				.containsExactly("Places 9-14 - Match 1 - Race 1", "Places 9-14 - Match 2 - Race 1");
		assertThat(taken.getLabel()).as("an empty matchday gives its name away").startsWith("Places 9-16 - Match ");
	}

	@Test
	void givenAnotherMatchdayWithTheNewName_whenByesAreDeclared_thenTheOldNameStays() {
		// given
		var bracket = placement(8, 9);
		seat(bracket, 0, null, 3, 4, 1, null, 2, null);
		var race = playoffService.addRaceToMatchup(matchup(bracket, "Places 9-16", 1).getId(), null, null, null);
		var other = new org.ctc.domain.model.Race();
		other.setMatchday(new org.ctc.domain.model.Matchday(bracket.getPhase(), "places 9-13 - race 1", 900));
		entityManager.persist(other.getMatchday());
		entityManager.persist(other);

		// when
		for (int position : new int[] {0, 2, 3}) playoffService.declareBye(matchup(bracket, "Places 9-16", position).getId());

		// then
		assertThat(race.getMatchday().getLabel()).isEqualTo("Places 9-16 - Match 2 - Race 1");
		assertThat(other.getMatchday().getLabel()).isEqualTo("places 9-13 - race 1");
	}

	@Test
	void givenReopenedByes_whenOtherTeamsAreSeeded_thenTheRangeFollowsTheirNumber() {
		// given
		var bracket = fiveTeamsFromPlaceNine();
		var opening = bracket.getRounds().getFirst();
		for (int position : new int[] {0, 2, 3}) playoffService.reopen(opening.getMatchups().get(position).getId(), "Two more teams");

		// when
		seedingService.seedTeam(opening.getMatchups().get(2).getId(), teams.get(5).getId(), 2);
		seedingService.seedTeam(opening.getMatchups().get(3).getId(), teams.get(6).getId(), 2);
		assertThat(opening.getLabel()).isEqualTo("Places 9-16");
		playoffService.declareBye(opening.getMatchups().get(0).getId());

		// then
		assertThat(labels(bracket)).containsExactly("Places 9-15", "Places 9-12", "9th Place Match", "11th Place Match", "Places 13-15",
				"13th Place Match", "15th Place Match");
	}

	@Test
	void givenSeventhPlaceMatchNeverHeld_whenMarkedAsNotPlayed_thenBothTeamsShareSeventhPlaceWithoutPoints() {
		// given
		var playoff = decidedExceptSeventhPlace();
		var seventh = matchup(playoff, "7th Place Match", 0);

		// when
		playoffService.declareNotPlayed(seventh.getId(), null);
		entityManager.flush();

		// then
		var places = bracketViews.getBracketView(playoff.getId()).places();
		assertThat(places).extracting(PlayoffBracketViewService.PlaceView::place).containsExactly(1, 2, 3, 4, 5, 6, 7, 7);
		assertThat(places.subList(6, 8)).extracting(PlayoffBracketViewService.PlaceView::teamShortName)
				.containsExactlyInAnyOrder(teams.get(6).getShortName(), teams.get(7).getShortName());
		assertThat(List.of(result(teams.get(6)), result(teams.get(7)))).containsOnly("7th place");
		assertThat(seventh.getWinner()).isNull();
		assertThat(seventh.getWalkoverTeam()).isNull();
		assertThat(standingsService.calculateAlltimeStandings(List.of(season))).filteredOn(row -> row.getTeam().equals(teams.get(6)))
				.singleElement().satisfies(row -> assertThat(row.getPlayed()).as("only the two decided matches count").isEqualTo(2));
		var detail = playoffService.getMatchupDetail(seventh.getId());
		assertThat(detail.status()).isEqualTo("Not played");
		assertThat(detail.notPlayedAllowed() || detail.walkoverAllowed() || detail.byeAllowed()).as("further decisions offered").isFalse();
		assertThatThrownBy(() -> playoffService.addRaceToMatchup(seventh.getId(), null, null, null)).isInstanceOf(IllegalStateException.class);
	}

	@Test
	void givenMatchMarkedAsNotPlayed_whenReopened_thenItsPlacesAreOpenAgain() {
		// given
		var playoff = decidedExceptSeventhPlace();
		var seventh = matchup(playoff, "7th Place Match", 0);
		playoffService.declareNotPlayed(seventh.getId(), "Not held");
		assertThatThrownBy(() -> playoffService.reopen(matchup(playoff, "Places 5-8", 0).getId(), "Wrong winner"))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("marked as not played");

		// when
		playoffService.reopen(seventh.getId(), "It was held");

		// then
		assertThat(seventh.isSettled()).isFalse();
		assertThat(seventh.getDecisionReason()).isNull();
		assertThat(seventh.getDecisionHistory()).contains("NOT PLAYED, reason: Not held").contains("REOPENED, reason: It was held");
		assertThat(bracketViews.getBracketView(playoff.getId()).places()).hasSize(6);
	}

	@Test
	void givenOtherMatchups_whenMarkingAsNotPlayed_thenRejected() {
		// given
		var playoff = playoff(4, PlacementMatches.ALL);
		var third = matchup(playoff, "3rd Place Match", 0);
		assertThatThrownBy(() -> playoffService.declareNotPlayed(third.getId(), null)).hasMessageContaining("Both teams must be set");
		seat(playoff, 0, 3, 1, 2);
		assertThatThrownBy(() -> playoffService.declareNotPlayed(matchup(playoff, "Semifinal", 0).getId(), null))
				.hasMessageContaining("single place below the title");
		win(matchup(playoff, "Semifinal", 0), teams.get(0));
		win(matchup(playoff, "Semifinal", 1), teams.get(1));

		// when / then
		assertThatThrownBy(() -> playoffService.declareNotPlayed(matchup(playoff, "Final", 0).getId(), null))
				.hasMessageContaining("single place below the title");
		playoffService.addRaceToMatchup(third.getId(), null, null, null);
		assertThatThrownBy(() -> playoffService.declareNotPlayed(third.getId(), null)).hasMessageContaining("Delete the races");
	}

	@Test
	void givenPlacementBracketWithAMatchNotPlayed_whenReseedingOrDeletingThePhase_thenRejected() {
		// given
		var bracket = placement(2, 7);
		seat(bracket, 6, 7);
		var match = matchup(bracket, "7th Place Match", 0);
		playoffService.declareNotPlayed(match.getId(), null);

		// when / then
		assertThatThrownBy(() -> seedingService.seedTeam(match.getId(), teams.get(0).getId(), 1))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("Seeding is frozen");
		assertThatThrownBy(() -> seasonPhaseService.delete(bracket.getPhase().getId()))
				.isInstanceOf(BusinessRuleException.class).hasMessageContaining("Reopen them first");
	}

	@Test
	void givenSeededTopFour_whenResizedToEightTeams_thenAllRoundsAreBuiltAgainWithoutSeeding() {
		// given
		var playoff = playoff(4, PlacementMatches.THIRD_PLACE);
		seat(playoff, 0, 3, 1, 2);
		seedingService.saveSeedNumbers(playoff.getId(), java.util.Map.of(teams.get(0).getId(), 1));

		// when
		playoffService.resize(playoff.getId(), 8, PlacementMatches.ALL);
		entityManager.flush();
		entityManager.clear();

		// then
		var resized = playoffRepository.findById(playoff.getId()).orElseThrow();
		assertThat(resized.getRounds()).extracting(PlayoffRound::getLabel).containsExactly("Quarterfinal", "Semifinal",
				"Final", "3rd Place Match", "Places 5-8", "5th Place Match", "7th Place Match");
		assertThat(resized.getSeeds()).isEmpty();
		assertThat(resized.getRounds()).flatExtracting(PlayoffRound::getMatchups).noneMatch(match -> match.getTeam1() != null);
		seat(resized, 0, 7, 3, 4, 1, 6, 2, 5);
		playAll(resized);
		assertThat(bracketViews.getBracketView(resized.getId()).places()).as("the new tree connects every place").hasSize(8);
	}

	@Test
	void givenPlacementBracketOfFour_whenResizedToTwoTeams_thenItKeepsItsBestPlaceAndLegs() {
		// given
		var bracket = placement(4, 5);

		// when
		playoffService.resize(bracket.getId(), 2, PlacementMatches.NONE);

		// then
		assertThat(bracket.getRounds()).singleElement().satisfies(round -> {
			assertThat(round.getLabel()).isEqualTo("5th Place Match");
			assertThat(round.getBestOfLegs()).isEqualTo(2);
			assertThat(round.getRoundIndex()).isZero();
		});
	}

	@Test
	void givenRecordedIncidentInAnUnplayedBracket_whenResizing_thenItsRoundStaysAndOnlyThePlacementMatchesChange() {
		// given
		var playoff = playoff(8, PlacementMatches.ALL);
		seat(playoff, 0, 7, 3, 4, 1, 6, 2, 5);
		var race = playoffService.addRaceToMatchup(matchup(playoff, "Quarterfinal", 0).getId(), null, null, null);
		var incident = recordedIncidents.create(race.getId(), null, org.ctc.domain.incidents.RecordedIncidentValues.of(null, null, "Test report", null, null, null, null, null));

		// when / then
		assertThatThrownBy(() -> playoffService.resize(playoff.getId(), 4, PlacementMatches.ALL)).isInstanceOf(BusinessRuleException.class).hasMessageContaining("Delete the races");
		playoffService.resize(playoff.getId(), 8, PlacementMatches.NONE);
		assertThat(recordedIncidents.get(incident.getId()).getRace().getId()).isEqualTo(race.getId());
	}

	@Test
	void givenSeededTopEightWithARace_whenOnlyThePlacementMatchesChange_thenTheMainRoundsStay() {
		// given
		var playoff = playoff(8, PlacementMatches.ALL);
		seat(playoff, 0, 7, 3, 4, 1, 6, 2, 5);
		var quarterfinal = matchup(playoff, "Quarterfinal", 0);
		var race = playoffService.addRaceToMatchup(quarterfinal.getId(), null, null, null);
		var thirdPlace = matchup(playoff, "3rd Place Match", 0);
		thirdPlace.getRound().setBestOfLegs(2);

		// when
		playoffService.resize(playoff.getId(), 8, PlacementMatches.THIRD_PLACE);
		entityManager.flush();
		entityManager.clear();

		// then
		var resized = playoffRepository.findById(playoff.getId()).orElseThrow();
		assertThat(resized.getRounds()).extracting(PlayoffRound::getLabel).containsExactly("Quarterfinal", "Semifinal", "Final", "3rd Place Match");
		var kept = matchup(resized, "Quarterfinal", 0);
		assertThat(kept.getId()).isEqualTo(quarterfinal.getId());
		assertThat(kept.getTeam1().getId()).isEqualTo(teams.get(0).getId());
		assertThat(kept.getRaces()).extracting(org.ctc.domain.model.Race::getId).containsExactly(race.getId());
		assertThat(kept.getLoserNextMatchup()).isNull();
		assertThat(matchup(resized, "3rd Place Match", 0).getId()).as("a round both sizes have stays").isEqualTo(thirdPlace.getId());
		assertThat(matchup(resized, "Semifinal", 0).getLoserNextMatchup().getId()).isEqualTo(thirdPlace.getId());
		playoffService.resize(resized.getId(), 8, PlacementMatches.ALL);
		assertThat(matchup(resized, "3rd Place Match", 0).getId()).isEqualTo(thirdPlace.getId());
		assertThat(resized.getRounds()).hasSize(7);
	}

	@ParameterizedTest
	@CsvSource({"4, ALL, THIRD_PLACE", "2, NONE, ALL", "2, NONE, THIRD_PLACE", "8, THIRD_PLACE, THIRD_PLACE"})
	void givenChoiceThatBuildsTheSameRounds_whenResized_thenNothingChanges(int size, PlacementMatches current, PlacementMatches chosen) {
		// given
		var playoff = playoff(size, current);
		var rounds = playoff.getRounds().stream().map(PlayoffRound::getId).toList();

		// when / then
		assertThat(playoffService.resize(playoff.getId(), size, chosen)).isFalse();
		assertThat(playoff.getRounds()).extracting(PlayoffRound::getId).containsExactlyElementsOf(rounds);
	}

	@Test
	void givenPhaseTeamsLegsAndAFinalRanking_whenResized_thenTheTeamsGoAndLegsAndRankingStay() {
		// given
		var playoff = playoff(8, PlacementMatches.NONE);
		teams.forEach(team -> entityManager.persist(new org.ctc.domain.model.PhaseTeam(playoff.getPhase(), team)));
		matchup(playoff, "Final", 0).getRound().setBestOfLegs(2);
		entityManager.flush();
		powerRankings.save(season.getId(), matchup(playoff, "Final", 0).getRound().getId(), "Champions",
				List.of(teams.get(3).getId()), java.util.Map.of(teams.get(3).getId(), 95));

		// when
		playoffService.resize(playoff.getId(), 4, PlacementMatches.ALL);
		entityManager.flush();
		entityManager.clear();

		// then
		var resized = playoffRepository.findById(playoff.getId()).orElseThrow();
		assertThat(phaseTeams.findByPhaseId(resized.getPhase().getId())).isEmpty();
		assertThat(resized.getRounds()).filteredOn(round -> round.getLabel().equals("Final")).extracting(PlayoffRound::getBestOfLegs).containsExactly(2);
		assertThat(resized.getRounds()).filteredOn(round -> round.getLabel().equals("Semifinal")).extracting(PlayoffRound::getBestOfLegs).containsExactly(1);
		var ranking = powerRankings.view(season.getId(), matchup(resized, "Final", 0).getRound().getId());
		assertThat(ranking.saved()).isTrue();
		assertThat(ranking.subtitle()).isEqualTo("Champions");
		assertThat(ranking.teams().getFirst().seasonTeam().getTeam().getId()).isEqualTo(teams.get(3).getId());
	}

	@Test
	void givenPlayoffWithoutRounds_whenOpenedAndResized_thenThePageShowsItAndTheRoundsAreBuilt() {
		// given
		var phase = new org.ctc.domain.model.SeasonPhase(entityManager.find(org.ctc.domain.model.Season.class, season.getId()), PhaseType.PLAYOFF,
				org.ctc.domain.model.PhaseLayout.BRACKET, 10);
		entityManager.persist(phase);
		var playoff = new Playoff(phase, "Test Empty " + id);
		entityManager.persist(playoff);
		entityManager.flush();
		entityManager.clear();

		// when / then
		assertThat(playoffService.getPlayoffDetailData(playoff.getId()).bracketSize().numberOfTeams()).isZero();
		playoffService.resize(playoff.getId(), 8, PlacementMatches.ALL);
		assertThat(playoffRepository.findById(playoff.getId()).orElseThrow().getRounds()).hasSize(7);
	}

	@Test
	void givenIncidentReport_whenResized_thenRejected() {
		// given
		var playoff = playoff(4, PlacementMatches.NONE);
		seat(playoff, 0, 3, 1, 2);
		var context = org.mockito.Mockito.mock(org.ctc.domain.model.IncidentMatchContext.class);
		org.mockito.Mockito.doReturn(java.util.Optional.of(context)).when(incidentContexts)
				.findByPlayoffMatchupId(matchup(playoff, "Semifinal", 0).getId());

		// when / then
		assertThatThrownBy(() -> playoffService.resize(playoff.getId(), 8, PlacementMatches.ALL))
				.isInstanceOf(BusinessRuleException.class).hasMessageContaining("incident report");
	}

	@Test
	void givenRoundsWithSeveralMatches_whenAddingTheirRaces_thenEveryMatchdayHasItsOwnNumberInTheOrderOfTheBracket() {
		// given
		var playoff = playoff(8, PlacementMatches.ALL);
		seat(playoff, 0, 7, 3, 4, 1, 6, 2, 5);
		for (int i = 0; i < 4; i++) win(matchup(playoff, "Quarterfinal", i), teams.get(new int[]{0, 3, 1, 2}[i]));
		playoff.getRounds().forEach(round -> playoffService.setRoundLegs(round.getId(), 3));
		var added = new ArrayList<Integer>();

		// when
		for (String round : List.of("Semifinal", "Places 5-8")) {
			for (int race = 0; race < 3; race++) {
				for (int position = 0; position < 2; position++) {
					added.add(playoffService.addRaceToMatchup(matchup(playoff, round, position).getId(), null, null, null).getMatchday().getSortIndex());
				}
			}
		}

		// then
		assertThat(added).doesNotHaveDuplicates();
		assertThat(List.of(added.get(0), added.get(2), added.get(4), added.get(1), added.get(3), added.get(5)))
				.as("all races of the first semifinal before those of the second").isSorted();
		assertThat(added.subList(0, 6)).allMatch(number -> number < added.subList(6, 12).stream().mapToInt(Integer::intValue).min().orElseThrow());
	}

	@Test
	void givenAnotherMatchdayWithTheNumber_whenAddingARace_thenItTakesTheNextFreeOne() {
		// given
		var playoff = playoff(4, PlacementMatches.NONE);
		seat(playoff, 0, 3, 1, 2);
		playoff.getRounds().forEach(round -> playoffService.setRoundLegs(round.getId(), 2));
		var second = playoffService.addRaceToMatchup(matchup(playoff, "Semifinal", 1).getId(), null, null, null).getMatchday();
		var first = playoffService.addRaceToMatchup(matchup(playoff, "Semifinal", 0).getId(), null, null, null).getMatchday();
		second.setSortIndex(first.getSortIndex() + 1);
		entityManager.flush();

		// when
		var added = playoffService.addRaceToMatchup(matchup(playoff, "Semifinal", 0).getId(), null, null, null).getMatchday();

		// then
		assertThat(added.getSortIndex()).isEqualTo(first.getSortIndex() + 2);
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void givenRacesWithEarlierNumbers_whenTheFirstIsDeletedAndAddedAgain_thenItStaysBeforeTheSecond(boolean matchdayKept) {
		// given
		var playoff = playoff(8, PlacementMatches.NONE);
		seat(playoff, 0, 7, 3, 4, 1, 6, 2, 5);
		for (int i = 0; i < 4; i++) win(matchup(playoff, "Quarterfinal", i), teams.get(new int[]{0, 3, 1, 2}[i]));
		var semifinal = matchup(playoff, "Semifinal", 0);
		playoffService.setRoundLegs(semifinal.getRound().getId(), 2);
		var first = playoffService.addRaceToMatchup(semifinal.getId(), null, null, null);
		var second = playoffService.addRaceToMatchup(semifinal.getId(), null, null, null).getMatchday();
		first.getMatchday().setSortIndex(111);
		second.setSortIndex(112);
		raceRepository.delete(first);
		if (!matchdayKept) matchdayRepository.delete(first.getMatchday());
		entityManager.flush();

		// when
		var added = playoffService.addRaceToMatchup(semifinal.getId(), null, null, null).getMatchday();

		// then
		assertThat(added.getLabel()).isEqualTo("Semifinal 1 - Race 1");
		assertThat(added.getSortIndex()).isEqualTo(111);
	}

	@Test
	void givenNumbersTakenByEmptyMatchdays_whenPlanningTheRaces_thenTheyGetTheNumbersTheyHaveOnceAdded() {
		// given
		var playoff = playoff(4, PlacementMatches.NONE);
		seat(playoff, 0, 3, 1, 2);
		playoff.getRounds().forEach(round -> playoffService.setRoundLegs(round.getId(), 2));
		for (int i = 0; i < 2; i++) {
			matchdayRepository.save(new org.ctc.domain.model.Matchday(playoff.getPhase(), "Test empty " + i, 101 + i));
		}
		entityManager.flush();
		var semifinal = matchup(playoff, "Semifinal", 0);

		// when
		var planned = playoffService.plannedRaces(semifinal.getId()).stream().map(race -> race.getMatchday().getSortIndex()).toList();
		var first = playoffService.addRaceToMatchup(semifinal.getId(), null, null, null).getMatchday().getSortIndex();
		var remaining = playoffService.plannedRaces(semifinal.getId()).stream().map(race -> race.getMatchday().getSortIndex()).toList();
		var second = playoffService.addRaceToMatchup(semifinal.getId(), null, null, null).getMatchday().getSortIndex();

		// then
		assertThat(planned).containsExactly(first, second).isSorted();
		assertThat(remaining).containsExactly(second);
	}

	@Test
	void givenMatchdayLeftByADeletedRace_whenReusedInALargerBracket_thenItsOrderFitsTheNewRound() {
		// given
		var playoff = playoff(4, PlacementMatches.NONE);
		seat(playoff, 0, 3, 1, 2);
		var race = playoffService.addRaceToMatchup(matchup(playoff, "Semifinal", 0).getId(), null, null, null);
		var matchday = race.getMatchday();
		raceRepository.delete(race);
		entityManager.flush();
		playoffService.resize(playoff.getId(), 8, PlacementMatches.NONE);
		seat(playoff, 0, 7, 3, 4, 1, 6, 2, 5);
		int quarterfinal = playoffService.addRaceToMatchup(matchup(playoff, "Quarterfinal", 0).getId(), null, null, null).getMatchday().getSortIndex();
		for (int i = 0; i < 4; i++) win(matchup(playoff, "Quarterfinal", i), teams.get(new int[]{0, 3, 1, 2}[i]));

		// when
		var reused = playoffService.addRaceToMatchup(matchup(playoff, "Semifinal", 0).getId(), null, null, null).getMatchday();

		// then
		assertThat(reused.getId()).isEqualTo(matchday.getId());
		assertThat(reused.getSortIndex()).isGreaterThan(quarterfinal + 3);
	}

	@Test
	void givenPlannedRaceOrADecision_whenResized_thenRejectedAndTheBracketStays() {
		// given
		var playoff = playoff(4, PlacementMatches.ALL);
		seat(playoff, 0, 3, 1, 2);
		var semifinal = matchup(playoff, "Semifinal", 0);
		playoffService.addRaceToMatchup(semifinal.getId(), null, null, null);
		assertThatThrownBy(() -> playoffService.resize(playoff.getId(), 8, PlacementMatches.ALL))
				.isInstanceOf(BusinessRuleException.class).hasMessageContaining("Delete the races");
		win(matchup(playoff, "Semifinal", 1), teams.get(1));

		// when / then
		assertThatThrownBy(() -> playoffService.resize(playoff.getId(), 4, PlacementMatches.NONE))
				.isInstanceOf(BusinessRuleException.class).hasMessageContaining("can no longer change");
		assertThat(playoff.getRounds()).hasSize(3);
		assertThat(semifinal.getTeam1()).isEqualTo(teams.get(0));
	}

	private Playoff fiveTeamsFromPlaceNine() {
		var bracket = placement(8, 9);
		seat(bracket, 0, null, 3, 4, 1, null, 2, null);
		for (int position : new int[] {0, 2, 3}) playoffService.declareBye(matchup(bracket, "Places 9-16", position).getId());
		return bracket;
	}

	private static List<String> labels(Playoff playoff) {
		return playoff.getRounds().stream().map(PlayoffRound::getLabel).toList();
	}

	/** Every matchup of a top eight decided for the better seed, only the match for place 7 still open. */
	private Playoff decidedExceptSeventhPlace() {
		var playoff = playoff(8, PlacementMatches.ALL);
		seat(playoff, 0, 7, 3, 4, 1, 6, 2, 5);
		playAll(playoff);
		playoffService.reopen(matchup(playoff, "7th Place Match", 0).getId(), "Never held");
		return playoff;
	}

	private Playoff playoff(int numberOfTeams, PlacementMatches placement) {
		return playoffService.createPlayoff(season.getId(), "Test Playoff " + id, numberOfTeams, placement, null, null, null, false);
	}

	private Playoff placement(int numberOfTeams, int bestPlace) {
		return playoffService.createBracket(season.getId(), new PlayoffService.BracketSetup(PhaseType.PLACEMENT,
				"Test Placement Round " + id, numberOfTeams, bestPlace, PlacementMatches.ALL, 2, null, null, null, null, null, null, false));
	}

	private void seat(Playoff playoff, Integer... slots) {
		var matchups = playoff.getRounds().getFirst().getMatchups();
		for (int i = 0; i < slots.length; i++) {
			matchups.get(i / 2).setSlot(i % 2 == 0, slots[i] == null ? null : teams.get(slots[i]));
		}
		entityManager.flush();
	}

	private void playAll(Playoff playoff) {
		for (var round : playoff.getRounds()) {
			for (var matchup : round.getMatchups()) {
				boolean firstIsBetter = teams.indexOf(matchup.getTeam1()) < teams.indexOf(matchup.getTeam2());
				win(matchup, firstIsBetter ? matchup.getTeam1() : matchup.getTeam2());
			}
		}
		entityManager.flush();
	}

	private void win(PlayoffMatchup matchup, Team winner) {
		playoffService.setWinnerManually(matchup.getId(), winner.getId(), "League record");
	}

	private String result(Team team) {
		return TeamStatsService.playoffResult(playoffRepository.findBySeasonId(season.getId()).orElseThrow().getRounds(), team::equals);
	}

	private static PlayoffMatchup matchup(Playoff playoff, String label, int position) {
		return playoff.getRounds().stream().filter(round -> round.getLabel().equals(label)).findFirst().orElseThrow()
				.getMatchups().get(position);
	}
}
