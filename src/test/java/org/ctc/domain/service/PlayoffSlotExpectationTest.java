package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.PlayoffRound;
import org.ctc.domain.model.Team;
import org.junit.jupiter.api.Test;

class PlayoffSlotExpectationTest {

	@Test
	void givenAnyOrderOfTheMatchups_whenAskedForAnOpenSlot_thenOnlyItsFeedersDecide() {
		// given
		var semifinal = matchup(0, 0);
		var byeSemifinal = matchup(0, 1);
		var finale = matchup(1, 0);
		var thirdPlace = matchup(2, 0);
		for (var feeder : List.of(semifinal, byeSemifinal)) {
			feeder.setNextMatchup(finale);
			feeder.setLoserNextMatchup(thirdPlace);
		}
		byeSemifinal.setTeam1(new Team("Test Bye Team", "T-BYE"));
		byeSemifinal.setWinner(byeSemifinal.getTeam1());
		byeSemifinal.setBye(true);
		var matchups = List.of(semifinal, byeSemifinal, finale, thirdPlace);

		// when / then
		for (int shift = 0; shift < matchups.size(); shift++) {
			var order = new ArrayList<>(matchups);
			java.util.Collections.rotate(order, shift);
			assertThat(PlayoffService.slotExpected(order, thirdPlace, true)).as("the undecided semifinal, order %d", shift).isTrue();
			assertThat(PlayoffService.slotExpected(order, thirdPlace, false)).as("the bye, order %d", shift).isFalse();
			assertThat(PlayoffService.slotExpected(order, finale, true)).as("the final, order %d", shift).isTrue();
		}
	}

	private static PlayoffMatchup matchup(int roundIndex, int position) {
		var matchup = new PlayoffMatchup(new PlayoffRound(new Playoff(), "Test round", roundIndex), position);
		matchup.setId(UUID.randomUUID());
		return matchup;
	}
}
