package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.PlayoffRound;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Team;
import org.junit.jupiter.api.Test;

class PlayoffFieldTest {

	private static final int BEST_PLACE = 9;

	private final List<PlayoffRound> rounds = new ArrayList<>();
	private final PlayoffRound first = round(BEST_PLACE, 4);
	private final PlayoffRound second = round(BEST_PLACE, 2);
	private final PlayoffRound finale = round(BEST_PLACE, 1);
	private final PlayoffRound eleventh = round(BEST_PLACE + 2, 1);
	private final PlayoffRound beaten = round(BEST_PLACE + 4, 2);
	private final PlayoffRound thirteenth = round(BEST_PLACE + 4, 1);
	private final PlayoffRound fifteenth = round(BEST_PLACE + 6, 1);

	PlayoffFieldTest() {
		connect(first, second, beaten);
		connect(second, finale, eleventh);
		connect(beaten, thirteenth, fifteenth);
	}

	@Test
	void givenAnyOrderOfTheRounds_whenAskedForAnOpenSlot_thenOnlyItsFeedersDecide() {
		// given
		pair(first, 0);
		bye(first, 1);
		pair(first, 2);
		pair(first, 3);

		// when / then
		for (int shift = 0; shift < rounds.size(); shift++) {
			var order = new ArrayList<>(rounds);
			Collections.rotate(order, shift);
			var field = PlayoffField.of(order);
			assertThat(field.slotExpected(beaten.getMatchups().getFirst(), true)).as("the undecided match, order %d", shift).isTrue();
			assertThat(field.slotExpected(beaten.getMatchups().getFirst(), false)).as("the bye, order %d", shift).isFalse();
			assertThat(field.slotExpected(finale.getMatchups().getFirst(), true)).as("the final, order %d", shift).isTrue();
		}
	}

	@Test
	void givenFiveTeams_whenAllByesAreDeclared_thenRangesEndAtTheTeamsAndTheBeatenOneNeedsNoMatch() {
		// given
		bye(first, 0);
		pair(first, 1);
		bye(first, 2);
		bye(first, 3);

		// when
		var field = PlayoffField.of(rounds);

		// then
		assertThat(List.of(field.lastPlace(first), field.lastPlace(second))).containsExactly(13, 12);
		assertThat(rounds).filteredOn(field::isUsed).containsExactly(first, second, finale, eleventh);
		assertThat(first.getMatchups()).filteredOn(field::holdsMatch).containsExactly(first.getMatchups().get(1));
		assertThat(second.getMatchups()).allMatch(field::holdsMatch);
	}

	@Test
	void givenFiveTeams_whenOneByeIsNotDeclared_thenEveryRoundCountsAsFull() {
		// given
		bye(first, 0);
		pair(first, 1);
		bye(first, 2);
		first.getMatchups().get(3).setTeam1(team());

		// when
		var field = PlayoffField.of(rounds);

		// then
		assertThat(List.of(field.lastPlace(first), field.lastPlace(second), field.lastPlace(beaten))).containsExactly(16, 12, 16);
		assertThat(rounds).allMatch(field::isUsed).allMatch(field::holdsMatch);
	}

	@Test
	void givenSixTeamsWithByesInBothHalves_whenAsked_thenTheRoundThatOnlyPassesTeamsOnStaysWithoutAMatch() {
		// given
		bye(first, 0);
		pair(first, 1);
		bye(first, 2);
		pair(first, 3);

		// when
		var field = PlayoffField.of(rounds);

		// then
		assertThat(List.of(field.lastPlace(first), field.lastPlace(beaten))).containsExactly(14, 14);
		assertThat(rounds).filteredOn(field::isUsed).containsExactly(first, second, finale, eleventh, beaten, thirteenth);
		assertThat(rounds).filteredOn(field::holdsMatch).containsExactly(first, second, finale, eleventh, thirteenth);
	}

