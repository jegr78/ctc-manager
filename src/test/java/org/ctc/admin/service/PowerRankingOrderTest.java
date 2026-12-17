package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.junit.jupiter.api.Test;

class PowerRankingOrderTest {

	private final SeasonRepository seasons = mock(SeasonRepository.class);
	private final SeasonTeamRepository seasonTeams = mock(SeasonTeamRepository.class);
	private final PowerRankingOrder order = new PowerRankingOrder(seasons, seasonTeams);

	@Test
	void givenReplacedAndForeignTeams_whenResolving_thenCurrentTeamsKeepTheRankOfTheirSubmittedPosition() {
		// given
		var season = season();
		var alpha = seasonTeam(season, "Test Alpha");
		var bravo = seasonTeam(season, "Test Bravo");
		var replaced = seasonTeam(season, "Test Replaced");
		replaced.setSuccessor(bravo);
		when(seasons.findByYearAndNumber(2027, 1)).thenReturn(List.of(season));
		when(seasonTeams.findBySeasonId(season.getId())).thenReturn(List.of(alpha, bravo, replaced));

		// when
		var ranked = order.resolve(2027, 1, List.of(bravo.getTeam().getId(), replaced.getTeam().getId(),
				UUID.randomUUID(), alpha.getTeam().getId()));

		// then
		assertThat(ranked).extracting(r -> r.rank() + ". " + r.seasonTeam().getTeam().getName())
				.as("left-out teams leave gaps").containsExactly("1. Test Bravo", "4. Test Alpha");
	}

	@Test
	void givenUnknownSeasonGroup_whenResolving_thenFail() {
		// given
		when(seasons.findByYearAndNumber(2099, 9)).thenReturn(List.of());

		// when / then
		assertThatThrownBy(() -> order.resolve(2099, 9, List.of())).isInstanceOf(IllegalStateException.class);
	}

	private static Season season() {
		var season = new Season("Test Season", 2027, 1);
		season.setId(UUID.randomUUID());
		return season;
	}

	private static SeasonTeam seasonTeam(Season season, String name) {
		var team = new Team(name, name.substring(5, 8).toUpperCase());
		team.setId(UUID.randomUUID());
		return new SeasonTeam(season, team);
	}
}
