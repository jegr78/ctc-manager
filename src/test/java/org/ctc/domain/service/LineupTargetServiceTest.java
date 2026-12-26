package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.ctc.domain.model.*;
import org.junit.jupiter.api.Test;

class LineupTargetServiceTest {
    @Test
    void givenPlayoffLegWithoutFirstTeam_whenLabelling_thenNameTheOpenSlot() {
        // given
        var team = team("T-LTA");
        var race = leg(null, team);
        // when
        var label = LineupTargetService.label(race, team);
        // then
        assertThat(label).as("a waiting pairing is labelled instead of failing").isEqualTo("Test final | T-LTA vs TBD (away) | No start time");
    }

    @Test
    void givenCompletePlayoffLeg_whenLabelling_thenNameTheOpponentForBothSides() {
        // given
        var home = team("T-LTH");
        var away = team("T-LTA");
        var race = leg(home, away);
        // when / then
        assertThat(LineupTargetService.label(race, home)).isEqualTo("Test final | T-LTH vs T-LTA (home) | No start time");
        assertThat(LineupTargetService.label(race, away)).isEqualTo("Test final | T-LTA vs T-LTH (away) | No start time");
    }

    private static Team team(String name) {
        var team = new Team(name, name);
        team.setId(UUID.randomUUID());
        return team;
    }

    private static Race leg(Team home, Team away) {
        var phase = new SeasonPhase(new Season("Test_LineupTarget"), PhaseType.PLAYOFF, PhaseLayout.BRACKET, 0);
        var matchup = new PlayoffMatchup(new PlayoffRound(), 0);
        matchup.setTeam1(home);
        matchup.setTeam2(away);
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(new Matchday(phase, "Test final", 1));
        race.setPlayoffMatchup(matchup);
        matchup.getRaces().add(race);
        return race;
    }
}