	@Test
	void givenSevenTeams_whenAsked_thenOnlyTheMatchForTheLastPlacesIsUnused() {
		// given
		bye(first, 0);
		pair(first, 1);
		pair(first, 2);
		pair(first, 3);

		// when
		var field = PlayoffField.of(rounds);

		// then
		assertThat(List.of(field.lastPlace(first), field.lastPlace(beaten))).containsExactly(15, 15);
		assertThat(rounds).filteredOn(round -> !field.isUsed(round)).containsExactly(fifteenth);
	}

	@Test
	void givenSixTeamsWithBothByesInOneHalf_whenAsked_thenTheLastPlaceIsTheNumberOfTeams() {
		// given
		bye(first, 0);
		bye(first, 1);
		pair(first, 2);
		pair(first, 3);

		// when
		var field = PlayoffField.of(rounds);

		// then
		assertThat(List.of(field.bestPlace(beaten), field.bestPlace(thirteenth), field.bestPlace(fifteenth))).containsExactly(13, 13, 14);
		assertThat(List.of(field.bestPlace(first), field.bestPlace(finale), field.bestPlace(eleventh))).containsExactly(9, 9, 11);
		assertThat(field.placeAfterLosing(beaten)).isEqualTo(14);
	}

	@Test
	void givenOpenSlots_whenAskedForThePlaces_thenEveryRoundPlaysForItsOwn() {
		// given
		bye(first, 0);
		bye(first, 1);
		pair(first, 2);

		// when
		var field = PlayoffField.of(rounds);

		// then
		assertThat(field.bestPlace(fifteenth)).isEqualTo(15);
		assertThat(field.placeAfterLosing(beaten)).isEqualTo(15);
	}

	@Test
	void givenRaceInARoundNobodyReaches_whenAsked_thenTheRoundStaysVisibleAndItsPlaceOpen() {
		// given
		bye(first, 0);
		pair(first, 1);
		bye(first, 2);
		bye(first, 3);
		var left = thirteenth.getMatchups().getFirst();
		left.setTeam1(team());
		assertThat(PlayoffField.of(rounds).settledWithoutMatch()).containsExactly(left);

		// when
		left.getRaces().add(new Race());

		// then
		var field = PlayoffField.of(rounds);
		assertThat(field.isUsed(thirteenth)).isTrue();
		assertThat(field.holdsMatch(thirteenth)).isTrue();
		assertThat(field.settledWithoutMatch()).isEmpty();
	}

	private PlayoffRound round(int bestPlace, int matchups) {
		var round = new PlayoffRound(new Playoff(), "Test round", rounds.size());
		round.setBestPlace(bestPlace);
		for (int position = 0; position < matchups; position++) {
			var matchup = new PlayoffMatchup(round, position);
			matchup.setId(UUID.randomUUID());
			round.getMatchups().add(matchup);
		}
		rounds.add(round);
		return round;
	}

	private static void connect(PlayoffRound from, PlayoffRound winners, PlayoffRound losers) {
		for (var matchup : from.getMatchups()) {
			matchup.setNextMatchup(winners.getMatchups().get(matchup.getBracketPosition() / 2));
			matchup.setLoserNextMatchup(losers.getMatchups().get(matchup.getBracketPosition() / 2));
		}
	}

	private static void pair(PlayoffRound round, int position) {
		round.getMatchups().get(position).setTeam1(team());
		round.getMatchups().get(position).setTeam2(team());
	}

	private static void bye(PlayoffRound round, int position) {
		var matchup = round.getMatchups().get(position);
		matchup.setTeam1(team());
		matchup.setWinner(matchup.getTeam1());
		matchup.setBye(true);
		matchup.getNextMatchup().setSlot(matchup.feedsFirstSlot(), matchup.getTeam1());
	}

	private static Team team() {
		var team = new Team("Test Field Team", "T-FLD");
		team.setId(UUID.randomUUID());
		return team;
	}
}
