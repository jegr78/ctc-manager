package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.junit.jupiter.api.Test;

class MatchdayGroupTest {

	@Test
	void givenMixedPhases_whenGrouped_thenTablesComeBeforeBracketsAndKeepTheirOrder() {
		// given
		var season = season(2031);
		var regular = phase(season, PhaseType.REGULAR, PhaseLayout.LEAGUE, 0);
		var playoff = phase(season, PhaseType.PLAYOFF, PhaseLayout.BRACKET, 1);
		var roundRobin = phase(season, PhaseType.PLACEMENT, PhaseLayout.LEAGUE, 2);
		var semifinal = new Matchday(playoff, "Semifinal 1", 101);
		var first = new Matchday(regular, "MD 1", 1);
		var second = new Matchday(regular, "MD 2", 2);
		var placement = new Matchday(roundRobin, "Placement 1", 201);

		// when
		var groups = MatchdayGroup.of(List.of(semifinal, first, placement, second));

		// then
		assertThat(groups).extracting(MatchdayGroup::label).containsExactly("Regular season", "Placement", "Playoff");
		assertThat(groups.getFirst().matchdays()).containsExactly(first, second);
	}

	@Test
	void givenTwoSeasons_whenGrouped_thenTheNamesCarryTheSeason() {
		// given
		var older = phase(season(2031), PhaseType.REGULAR, PhaseLayout.LEAGUE, 0);
		var newer = phase(season(2032), PhaseType.REGULAR, PhaseLayout.LEAGUE, 0);

		// when
		var groups = MatchdayGroup.of(List.of(new Matchday(newer, "MD 1", 1), new Matchday(older, "MD 1", 1)));

		// then
		assertThat(groups).extracting(MatchdayGroup::label).containsExactly(
				older.getSeason().getDisplayLabel() + " — Regular season", newer.getSeason().getDisplayLabel() + " — Regular season");
	}

	private static Season season(int year) {
		var season = new Season("Test Season", year, 1);
		season.setId(UUID.randomUUID());
		return season;
	}

	private static SeasonPhase phase(Season season, PhaseType type, PhaseLayout layout, int sortIndex) {
		var phase = new SeasonPhase(season, type, layout, sortIndex);
		phase.setId(UUID.randomUUID());
		return phase;
	}
}
