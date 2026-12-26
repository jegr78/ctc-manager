package org.ctc.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RaceNumberingTest {

    private final SeasonPhase phase = new SeasonPhase();
    private final Match match = new Match(new Matchday(phase, "MD 1", 1), new Team("Test Home", "T-H"), new Team("Test Away", "T-A"));

    @Test
    void givenOnlyRace_whenLabel_thenItHasNoNumber() {
        // given
        phase.setLegs(1);
        var race = race("2026-03-01T20:00:00Z");

        // when / then
        assertThat(RaceNumbering.label(race)).isNull();
    }

    @Test
    void givenSeveralPlannedRaces_whenLabel_thenTheFirstAlreadyHasItsNumber() {
        // given
        phase.setLegs(2);
        var second = race("2026-03-01T21:00:00Z");

        // when / then
        assertThat(RaceNumbering.label(second)).isEqualTo("Race 1");
        race("2026-03-01T20:00:00Z");
        assertThat(RaceNumbering.label(second)).as("numbers follow the start time").isEqualTo("Race 2");
    }

    @Test
    void givenBye_whenLabel_thenItsRaceHasNoNumber() {
        // given
        phase.setLegs(2);
        match.setBye(true);

        // when / then
        assertThat(RaceNumbering.label(race("2026-03-01T20:00:00Z"))).isNull();
    }

    @Test
    void givenPlayoffMatchup_whenLabel_thenItsRoundDecides() {
        // given
        var round = new PlayoffRound();
        var matchup = new PlayoffMatchup(round, 0);
        var race = new Race();
        race.setPlayoffMatchup(matchup);
        matchup.getRaces().add(race);

        // when / then
        round.setBestOfLegs(1);
        assertThat(RaceNumbering.label(race)).as("a final with one race").isNull();
        round.setBestOfLegs(2);
        assertThat(RaceNumbering.label(race)).isEqualTo("Race 1");
    }

    @Test
    void givenImportedPlayoffMatch_whenIsNumbered_thenTheRoundDecidesInsteadOfThePhase() {
        // given
        phase.setLegs(2);
        var round = new PlayoffRound();
        round.setBestOfLegs(1);
        var race = race("2026-03-01T20:00:00Z");
        race.setPlayoffMatchup(new PlayoffMatchup(round, 0));
        race.getPlayoffMatchup().getRaces().add(race);

        // when / then
        assertThat(RaceNumbering.labels(match.getRaces())).as("one race in the round, two in the phase").isEmpty();
        race("2026-03-01T21:00:00Z");
        assertThat(RaceNumbering.isNumbered(race)).as("a second race of the match without matchup").isTrue();
        match.getRaces().removeLast();
        round.setBestOfLegs(3);
        assertThat(RaceNumbering.labels(match.getRaces())).containsExactly(java.util.Map.entry(race.getId(), "Race 1"));
    }

    private Race race(String start) {
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(match.getMatchday());
        race.setMatch(match);
        race.setDateTime(Instant.parse(start));
        match.getRaces().add(race);
        return race;
    }
}
