package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.exception.ValidationException;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.Season;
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
		helper.createMatch(md1, alpha, second);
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
	void givenReplacedTeamStillPairedLater_whenOpeningAnEarlierStand_thenItStaysUntilItsLastMatch() {
		// given
		helper.createMatch(entityManager.find(Matchday.class, md2.getId()), bravo, second);
		clear();

		// when / then
		assertThat(teams(md2.getId())).contains(second.getId()).doesNotContain(substitute.getId());
		assertThat(teams(md3.getId())).contains(substitute.getId()).doesNotContain(second.getId());
	}

	@Test
	void givenNoMatchOfTheReplacedTeam_whenOpeningTheStands_thenOnlyThePreSeasonShowsIt() {
		// given
		entityManager.find(Matchday.class, md1.getId()).getMatches().clear();
		clear();

		// when / then
		assertThat(teams(season.getId())).contains(second.getId()).doesNotContain(substitute.getId());
		assertThat(teams(md1.getId())).contains(substitute.getId()).doesNotContain(second.getId());
	}

	@Test
	void givenSavedPreSeason_whenOpeningLaterStands_thenTheyStartWithItsOrderAndTheSuccessorTakesThePlace() {
		// given
		service.save(season.getId(), season.getId(), "", List.of(second.getId(), bravo.getId(), alpha.getId(), first.getId()));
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
		service.save(season.getId(), season.getId(), "", List.of(alpha.getId(), first.getId(), second.getId(), bravo.getId()));
		service.save(season.getId(), md2.getId(), "Halfway", List.of(bravo.getId(), alpha.getId(), first.getId(), substitute.getId()));
		clear();

		// when
		service.save(season.getId(), season.getId(), "", List.of(second.getId(), first.getId(), alpha.getId(), bravo.getId()));
		clear();

		// then
		assertThat(teams(season.getId())).containsExactly(second.getId(), first.getId(), alpha.getId(), bravo.getId());
		assertThat(teams(md2.getId())).containsExactly(bravo.getId(), alpha.getId(), first.getId(), substitute.getId());
		assertThat(service.view(season.getId(), md2.getId()).subtitle()).isEqualTo("Halfway");
		assertThat(rankings.findBySeasonId(season.getId())).as("one row per stand").hasSize(2);
		assertThat(service.view(season.getId(), null).stand().label()).as("opens with the latest saved stand").isEqualTo("MD 2");
	}

	@Test
	void givenSameOrderAgain_whenSaving_thenNothingChanged() {
		// given
		var order = List.of(alpha.getId(), first.getId(), second.getId(), bravo.getId());
		assertThat(service.save(season.getId(), md1.getId(), "MD 1", order).changed()).isTrue();

		// when / then
		assertThat(service.save(season.getId(), md1.getId(), " ", order).changed()).as("the stand's own name is the default subtitle").isFalse();
		assertThat(service.save(season.getId(), md1.getId(), "Opening night", order).changed()).isTrue();
	}

	@Test
	void givenIncompleteOrderWithForeignTeams_whenSaving_thenOnlyTheTeamsOfTheStandAreStored() {
		// when
		var saved = service.save(season.getId(), md1.getId(), "", List.of(substitute.getId(), bravo.getId(), UUID.randomUUID(), bravo.getId()));

		// then
		assertThat(saved.sheet().teams()).extracting(entry -> entry.getTeam().getId())
				.containsExactly(bravo.getId(), alpha.getId(), first.getId(), second.getId());
	}

	@Test
	void givenUnknownStandOrTooLongSubtitle_whenSaving_thenRejected() {
		// when / then
		assertThatThrownBy(() -> service.save(season.getId(), UUID.randomUUID(), "", List.of(alpha.getId())))
				.isInstanceOf(EntityNotFoundException.class);
		assertThatThrownBy(() -> service.save(season.getId(), md1.getId(), "x".repeat(121), List.of(alpha.getId())))
				.isInstanceOf(ValidationException.class).hasMessageContaining("120");
	}

	@Test
	void givenPlayoff_whenListingStands_thenItsRoundsFollowTheMatchdaysWithAllTeams() {
		// given
		var playoff = helper.createPlayoffInPhase(seasons.findById(season.getId()).orElseThrow(), "Test Playoff " + id, 4);
		clear();

		// when
		var view = service.view(season.getId(), playoff.getRounds().getFirst().getId());

		// then
		assertThat(view.phases()).hasSize(3);
		assertThat(view.phases().getFirst().stands()).extracting(PowerRankingService.StandLink::label).containsExactly("Pre Season");
		assertThat(view.phases().get(1).stands()).extracting(PowerRankingService.StandLink::label).containsExactly("MD 1", "MD 2", "MD 3");
		assertThat(view.phases().get(2).stands()).extracting(PowerRankingService.StandLink::id).startsWith(rounds(playoff).getFirst());
		assertThat(ids(view)).as("beaten teams stay ranked").hasSize(4).contains(substitute.getId());
	}

	@Test
	void givenSavedMatchday_whenItIsDeleted_thenItsRankingGoesWithIt() {
		// given
		service.save(season.getId(), md3.getId(), "", List.of(alpha.getId()));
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
		service.save(season.getId(), md1.getId(), "Opening night", List.of(second.getId(), bravo.getId()));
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

	private static List<UUID> rounds(Playoff playoff) {
		return playoff.getRounds().stream().map(round -> round.getId()).toList();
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
