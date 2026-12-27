package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Team;
import org.ctc.domain.service.PlayoffHomeSides.Leg;
import org.ctc.domain.service.PlayoffHomeSides.Side;
import org.junit.jupiter.api.Test;

class PlayoffHomeSidesTest {

	private static final Instant EARLY = Instant.parse("2035-01-01T19:00:00Z");
	private static final Instant LATE = Instant.parse("2035-01-01T20:00:00Z");

	private final Team alpha = team("ALF");
	private final Team bravo = team("BRV");
	private final PlayoffMatchup matchup = new PlayoffMatchup();

	PlayoffHomeSidesTest() {
		matchup.setTeam1(alpha);
		matchup.setTeam2(bravo);
	}

	@Test
	void givenThreeUndatedRaces_whenPlanned_thenTheHomeTeamAlternatesInPlannedOrder() {
		assertHomes(List.of(leg(3, null, false), leg(1, null, false), leg(2, null, false)), alpha, bravo, alpha);
	}

	@Test
	void givenDatedRaces_whenPlanned_thenTheStartDecidesTheOrder() {
		// given
		var first = leg(1, LATE, false);
		var second = leg(2, EARLY, false);

		// when
		var sides = PlayoffHomeSides.plan(alpha, bravo, List.of(first, second));

		// then
		assertThat(sides).extracting(Side::race).containsExactly(second.race(), first.race());
		assertThat(sides).extracting(Side::home).containsExactly(alpha, bravo);
	}

	@Test
	void givenOnlyRaceTwoWithAStart_whenOrdered_thenThePlannedOrderStays() {
		// given
		var first = leg(1, null, false);
		var second = leg(2, EARLY, false);

		// when / then
		assertThat(PlayoffHomeSides.ordered(List.of(second, first))).containsExactly(first, second);
	}

	@Test
	void givenRaceOneFixedForTheSecondTeam_whenPlanned_thenRaceTwoBelongsToTheFirstTeam() {
		// given
		var fixed = leg(1, null, true);
		fixed.race().seatPlayoffTeams(true);

		// when / then
		assertHomes(List.of(fixed, leg(2, null, false)), bravo, alpha);
	}

	@Test
	void givenBothRacesFixedForTheFirstTeam_whenPlannedAndApplied_thenBothStay() {
		// given
		var legs = List.of(leg(1, null, true), leg(2, null, true));

		// when
		var sides = PlayoffHomeSides.plan(alpha, bravo, legs);
		sides.forEach(Side::apply);

		// then
		assertThat(sides).noneMatch(Side::movesHome);
		assertThat(legs).noneMatch(leg -> leg.race().hasTeamOverrides());
	}

	@Test
	void givenAnImportedRace_whenPlannedAndApplied_thenItsMatchDecides() {
		// given
		var imported = leg(1, null, true);
		var match = new Match();
		match.setHomeTeam(bravo);
		match.setAwayTeam(alpha);
		imported.race().setMatch(match);
		var added = leg(2, null, false);

		// when
		PlayoffHomeSides.plan(alpha, bravo, List.of(imported, added)).forEach(Side::apply);

		// then
		assertThat(imported.race().hasTeamOverrides()).isFalse();
		assertThat(imported.race().getHomeTeam()).isEqualTo(bravo);
		assertThat(added.race().getHomeTeam()).isEqualTo(alpha);
	}

	@Test
	void givenAProposedTeam_whenPlannedOverAStaleOverride_thenRaceTwoNamesTheProposedTeam() {
		// given
		var charlie = team("CHA");
		var second = leg(2, null, false);
		second.race().seatPlayoffTeams(true);

		// when
		var sides = PlayoffHomeSides.plan(alpha, charlie, List.of(leg(1, null, false), second));

		// then
		assertThat(sides.getLast().home()).isEqualTo(charlie);
		assertThat(sides.getLast().away()).isEqualTo(alpha);
		assertThat(sides.getLast().movesHome()).isTrue();
	}

	@Test
	void givenAMissingTeam_whenPlannedAndApplied_thenNoOverrideRemains() {
		// given
		var second = leg(2, null, false);
		second.race().seatPlayoffTeams(true);
		matchup.setTeam1(null);

		// when
		PlayoffHomeSides.plan(null, bravo, List.of(leg(1, null, false), second)).forEach(Side::apply);

		// then
		assertThat(second.race().hasTeamOverrides()).isFalse();
		assertThat(second.race().getHomeTeam()).isNull();
		assertThat(second.race().getAwayTeam()).isEqualTo(bravo);
	}

	private void assertHomes(List<Leg> legs, Team... homes) {
		assertThat(PlayoffHomeSides.plan(alpha, bravo, legs)).extracting(Side::home).containsExactlyElementsOf(Arrays.asList(homes));
	}

	private Leg leg(int number, Instant start, boolean fixed) {
		var race = new Race();
		race.setId(UUID.randomUUID());
		race.setPlayoffMatchup(matchup);
		return new Leg(race, start, number, fixed);
	}

	private static Team team(String shortName) {
		var team = new Team("Test " + shortName, shortName);
		team.setId(UUID.randomUUID());
		return team;
	}
}
