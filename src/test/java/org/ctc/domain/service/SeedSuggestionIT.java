package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PlacementMatches;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class SeedSuggestionIT {

	@Autowired private PlayoffSeedingService seeding;
	@Autowired private PlayoffService playoffs;
	@Autowired private SeasonPhaseService phases;
	@Autowired private SeasonRepository seasons;
	@Autowired private MatchRepository matches;
	@Autowired private StandingsService standings;
	@Autowired private TestHelper helper;
	@Autowired private jakarta.persistence.EntityManager entities;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private final List<Team> teams = new ArrayList<>();
	private Season season;

	@BeforeEach
	void playARegularSeasonOfFourteenTeams() {
		season = helper.createSeason("Test_SeedSuggest_" + id);
		for (int i = 1; i <= 14; i++) {
			var team = helper.createTeam("Test Seed Suggest " + i + " " + id, "Test_G%02d_%s".formatted(i, id));
			teams.add(team);
			season.addTeam(team);
		}
		seasons.save(season);
		var regular = phases.findRegularPhase(season.getId());
		teams.forEach(team -> entities.persist(new PhaseTeam(regular, team)));
		var day = helper.createMatchdayInRegularPhase(season, "MD 1", 1);
		for (int i = 0; i < 7; i++) {
			var match = helper.createMatch(day, team(i + 1), team(14 - i));
			match.setHomeScore(100 - i);
			match.setAwayScore(50);
			matches.save(match);
		}
		entities.flush();
	}

	@Test
	void givenWithdrawnTeam_whenTheOthersAreSeated_thenTheyMoveUpFromTheBestPlace() {
		// given
		var bracket = placement();
		var table = table();

		// when
		seat(bracket, table.get(8), table.get(13), table.get(11), table.get(12), table.get(9));

		// then
		var data = seeding.getSeedingData(bracket.getId());
		assertThat(data.suggestsNumbers()).isTrue();
		assertThat(numbers(data, table.get(8), table.get(9), table.get(11), table.get(12), table.get(13))).containsExactly(9, 10, 11, 12, 13);
		assertThat(data.regularPlaces()).as("the table itself keeps its places").containsEntry(table.get(13).getId(), 14);
	}

	@Test
	void givenStoredNumbersWithGaps_whenOpenedAndSeededAutomatically_thenTheyStayAndTheirOrderDecides() {
		// given
		var bracket = placement();
		var table = table();
		var stored = new HashMap<UUID, Integer>();
		int[] seeds = {9, 10, 12, 13, 14, 17, 21, 99};
		for (int i = 0; i < seeds.length; i++) stored.put(table.get(i).getId(), seeds[i]);
		seeding.saveSeedNumbers(bracket.getId(), stored);
		entities.flush();

		// when
		seeding.autoSeedBracket(bracket.getId());

		// then
		var data = seeding.getSeedingData(bracket.getId());
		assertThat(data.suggestsNumbers()).isFalse();
		assertThat(data.canSuggest()).as("the table can still fill the form again").isTrue();
		assertThat(data.seedNumber(table.get(4).getId())).isEqualTo(14);
		assertThat(bracket.getRounds().getFirst().getMatchups()).extracting(match -> List.of(data.seedNumber(match.getTeam1().getId()), data.seedNumber(match.getTeam2().getId())))
				.containsExactly(List.of(9, 99), List.of(13, 14), List.of(12, 17), List.of(10, 21));
	}

	@Test
	void givenEqualTeamsInTwoGroups_whenSeated_thenOnlyTheirNumbersStayEmpty() {
		// given
		var regular = phases.findRegularPhase(season.getId());
		regular.setLayout(PhaseLayout.GROUPS);
		var group = new SeasonPhaseGroup(regular, "Test Group", 1);
		entities.persist(group);
		var second = matches.findByMatchdayPhaseId(regular.getId()).stream().filter(match -> match.getHomeTeam().equals(team(2))).findFirst().orElseThrow();
		second.setHomeScore(100);
		entities.flush();
		var bracket = placement();

		// when
		seat(bracket, team(1), team(2), team(3), team(4));

		// then
		assertThat(numbers(seeding.getSeedingData(bracket.getId()), team(1), team(2), team(3), team(4))).containsExactly(null, null, 11, 12);
	}

	@Test
	void givenSeasonWithoutResults_whenOpened_thenNothingIsSuggested() {
		// given
		matches.findByMatchdayPhaseId(phases.findRegularPhase(season.getId()).getId()).forEach(match -> {
			match.setHomeScore(null);
			match.setAwayScore(null);
		});
		entities.flush();

		// when / then
		assertThat(seeding.getSeedingData(placement().getId()).suggestsNumbers()).isFalse();
	}

	private Playoff placement() {
		return playoffs.createBracket(season.getId(), new PlayoffService.BracketSetup(PhaseType.PLACEMENT, "Test Placement " + id, 8, 9,
				PlacementMatches.ALL, 1, null, null, null, null, null, null, false));
	}

	private void seat(Playoff bracket, Team... seated) {
		var opening = bracket.getRounds().getFirst().getMatchups();
		for (int i = 0; i < seated.length; i++) seeding.seedTeam(opening.get(i / 2).getId(), seated[i].getId(), i % 2 + 1);
	}

	private Team team(int place) {
		return teams.get(place - 1);
	}

	private List<Team> table() {
		return standings.officialStandings(phases.findRegularPhase(season.getId()).getId(), null).stream().map(StandingsService.TeamStanding::getTeam).toList();
	}

	private static List<Integer> numbers(PlayoffSeedingService.SeedingData data, Team... seated) {
		return Arrays.stream(seated).map(team -> data.seedNumber(team.getId())).toList();
	}
}
