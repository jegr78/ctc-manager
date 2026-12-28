package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.exception.ValidationException;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PlacementMatches;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.PlayoffRound;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.PowerRankingRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/** A season like 2023: a parent team with two sub-teams, the second of which another team replaces after the first matchday. */
@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class PowerRankingServiceIT {

	@Autowired private PowerRankingService service;
	@Autowired private PowerRankingRepository rankings;
	@Autowired private MatchdayService matchdayService;
	@Autowired private PlayoffService playoffService;
	@Autowired private TestHelper helper;
	@Autowired private SeasonRepository seasons;
	@Autowired private SeasonTeamRepository seasonTeams;
	@Autowired private EntityManager entityManager;

	private final String id = UUID.randomUUID().toString().substring(0, 6);
	private Season season;
	private Team alpha;
	private Team bravo;
	private Team first;
	private Team second;
	private Team substitute;
	private Matchday md1;
	private Matchday md2;
	private Matchday md3;

	@BeforeEach
	void createSeasonWithReplacement() {
		season = helper.createSeason("Test_Ranking_" + id, 2093, 1);
		var parent = helper.createTeam("Test Parent " + id, "T-MRL-" + id);
		alpha = helper.createTeam("Test Alpha " + id, "T-ALF-" + id);
		bravo = helper.createTeam("Test Bravo " + id, "T-BRV-" + id);
		first = helper.createSubTeam("Test Parent 1 " + id, "T-MRL1-" + id, parent);
		second = helper.createSubTeam("Test Parent 2 " + id, "T-MRL2-" + id, parent);
		substitute = helper.createTeam("Test Substitute " + id, "T-AHR-" + id);
		enter(parent, 87);
		enter(alpha, 90);
		enter(bravo, null);
		enter(first, 89);
		var successor = enter(substitute, 80);
		var replaced = enter(second, 88);
		replaced.setSuccessor(successor);
		replaced.setReplacedAt(LocalDate.of(2093, 4, 1));
		md1 = helper.createMatchdayInRegularPhase(season, "MD 1", 0);
		md2 = helper.createMatchdayInRegularPhase(season, "MD 2", 1);
		md3 = helper.createMatchdayInRegularPhase(season, "MD 3", 2);
		race(md1, alpha, second, "2093-03-25T19:00:00Z");
		clear();
	}

	@Test
	void givenTeamReplacedAfterTheFirstMatchday_whenOpeningEachStand_thenItShowsTheTeamsOfThatTime() {
		// when / then
		assertThat(teams(null)).as("pre-season by rating, without the parent team")
				.containsExactly(alpha.getId(), first.getId(), second.getId(), bravo.getId());
		assertThat(teams(md1.getId())).as("the replaced team played this matchday")
				.containsExactly(alpha.getId(), first.getId(), second.getId(), bravo.getId());
		assertThat(teams(md2.getId())).as("the successor has taken over")
				.containsExactly(alpha.getId(), first.getId(), substitute.getId(), bravo.getId());
	}

	@Test
	void givenReplacedTeamWithALaterResult_whenOpeningTheStands_thenItStaysUntilItsLastMatch() {
		// given
		var played = helper.createMatch(entityManager.find(Matchday.class, md2.getId()), bravo, second);
		played.setHomeScore(10);
		played.setAwayScore(5);
		clear();

		// when / then
		assertThat(teams(md2.getId())).contains(second.getId()).doesNotContain(substitute.getId());
		assertThat(teams(md3.getId())).contains(substitute.getId()).doesNotContain(second.getId());
	}

	@Test
	void givenNoMatchOfTheReplacedTeam_whenOpeningTheStands_thenOnlyThePreSeasonShowsIt() {
		// given
		var matchday = entityManager.find(Matchday.class, md1.getId());
		matchday.getRaces().clear();
		matchday.getMatches().clear();
		clear();

		// when / then
		assertThat(teams(season.getId())).contains(second.getId()).doesNotContain(substitute.getId());
		assertThat(teams(md1.getId())).contains(substitute.getId()).doesNotContain(second.getId());
	}

	@Test
	void givenSavedPreSeason_whenOpeningLaterStands_thenTheyStartWithItsOrderAndTheSuccessorTakesThePlace() {
		// given
		save(season.getId(), season.getId(), "", List.of(second.getId(), bravo.getId(), alpha.getId(), first.getId()));
		clear();

		// when
		var md2View = service.view(season.getId(), md2.getId());

		// then
		assertThat(ids(md2View)).containsExactly(substitute.getId(), bravo.getId(), alpha.getId(), first.getId());
		assertThat(md2View.saved()).isFalse();
		assertThat(md2View.basedOn()).isEqualTo("Pre Season");
		assertThat(md2View.previous().label()).isEqualTo("MD 1");
		assertThat(md2View.next().label()).isEqualTo("MD 3");
	}

	@Test
	void givenSeveralSavedStands_whenAnEarlierOneIsEdited_thenTheLaterOneKeepsItsOrder() {
		// given
		save(season.getId(), season.getId(), "", List.of(alpha.getId(), first.getId(), second.getId(), bravo.getId()));
		save(season.getId(), md2.getId(), "Halfway", List.of(bravo.getId(), alpha.getId(), first.getId(), substitute.getId()));
		clear();

		// when
		save(season.getId(), season.getId(), "", List.of(second.getId(), first.getId(), alpha.getId(), bravo.getId()));
		clear();

		// then
		assertThat(teams(season.getId())).containsExactly(second.getId(), first.getId(), alpha.getId(), bravo.getId());
		assertThat(teams(md2.getId())).containsExactly(bravo.getId(), alpha.getId(), first.getId(), substitute.getId());
		assertThat(service.view(season.getId(), md2.getId()).subtitle()).isEqualTo("Halfway");
		assertThat(rankings.findBySeasonId(season.getId())).as("one row per stand").hasSize(2);
		assertThat(service.view(season.getId(), null).stand().label()).as("opens with the latest saved stand").isEqualTo("MD 2");
	}

	@Test
	void givenRatedTeamThatBecameAParent_whenSavingTheStandAgain_thenItsStoredRatingAndPlaceStay() {
		// given
		var order = List.of(alpha.getId(), bravo.getId(), first.getId(), substitute.getId());
		service.save(season.getId(), md2.getId(), "", order, Map.of(bravo.getId(), 77));
		clear();
		entityManager.find(Team.class, substitute.getId()).setParentTeam(entityManager.find(Team.class, bravo.getId()));
		clear();

		// when
		assertThat(service.save(season.getId(), md2.getId(), "", List.of(first.getId(), alpha.getId(), substitute.getId()), Map.of()).sheet().teams())
				.extracting(entry -> entry.getTeam().getId()).containsExactly(first.getId(), alpha.getId(), substitute.getId());
		clear();
		entityManager.find(Team.class, substitute.getId()).setParentTeam(null);
		clear();

		// then
		assertThat(teams(md2.getId())).containsExactly(first.getId(), bravo.getId(), alpha.getId(), substitute.getId());
		assertThat(service.view(season.getId(), md2.getId()).teams()).filteredOn(row -> row.seasonTeam().getTeam().getId().equals(bravo.getId()))
				.extracting(PowerRankingService.RankedTeam::rating).containsExactly(77);
	}

	@Test
	void givenSameOrderAgain_whenSaving_thenNothingChanged() {
		// given
		var order = List.of(alpha.getId(), first.getId(), second.getId(), bravo.getId());
		assertThat(save(season.getId(), md1.getId(), "MD 1", order.reversed()).outdated()).as("later unsaved stands start with it")
				.containsExactly(md1.getId(), md2.getId(), md3.getId());
		save(season.getId(), md3.getId(), "", order);
		assertThat(save(season.getId(), md1.getId(), "MD 1", order).outdated()).containsExactly(md1.getId(), md2.getId());

		// when / then
		assertThat(save(season.getId(), md1.getId(), " ", order).outdated()).as("the stand's own name is the default subtitle").isEmpty();
		assertThat(service.save(season.getId(), md1.getId(), "", order, Map.of(alpha.getId(), 99)).outdated()).as("the graphic shows no ratings").isEmpty();
		assertThat(save(season.getId(), md1.getId(), "Opening night", order).outdated()).contains(md1.getId());
	}

	@Test
	void givenIncompleteOrderWithForeignTeams_whenSaving_thenOnlyTheTeamsOfTheStandAreStored() {
		// when
		var saved = save(season.getId(), md1.getId(), "", List.of(substitute.getId(), bravo.getId(), UUID.randomUUID(), bravo.getId()));

		// then
		assertThat(saved.sheet().teams()).extracting(entry -> entry.getTeam().getId())
				.containsExactly(bravo.getId(), alpha.getId(), first.getId(), second.getId());
	}

	@Test
	void givenUnknownStandOrTooLongSubtitle_whenSaving_thenRejected() {
		// when / then
		assertThatThrownBy(() -> save(season.getId(), UUID.randomUUID(), "", List.of(alpha.getId())))
				.isInstanceOf(EntityNotFoundException.class);
		assertThatThrownBy(() -> save(season.getId(), md1.getId(), "x".repeat(121), List.of(alpha.getId())))
				.isInstanceOf(ValidationException.class).hasMessageContaining("120");
	}

	@Test
	void givenPlayoffAndPlacementPhases_whenListingStands_thenOneFinalStandFollowsTheMatchdays() {
		// given
		var cup = createCup(8);
		playoffService.createBracket(season.getId(), new PlayoffService.BracketSetup(PhaseType.PLACEMENT, "Places " + id, 4, 9,
				PlacementMatches.ALL, 1, null, null, null, null, null, null, false));
		clear();

		// when
		var view = service.view(season.getId(), round(cup, "Final").getId());

		// then
		assertThat(view.phases()).extracting(PowerRankingService.PhaseStands::phase).containsExactly(null, "Regular season", "Post Season");
		assertThat(view.phases().get(1).stands()).extracting(PowerRankingService.StandLink::label).containsExactly("MD 1", "MD 2", "MD 3");
		assertThat(view.phases().getLast().stands()).extracting(PowerRankingService.StandLink::label).containsExactly("Final Ranking");
		assertThat(view.stand().subtitle()).isEqualTo("Final Ranking");
		assertThat(ids(view)).as("beaten teams stay ranked").hasSize(4).contains(substitute.getId());
	}

	@Test
	void givenScheduleCreatedBeforeTheReplacement_whenOpeningLaterStands_thenOnlyTheSuccessorTakesPart() {
		// given
		helper.createMatch(entityManager.find(Matchday.class, md2.getId()), bravo, second);
		race(entityManager.find(Matchday.class, md3.getId()), bravo, second, "2093-04-08T19:00:00Z");
		clear();

		// when / then
		assertThat(teams(md2.getId())).as("undated pairing without a result").contains(substitute.getId()).doesNotContain(second.getId());
		assertThat(teams(md3.getId())).as("race after the replacement").contains(substitute.getId()).doesNotContain(second.getId());
	}

	@Test
	void givenPlayoff_whenItsMatchdayPostsTheRankings_thenItShowsTheFinalOnes() {
		// given
		var cup = createCup(4);
		var matchday = semifinalMatchday(cup);
		save(season.getId(), round(cup, "Final").getId(), "Champions", List.of(bravo.getId(), alpha.getId()));
		clear();

		// when
		var sheet = service.sheet(entityManager.find(Matchday.class, matchday));

		// then
		assertThat(sheet.standId()).isEqualTo(round(cup, "Final").getId());
		assertThat(sheet.subtitle()).isEqualTo("Champions");
		assertThat(sheet.teams().getFirst().getTeam().getId()).isEqualTo(bravo.getId());
	}

	@Test
	void givenTwoReplacementsInARow_whenOpeningTheLastStand_thenTheLastTeamTakesThePlaceOfTheOneItReplaced() {
		// given
		var third = helper.createTeam("Test Third " + id, "T-THR-" + id);
		var successor = enter(third, 70);
		var middle = entry(substitute);
		middle.setSuccessor(successor);
		middle.setReplacedAt(LocalDate.of(2093, 5, 1));
		race(entityManager.find(Matchday.class, md2.getId()), alpha, substitute, "2093-04-08T19:00:00Z");
		clear();
		save(season.getId(), md2.getId(), "", List.of(alpha.getId(), substitute.getId(), first.getId(), bravo.getId()));

		// when / then
		assertThat(teams(md2.getId())).containsExactly(alpha.getId(), substitute.getId(), first.getId(), bravo.getId());
		assertThat(teams(md3.getId())).containsExactly(alpha.getId(), third.getId(), first.getId(), bravo.getId());
	}

	@Test
	void givenParentThatReplacesItsOnlySubTeam_whenOpeningLaterStands_thenTheParentTakesPart() {
		// given
		var parent = helper.createTeam("Test Club " + id, "T-CLB-" + id);
		var sub = helper.createSubTeam("Test Club A " + id, "T-CLBA-" + id, parent);
		parent.getSubTeams().add(sub);
		var replaced = enter(sub, 60);
		replaced.setSuccessor(enter(parent, 61));
		replaced.setReplacedAt(LocalDate.of(2093, 3, 1));
		clear();

		// when / then
		assertThat(teams(season.getId())).contains(sub.getId()).doesNotContain(parent.getId());
		assertThat(teams(md1.getId())).contains(parent.getId()).doesNotContain(sub.getId());
	}

	@Test
	void givenPlayoffWithSavedFinalRanking_whenARaceAsksForStands_thenItSeesOnlyTheRegularOnes() {
		// given
		var cup = createCup(4);
		var matchday = semifinalMatchday(cup);
		save(season.getId(), round(cup, "Final").getId(), "", List.of(alpha.getId()));
		clear();

		// when / then
		assertThat(service.standsUpTo(entityManager.find(Matchday.class, matchday).getRaces().getFirst()))
				.containsExactly(md3.getId(), md2.getId(), md1.getId(), season.getId());
	}

	@Test
	void givenInheritedRankings_whenTheirStandIsSavedAgain_thenAPostOfTheLaterMatchdayIsOutdated() {
		// given
		save(season.getId(), md1.getId(), "", List.of(alpha.getId()));
		clear();
		var matchday = entityManager.find(Matchday.class, md2.getId());
		var preSeasonOnly = entityManager.find(Matchday.class, md1.getId());

		// when / then
		assertThat(service.savedAfter(matchday, LocalDateTime.now().minusMinutes(1))).isTrue();
		assertThat(service.savedAfter(preSeasonOnly, LocalDateTime.now().plusMinutes(1))).isFalse();
		assertThat(service.savedAfter(matchday, null)).isFalse();
	}

	@Test
	void givenSheetOfAnEarlierOrder_whenTheRankingWasSavedSince_thenItIsNoLongerCurrent() {
		// given
		var order = List.of(alpha.getId(), first.getId(), second.getId(), bravo.getId());
		save(season.getId(), md1.getId(), "", order);
		var sheet = service.preview(season.getId(), md1.getId(), "MD 1", order);
		assertThat(service.isCurrent(sheet)).isTrue();

		// when
		var saved = save(season.getId(), md1.getId(), "", order.reversed()).sheet();

		// then
		assertThat(service.isCurrent(sheet)).as("rendered before the change").isFalse();
		assertThat(service.isCurrent(service.preview(season.getId(), md1.getId(), "MD 1", order))).as("order of an old page").isFalse();
		assertThat(service.isCurrent(saved)).isTrue();
	}

	@Test
	void givenSavedMatchday_whenItIsDeleted_thenItsRankingGoesWithIt() {
		// given
		save(season.getId(), md3.getId(), "", List.of(alpha.getId()));
		clear();

		// when
		matchdayService.deleteMatchday(md3.getId());
		clear();

		// then
		assertThat(rankings.findBySeasonId(season.getId())).isEmpty();
	}

	@Test
	void givenSavedStand_whenAMatchdayAsksForItsSheet_thenOrderAndSubtitleAreThoseOfTheStand() {
		// given
		save(season.getId(), md1.getId(), "Opening night", List.of(second.getId(), bravo.getId()));
		clear();

		// when
		var own = service.sheet(entityManager.find(Matchday.class, md1.getId()));
		var later = service.sheet(entityManager.find(Matchday.class, md2.getId()));

		// then
		assertThat(own.subtitle()).isEqualTo("Opening night");
		assertThat(own.teams()).extracting(entry -> entry.getTeam().getId()).startsWith(second.getId(), bravo.getId());
		assertThat(later.subtitle()).as("a subtitle belongs to one stand").isEqualTo("MD 2");
		assertThat(later.teams()).extracting(entry -> entry.getTeam().getId()).startsWith(substitute.getId(), bravo.getId());
	}

	@Test
	void givenRatingChangedAfterAMatchday_whenReadingTheStands_thenEarlierOnesKeepTheirsAndLaterOnesFollow() {
		// when
		service.save(season.getId(), md1.getId(), "", List.of(alpha.getId()), Map.of(alpha.getId(), 95));

		// then
		assertThat(rating(alpha, season.getId())).as("pre-season").isEqualTo(90);
		assertThat(rating(alpha, md1.getId())).as("after the matchday").isEqualTo(95);
		assertThat(rating(alpha, md3.getId())).as("not saved yet").isEqualTo(95);
		assertThat(rating(first, md1.getId())).as("not submitted, so unchanged").isEqualTo(89);
		assertThat(entry(alpha).getRating()).as("rating of the season").isEqualTo(90);
	}

	@Test
	void givenRatingChangedInThePreSeason_whenReadingTheSeason_thenBothAreTheSameValue() {
		// given
		save(season.getId(), md2.getId(), "", List.of(alpha.getId()));

		// when
		var saved = service.save(season.getId(), season.getId(), "", List.of(alpha.getId()), Map.of(alpha.getId(), 70));

		// then
		assertThat(saved.outdated()).as("the rating decides the order of new teams").contains(season.getId());
		assertThat(entry(alpha).getRating()).isEqualTo(70);
		assertThat(rating(alpha, md1.getId())).as("an unsaved stand follows").isEqualTo(70);
		assertThat(rating(alpha, md2.getId())).as("a saved stand keeps its rating").isEqualTo(90);
	}

	@Test
	void givenRatingsPerStand_whenACardAsksForAMatchday_thenItGetsTheOneBeforeOrAfterIt() {
		// given
		service.save(season.getId(), md1.getId(), "", List.of(alpha.getId()), Map.of(alpha.getId(), 95));
		service.save(season.getId(), md2.getId(), "", List.of(alpha.getId()), Map.of(alpha.getId(), 97));
		clear();
		var matchday = entityManager.find(Matchday.class, md1.getId());
		var next = entityManager.find(Matchday.class, md2.getId());

		// when / then
		assertThat(service.ratingAt(entry(alpha), matchday, false)).as("before MD 1").isEqualTo(90);
		assertThat(service.ratingAt(entry(alpha), matchday, true)).as("after MD 1").isEqualTo(95);
		assertThat(service.ratingAt(entry(alpha), next, false)).as("before MD 2").isEqualTo(95);
		assertThat(service.currentRatings(entry(alpha).getSeason())).as("latest").containsEntry(entry(alpha).getId(), 97);
	}

	@Test
	void givenTeamThatJoinsLater_whenItsRatingIsEnteredAtTheStandBefore_thenItStartsWithIt() {
		// given
		var before = service.view(season.getId(), md1.getId());
		assertThat(before.joining()).extracting(ranked -> ranked.seasonTeam().getTeam().getId()).containsExactly(substitute.getId());
		assertThat(service.view(season.getId(), md2.getId()).joining()).isEmpty();

		// when
		service.save(season.getId(), md1.getId(), "", List.of(alpha.getId(), substitute.getId()), Map.of(substitute.getId(), 83));
		clear();

		// then
		assertThat(teams(md1.getId())).doesNotContain(substitute.getId());
		assertThat(service.ratingAt(entry(substitute), entityManager.find(Matchday.class, md2.getId()), false)).isEqualTo(83);
		assertThat(rating(substitute, md2.getId())).isEqualTo(83);
	}

	@Test
	void givenFinalRanking_whenACardAsksForAPlayoffMatch_thenItKeepsTheRatingOfTheLastMatchday() {
		// given
		var cup = createCup(4);
		var matchday = semifinalMatchday(cup);
		service.save(season.getId(), md3.getId(), "", List.of(alpha.getId()), Map.of(alpha.getId(), 91));
		service.save(season.getId(), round(cup, "Final").getId(), "", List.of(alpha.getId()), Map.of(alpha.getId(), 97));
		clear();

		// when / then
		assertThat(service.ratingAt(entry(alpha), entityManager.find(Matchday.class, matchday), false)).as("before the semifinal").isEqualTo(91);
		assertThat(service.ratingAt(entry(alpha), entityManager.find(Matchday.class, matchday), true)).as("after the semifinal").isEqualTo(91);
		assertThat(service.currentRatings(entry(alpha).getSeason())).as("at the end of the season").containsEntry(entry(alpha).getId(), 97);
	}

	@Test
	void givenOnlyAPlacementTableAfterTheRegularSeason_whenListingStands_thenTheFinalRankingBelongsToItsLastMatchday() {
		// given
		var managed = seasons.findById(season.getId()).orElseThrow();
		var table = new SeasonPhase(managed, PhaseType.PLACEMENT, PhaseLayout.LEAGUE, 20);
		entityManager.persist(table);
		entityManager.persist(new Matchday(table, "Placement 1", 0));
		var last = new Matchday(table, "Placement 2", 1);
		entityManager.persist(last);
		clear();

		// when
		var stands = service.view(season.getId(), null).phases().getLast().stands();

		// then
		assertThat(stands).extracting(PowerRankingService.StandLink::label).containsExactly("Final Ranking");
		assertThat(stands).extracting(PowerRankingService.StandLink::id).containsExactly(last.getId());
	}

	@Test
	void givenTeamReplacedDuringThePlayoffs_whenOpeningTheFinalRanking_thenItsSuccessorIsRanked() {
		// given
		var cup = createCup(4);
		var matchday = semifinalMatchday(cup);
		clear();
		var successor = enter(helper.createTeam("Test Late " + id, "T-LTE-" + id), 70);
		var replaced = entry(bravo);
		replaced.setSuccessor(successor);
		replaced.setReplacedAt(LocalDate.of(2093, 6, 1));
		entityManager.find(Matchday.class, matchday).getRaces().getFirst().setDateTime(java.time.Instant.parse("2093-05-01T19:00:00Z"));
		clear();

		// when / then
		assertThat(teams(md3.getId())).contains(bravo.getId());
		assertThat(teams(round(cup, "Final").getId())).contains(successor.getTeam().getId()).doesNotContain(bravo.getId());
		assertThat(service.view(season.getId(), md3.getId()).joining()).extracting(ranked -> ranked.seasonTeam().getId()).contains(successor.getId());
	}

	@Test
	void givenByeBeforeTheReplacement_whenOpeningItsStand_thenTheReplacedTeamStillTakesPart() {
		// given
		var matchday = entityManager.find(Matchday.class, md2.getId());
		race(matchday, alpha, bravo, "2093-03-29T19:00:00Z");
		var bye = helper.createMatch(matchday, second, null);
		bye.setBye(true);
		clear();

		// when / then
		assertThat(teams(md2.getId())).contains(second.getId()).doesNotContain(substitute.getId());
	}

	@Test
	void givenRatingRemovedOrOutOfRange_whenSaving_thenRemovedIsKeptAsUnratedAndTheOtherRejected() {
		// given
		var none = new java.util.HashMap<UUID, Integer>();
		none.put(alpha.getId(), null);

		// when
		service.save(season.getId(), md1.getId(), "", List.of(alpha.getId()), none);

		// then
		assertThat(rating(alpha, md2.getId())).isNull();
		assertThatThrownBy(() -> service.save(season.getId(), md1.getId(), "", List.of(alpha.getId()), Map.of(alpha.getId(), 100)))
				.isInstanceOf(ValidationException.class).hasMessageContaining("99");
	}

	private static PlayoffRound round(Playoff playoff, String label) {
		return playoff.getRounds().stream().filter(round -> round.getLabel().equals(label)).findFirst().orElseThrow();
	}

	@Test
	void givenFinalRankingSavedWithAPlacementBracket_whenThePlayoffIsAddedLater_thenItMovesToTheFinal() {
		// given
		var places = playoffService.createBracket(season.getId(), new PlayoffService.BracketSetup(PhaseType.PLACEMENT, "Places " + id, 4, 5,
				PlacementMatches.NONE, 1, null, null, null, null, null, null, false));
		var storing = service.view(season.getId(), null).phases().getLast().stands().getFirst().id();
		assertThat(storing).isEqualTo(places.getMainRounds().getLast().getId());
		save(season.getId(), storing, "The end", List.of(bravo.getId(), alpha.getId()));

		// when
		var cup = createCup(4);
		clear();
		var view = service.view(season.getId(), round(cup, "Final").getId());

		// then
		assertThat(view.saved()).isTrue();
		assertThat(view.subtitle()).isEqualTo("The end");
		assertThat(ids(view)).startsWith(bravo.getId(), alpha.getId());
		save(season.getId(), round(cup, "Final").getId(), "Later", List.of(alpha.getId()));
		assertThat(rankings.findBySeasonId(season.getId())).as("moved, not copied").hasSize(1);
	}

	@Test
	void givenPlayoffMatchday_whenTheFinalRankingIsNotSaved_thenItIsOpenForPosts() {
		// given
		var cup = createCup(4);
		var matchday = semifinalMatchday(cup);
		clear();
		assertThat(service.isFinalRankingOpen(entityManager.find(Matchday.class, matchday))).isTrue();
		assertThat(service.isFinalRankingOpen(entityManager.find(Matchday.class, md1.getId()))).as("a regular matchday").isFalse();

		// when
		save(season.getId(), round(cup, "Final").getId(), "", List.of(alpha.getId()));
		clear();

		// then
		assertThat(service.isFinalRankingOpen(entityManager.find(Matchday.class, matchday))).isFalse();
	}

	@Test
	void givenMatchdaysOfTwoGroupsAtTheSameTime_whenOneIsRated_thenACardOfTheOtherHasTheRatingBeforeBoth() {
		// given
		var parallel = helper.createMatchdayInRegularPhase(seasons.findById(season.getId()).orElseThrow(), "MD 2b", 1);
		clear();
		service.save(season.getId(), md1.getId(), "", List.of(alpha.getId()), Map.of(alpha.getId(), 91));
		service.save(season.getId(), md2.getId(), "", List.of(alpha.getId()), Map.of(alpha.getId(), 95));
		clear();

		// when / then
		assertThat(service.ratingAt(entry(alpha), entityManager.find(Matchday.class, parallel.getId()), false)).isEqualTo(91);
	}

	private Playoff createCup(int numberOfTeams) {
		return playoffService.createBracket(season.getId(), new PlayoffService.BracketSetup(PhaseType.PLAYOFF, "Cup " + id, numberOfTeams, 1,
				PlacementMatches.ALL, 1, null, null, null, null, null, null, false));
	}

	/** The matchday of a race in the first semifinal, alpha against bravo. */
	private UUID semifinalMatchday(Playoff cup) {
		var matchup = round(cup, "Semifinal").getMatchups().getFirst();
		matchup.setTeam1(alpha);
		matchup.setTeam2(bravo);
		return playoffService.addRaceToMatchup(matchup.getId(), null, null, null).getMatchday().getId();
	}

	private PowerRankingService.Saved save(UUID seasonId, UUID stand, String subtitle, List<UUID> order) {
		return service.save(seasonId, stand, subtitle, order, Map.of());
	}

	private Integer rating(Team team, UUID stand) {
		clear();
		return service.view(season.getId(), stand).teams().stream().filter(ranked -> ranked.seasonTeam().getTeam().getId().equals(team.getId()))
				.findFirst().orElseThrow().rating();
	}

	private void race(Matchday matchday, Team home, Team away, String start) {
		var race = helper.createRace(matchday, helper.createMatch(matchday, home, away));
		race.setDateTime(Instant.parse(start));
	}

	private SeasonTeam entry(Team team) {
		return seasonTeams.findBySeasonIdAndTeamId(season.getId(), team.getId()).orElseThrow();
	}

	private SeasonTeam enter(Team team, Integer rating) {
		var entry = new SeasonTeam(season, team);
		entry.setRating(rating);
		return seasonTeams.save(entry);
	}

	private List<UUID> teams(UUID stand) {
		return ids(service.view(season.getId(), stand));
	}

	private static List<UUID> ids(PowerRankingService.View view) {
		return new ArrayList<>(view.teams().stream().map(ranked -> ranked.seasonTeam().getTeam().getId()).toList());
	}

	private void clear() {
		entityManager.flush();
		entityManager.clear();
	}
}
