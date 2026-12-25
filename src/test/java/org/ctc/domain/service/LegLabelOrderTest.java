package org.ctc.domain.service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.Team;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LegLabelOrderTest {

    @Test
    void givenTheLegOfTheLaterMatchdayStartsFirst_whenLabelled_thenPicksAndLineupsCallItLegOne() {
        // given
        var season = new Season("Test label season");
        var phase = new SeasonPhase();
        phase.setSeason(season);
        phase.setPhaseType(PhaseType.PLAYOFF);
        var home = team("Test Label Home", "Test_LLH");
        var match = new Match(new Matchday(phase, "Test label day 1", 1), home, team("Test Label Away", "Test_LLA"));
        match.setId(UUID.randomUUID());
        var late = leg(match, match.getMatchday(), "2035-01-10T21:00:00Z");
        var early = leg(match, new Matchday(phase, "Test label day 2", 2), "2035-01-10T20:00:00Z");
        var legs = List.of(late, early);
        match.getRaces().addAll(legs);

        // when / then
        assertThat(PickTargetService.label(season, early, legs, null)).as("pick label").endsWith("Race 1");
        assertThat(PickTargetService.label(season, late, legs, null)).as("pick label").endsWith("Race 2");
        assertThat(LineupTargetService.label(early, home)).as("lineup label").contains("Race 1/2");
        assertThat(LineupTargetService.label(late, home)).as("lineup label").contains("Race 2/2");
    }

    private static Team team(String name, String shortName) {
        var team = new Team(name, shortName);
        team.setId(UUID.randomUUID());
        return team;
    }

    private static Race leg(Match match, Matchday matchday, String start) {
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatch(match);
        race.setMatchday(matchday);
        race.setDateTime(Instant.parse(start));
        return race;
    }
}
