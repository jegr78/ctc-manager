package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.SeasonRepository;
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
 * Saves the seeding form of a two-team playoff the way the page submits it and reads the seeding
 * data back.
 */
@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class PlayoffSeedingClearIT {

	@Autowired private PlayoffSeedingService playoffSeedingService;
	@Autowired private PlayoffService playoffService;
	@Autowired private TestHelper testHelper;
	@Autowired private SeasonRepository seasonRepository;
	@Autowired private PlayoffMatchupRepository playoffMatchupRepository;
	@Autowired private EntityManager entityManager;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private Playoff playoff;
	private PlayoffMatchup finale;
	private Team alpha;
	private Team bravo;

	@BeforeEach
	void createTwoTeamPlayoff() {
		var season = testHelper.createSeason("Test_SeedClear_" + id);
		alpha = testHelper.createTeam("Test SeedClear Alpha " + id, "Test_SCA_" + id);
		bravo = testHelper.createTeam("Test SeedClear Bravo " + id, "Test_SCB_" + id);
		season.addTeam(alpha);
		season.addTeam(bravo);
		seasonRepository.save(season);
		playoff = playoffService.createPlayoff(season.getId(), "Test SeedClear " + id, 2);
		finale = playoffMatchupRepository.findByRoundPlayoffId(playoff.getId()).stream()
				.min(Comparator.comparing(PlayoffMatchup::getBracketPosition)).orElseThrow();
	}

	@Test
	void givenSeededSlots_whenSavedWithOneSlotCleared_thenTheSlotAndItsSeedNumberAreGone() {
		// given
		save(alpha.getId(), 1, bravo.getId(), 2);

		// when
		save(alpha.getId(), 1, null, null);

		// then
		var data = reloaded();
		assertThat(data.seededTeamIds()).as("seeded teams after the clear").containsExactly(alpha.getId());
		assertThat(data.seedNumbers()).as("seed numbers after the clear").containsOnlyKeys(alpha.getId());
		assertThat(data.firstRound().getMatchups().getFirst().getTeam2()).as("cleared slot").isNull();
	}

	@Test
	void givenSeededSlots_whenSavedAllEmpty_thenNoSlotAndNoSeedNumberRemains() {
		// given
		save(alpha.getId(), 1, bravo.getId(), 2);

		// when
		save(null, null, null, null);

		// then
		var data = reloaded();
		assertThat(data.seededTeamIds()).as("seeded teams").isEmpty();
		assertThat(data.seedNumbers()).as("seed numbers").isEmpty();
	}

	@Test
	void givenStartedPlayoff_whenSeedingSaved_thenRejectedWithoutChanges() {
		// given
		save(alpha.getId(), 1, bravo.getId(), 2);
		playoffService.addRaceToMatchup(finale.getId(), null, null, null);
		playoffService.setWinnerManually(finale.getId(), alpha.getId(), "Test_SeedClear bravo withdrew");

		// when / then
		assertThat(reloaded().seedingFrozen()).as("seeding is frozen").isTrue();
		assertThatThrownBy(() -> save(null, null, null, null))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("Seeding is frozen once a playoff matchup has results or a winner");
		var data = reloaded();
		assertThat(data.seededTeamIds()).as("slots unchanged").containsExactlyInAnyOrder(alpha.getId(), bravo.getId());
		assertThat(data.seedNumbers()).as("seed numbers unchanged").containsOnlyKeys(alpha.getId(), bravo.getId());
	}

	@Test
	void givenOneTeamInBothSlots_whenSeedingSaved_thenRejectedWithoutChanges() {
		// given
		save(alpha.getId(), 1, bravo.getId(), 2);

		// when / then
		assertThatThrownBy(() -> save(alpha.getId(), 1, alpha.getId(), 2)).as("team in two slots of a matchup")
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage(alpha.getShortName() + " is assigned to more than one slot");
		assertUnchanged();
	}

	@Test
	void givenOneTeamInTwoMatchups_whenSeedingSaved_thenRejectedWithoutChanges() {
		// given
		var season = testHelper.createSeason("Test_SeedClear_Pair_" + id);
		season.addTeam(alpha);
		seasonRepository.save(season);
		var bracket = playoffService.createPlayoff(season.getId(), "Test SeedClear Pair " + id, 4);
		var semis = playoffMatchupRepository.findByRoundPlayoffId(bracket.getId()).stream()
				.filter(matchup -> matchup.getRound().getRoundIndex() == 0).toList();
		playoffSeedingService.saveSeed(bracket.getId(), List.of(
				new PlayoffSeedingService.SeedEntry(semis.getFirst().getId(), 1, alpha.getId(), null)));

		// when / then
		assertThatThrownBy(() -> playoffSeedingService.saveSeed(bracket.getId(), List.of(
				new PlayoffSeedingService.SeedEntry(semis.getLast().getId(), 2, alpha.getId(), null))))
				.as("team already seated in the other matchup").isInstanceOf(IllegalArgumentException.class)
				.hasMessage(alpha.getShortName() + " is assigned to more than one slot");
		entityManager.flush();
		entityManager.clear();
		assertThat(playoffMatchupRepository.findById(semis.getLast().getId()).orElseThrow().getTeam2())
				.as("slot unchanged").isNull();
	}

	@Test
	void givenOneSeedNumberForTwoTeams_whenSeedingSaved_thenRejectedWithoutChanges() {
		// given
		save(alpha.getId(), 1, bravo.getId(), 2);

		// when / then
		assertThatThrownBy(() -> save(bravo.getId(), 1, alpha.getId(), 1)).as("shared seed number")
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("Seed number 1 is assigned to more than one team");
		assertUnchanged();
	}

	@Test
	void givenOneDrivenAndOneOpenSemifinal_whenOnlyNumbersChange_thenResultsAndTeamsOfBothStay() {
		// given
		var season = testHelper.createSeason("Test_SeedClear_Open_" + id);
		var teams = java.util.stream.IntStream.range(0, 4).mapToObj(i -> testHelper.createTeam("Test SeedClear Open " + i + " " + id, "Test_SO" + i + "_" + id)).toList();
		teams.forEach(season::addTeam);
		seasonRepository.save(season);
		var bracket = playoffService.createPlayoff(season.getId(), "Test SeedClear Open " + id, 4);
		var semifinals = bracket.getRounds().getFirst().getMatchups();
		playoffSeedingService.saveSeed(bracket.getId(), numbered(semifinals, teams, 1, 4, 2, 3));
		var driven = playoffService.addRaceToMatchup(semifinals.get(0).getId(), null, null, null);
		var open = playoffService.addRaceToMatchup(semifinals.get(1).getId(), null, null, null);
		var driver = testHelper.createDriver("test_seedclear_" + id, "Test SeedClear " + id);
		var result = new org.ctc.domain.model.RaceResult(driven, driver, 1, 1, false);
		result.setPointsTotal(20);
		entityManager.persist(result);
		driven.getResults().add(result);
		entityManager.flush();
		entityManager.clear();

		// when
		playoffSeedingService.saveSeed(bracket.getId(), numbered(semifinals, teams, 9, 12, 10, 11));
		entityManager.flush();
		entityManager.clear();

		// then
		assertThat(playoffSeedingService.getSeedingData(bracket.getId()).seedNumbers().values()).containsExactlyInAnyOrder(9, 12, 10, 11);
		var after = List.of(entityManager.find(org.ctc.domain.model.Race.class, driven.getId()), entityManager.find(org.ctc.domain.model.Race.class, open.getId()));
		assertThat(after).extracting(race -> race.getHomeTeam().getId()).as("the order of the seeds is the same").containsExactly(teams.get(0).getId(), teams.get(2).getId());
		assertThat(after.getFirst().getResults()).singleElement().satisfies(stored -> assertThat(stored.getPointsTotal()).isEqualTo(20));
		assertThat(after.getLast().getResults()).isEmpty();
	}

	private static List<PlayoffSeedingService.SeedEntry> numbered(List<PlayoffMatchup> matchups, List<Team> teams, int... numbers) {
		return java.util.stream.IntStream.range(0, numbers.length)
				.mapToObj(i -> new PlayoffSeedingService.SeedEntry(matchups.get(i / 2).getId(), i % 2 + 1, teams.get(i).getId(), numbers[i])).toList();
	}

	@Test
	void givenDecidedMatchup_whenOnlyNumbersChange_thenTheyAreSavedAndItsSidesStay() {
		// given
		save(alpha.getId(), 1, bravo.getId(), 2);
		var race = playoffService.addRaceToMatchup(finale.getId(), null, null, null);
		var home = race.getHomeTeam().getId();
		playoffService.setWinnerManually(finale.getId(), alpha.getId(), "Test_SeedClear bravo withdrew");

		// when
		save(alpha.getId(), 12, bravo.getId(), 9);

		// then
		var data = reloaded();
		assertThat(data.seedNumbers()).isEqualTo(java.util.Map.of(alpha.getId(), 12, bravo.getId(), 9));
		var matchup = data.firstRound().getMatchups().getFirst();
		assertThat(List.of(matchup.getTeam1().getId(), matchup.getTeam2().getId(), matchup.getWinner().getId()))
				.containsExactly(alpha.getId(), bravo.getId(), alpha.getId());
		assertThat(entityManager.find(org.ctc.domain.model.Race.class, race.getId()).getHomeTeam().getId()).as("home side").isEqualTo(home);
		assertThatThrownBy(() -> save(alpha.getId(), 9, bravo.getId(), 9)).isInstanceOf(IllegalArgumentException.class)
				.hasMessage("Seed number 9 is assigned to more than one team");
		assertThatThrownBy(() -> save(bravo.getId(), 12, alpha.getId(), 9)).as("exchanged teams").isInstanceOf(IllegalStateException.class);
	}

	@ParameterizedTest
	@ValueSource(ints = {-3, 0, 200, Integer.MAX_VALUE})
	void givenSeedNumberOutOfRange_whenSaved_thenRejectedWithoutChanges(int number) {
		// given
		save(alpha.getId(), 1, bravo.getId(), 2);

		// when / then
		assertThatThrownBy(() -> save(alpha.getId(), number, bravo.getId(), 2)).as("the form").isInstanceOf(IllegalArgumentException.class)
				.hasMessage("Seed number " + number + " is not between 1 and 199");
		assertThatThrownBy(() -> playoffSeedingService.saveSeedNumbers(playoff.getId(), java.util.Map.of(alpha.getId(), number)))
				.as("the numbers alone").isInstanceOf(IllegalArgumentException.class);
		assertUnchanged();
		save(alpha.getId(), 199, bravo.getId(), 2);
		assertThat(reloaded().seedNumbers()).containsEntry(alpha.getId(), 199);
	}

	@Test
	void givenStartedPlayoff_whenAFormWithoutEveryTeamIsSaved_thenNoNumberIsLost() {
		// given
		save(alpha.getId(), 1, bravo.getId(), 2);
		playoffService.addRaceToMatchup(finale.getId(), null, null, null);
		playoffService.setWinnerManually(finale.getId(), alpha.getId(), "Test_SeedClear bravo withdrew");

		// when / then
		for (var part : List.<List<PlayoffSeedingService.SeedEntry>>of(List.of(), List.of(new PlayoffSeedingService.SeedEntry(finale.getId(), 1, alpha.getId(), 5)))) {
			assertThatThrownBy(() -> playoffSeedingService.saveSeed(playoff.getId(), part)).isInstanceOf(IllegalArgumentException.class)
					.hasMessage("The form did not contain every team of the first round. Open the page again");
		}
		assertUnchanged();
	}

	private void assertUnchanged() {
		var data = reloaded();
		var matchup = data.firstRound().getMatchups().getFirst();
		assertThat(List.of(matchup.getTeam1().getId(), matchup.getTeam2().getId())).as("slots")
				.containsExactly(alpha.getId(), bravo.getId());
		assertThat(data.seedNumbers()).as("seed numbers")
				.isEqualTo(java.util.Map.of(alpha.getId(), 1, bravo.getId(), 2));
	}

	@Test
	void givenSlotOfAnotherPlayoff_whenSeedingSaved_thenRejected() {
		// given
		var otherSeason = testHelper.createSeason("Test_SeedClear_Other_" + id);
		var other = playoffService.createPlayoff(otherSeason.getId(), "Test SeedClear Other " + id, 2);
		var foreignMatchup = playoffMatchupRepository.findByRoundPlayoffId(other.getId()).getFirst();

		// when / then
		assertThatThrownBy(() -> playoffSeedingService.saveSeed(playoff.getId(), List.of(
				new PlayoffSeedingService.SeedEntry(foreignMatchup.getId(), 1, alpha.getId(), 1))))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("The seeding slot does not belong to this playoff");
		entityManager.flush();
		entityManager.clear();
		assertThat(playoffMatchupRepository.findById(foreignMatchup.getId()).orElseThrow().getTeam1())
				.as("the other playoff's slot").isNull();
	}

	@Test
	void givenSlotOfALaterRoundOrWithoutMatchup_whenSeedingSaved_thenRejected() {
		// given
		var fourTeams = testHelper.createSeason("Test_SeedClear_Four_" + id);
		var bracket = playoffService.createPlayoff(fourTeams.getId(), "Test SeedClear Four " + id, 4);
		var laterRound = playoffMatchupRepository.findByRoundPlayoffId(bracket.getId()).stream()
				.filter(matchup -> matchup.getRound().getRoundIndex() == 1).findFirst().orElseThrow();

		// when / then
		assertThatThrownBy(() -> playoffSeedingService.saveSeed(bracket.getId(), List.of(
				new PlayoffSeedingService.SeedEntry(laterRound.getId(), 1, alpha.getId(), 1))))
				.as("a later-round slot").isInstanceOf(IllegalArgumentException.class)
				.hasMessage("The seeding slot does not belong to this playoff");
		assertThatThrownBy(() -> playoffSeedingService.saveSeed(bracket.getId(), List.of(
				new PlayoffSeedingService.SeedEntry(null, 1, alpha.getId(), 1))))
				.as("a slot without matchup").isInstanceOf(IllegalArgumentException.class)
				.hasMessage("The seeding slot does not belong to this playoff");
	}

	@Test
	void givenOneSeedNumberForTwoSlots_whenAutoSeeded_thenRejectedWithAMessage() {
		// given
		save(alpha.getId(), 1, bravo.getId(), null);

		// when / then
		assertThatThrownBy(() -> playoffSeedingService.autoSeedBracket(playoff.getId()))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("Auto-seeding needs seed numbers for all 2 teams, found 1");
	}

	private void save(UUID team1, Integer seed1, UUID team2, Integer seed2) {
		playoffSeedingService.saveSeed(playoff.getId(), List.of(
				new PlayoffSeedingService.SeedEntry(finale.getId(), 1, team1, seed1),
				new PlayoffSeedingService.SeedEntry(finale.getId(), 2, team2, seed2)));
		entityManager.flush();
		entityManager.clear();
	}

	private PlayoffSeedingService.SeedingData reloaded() {
		entityManager.flush();
		entityManager.clear();
		return playoffSeedingService.getSeedingData(playoff.getId());
	}
}
