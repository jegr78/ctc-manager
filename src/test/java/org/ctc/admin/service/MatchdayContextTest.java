package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.PlayoffRound;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.service.PhaseTestFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MatchdayContextTest {

    private final Matchday matchday = PhaseTestFixtures.matchdayInRegularPhase(new Season("Test", 2026, 1), "MD 1", 1);
    private final Match match = new Match(matchday, new Team("Home", "HOM"), new Team("Away", "AWY"));

    @Test
    void givenTwoLegsInAGroup_whenMatchdayContext_thenGroupAndLegFollowTheMatchday() {
        // given
        var second = leg(Instant.parse("2026-03-01T21:00:00Z"));
        var first = leg(Instant.parse("2026-03-01T20:00:00Z"));

        // when / then
        assertThat(AbstractGraphicService.matchdayContext(first, "Group 1")).isEqualTo("MD 1 · Group 1 · Race 1");
        assertThat(AbstractGraphicService.matchdayContext(second, null)).isEqualTo("MD 1 · Race 2");
    }

    @Test
    void givenSingleLeg_whenMatchdayContext_thenTheLegIsNamedOnlyInAPhaseWithSeveral() {
        // given
        var race = leg(null);

        // when / then
        assertThat(AbstractGraphicService.matchdayContext(race, null)).isEqualTo("MD 1");
        matchday.getPhase().setLegs(2);
        assertThat(AbstractGraphicService.matchdayContext(race, null)).as("the other leg is not entered yet").isEqualTo("MD 1 · Race 1");
    }

    @ParameterizedTest
    @CsvSource({"Places 9-12 - Match 2, 1, Places 9-12 - Match 2", "Places 5-8 - Match 1 - Race 1, 2, Places 5-8 - Match 1 · Race 1",
            "Final - Race 1, 2, Final · Race 1", "Final- Race 1, 2, Final · Race 1", "Final - Race 1, 1, Final", "Final, 1, Final", "Final, 2, Final · Race 1"})
    void givenPlayoffLeg_whenMatchdayContext_thenTheNumberDependsOnTheRacesOfTheRound(String label, int races, String expected) {
        // given
        var race = playoffLeg(label, races);

        // when / then
        assertThat(AbstractGraphicService.matchdayContext(race, null)).isEqualTo(expected);
    }

    @Test
    void givenPlayoffLegsOnOneNamedMatchday_whenMatchdayContext_thenEachIsNumbered() {
        // given
        var matchup = new PlayoffMatchup();
        matchup.setRound(new PlayoffRound());
        var first = leg(Instant.parse("2026-03-01T20:00:00Z"));
        var second = leg(Instant.parse("2026-03-01T21:00:00Z"));
        for (var race : List.of(second, first)) {
            race.setMatchday(new Matchday(matchday.getPhase(), "Playoffs", 1));
            race.setPlayoffMatchup(matchup);
            matchup.getRaces().add(race);
        }

        // when / then
        assertThat(AbstractGraphicService.matchdayContext(first, null)).isEqualTo("Playoffs · Race 1");
        assertThat(AbstractGraphicService.matchdayContext(second, null)).isEqualTo("Playoffs · Race 2");
    }

    @Test
    void givenRacesWithAndWithoutNumber_whenRaceHeader_thenMatchdayAndNumberAreSeparate() {
        // given
        var only = leg(Instant.parse("2026-03-01T20:00:00Z"));
        var playoff = playoffLeg("Semifinal 2 - Race 1", 2);

        // when / then
        assertThat(AbstractGraphicService.raceHeader(only, "Group 1")).isEqualTo(new AbstractGraphicService.RaceHeader("MD 1 · Group 1", null));
        assertThat(AbstractGraphicService.raceHeader(playoff, null)).isEqualTo(new AbstractGraphicService.RaceHeader("Semifinal 2", "Race 1"));
        leg(Instant.parse("2026-03-01T21:00:00Z"));
        assertThat(AbstractGraphicService.raceHeader(only, null).race()).isEqualTo("Race 1");
    }

    @Test
    void givenTableOrBracket_whenPosition_thenOnlyASeedIsWrittenWithANumberSign() {
        // given
        var standings = org.mockito.Mockito.mock(org.ctc.domain.service.StandingsService.class);
        var seeds = org.mockito.Mockito.mock(org.ctc.domain.service.BracketSeeds.class);
        var regular = leg(null);
        var bracket = playoffLeg("Final", 1);
        var phase = PhaseTestFixtures.playoffPhase(new Season("Test", 2026, 1), "Test Playoffs", null, null);
        bracket.setMatchday(new Matchday(phase, "Final", 1));
        org.mockito.Mockito.when(standings.positionBefore(regular, match.getHomeTeam())).thenReturn(9);
        org.mockito.Mockito.when(seeds.seedOf(bracket.getMatchday(), match.getHomeTeam())).thenReturn(java.util.Optional.of(13));

        // when / then
        assertThat(AbstractGraphicService.position(regular, match.getHomeTeam(), standings, seeds).label()).isEqualTo("P9");
        assertThat(AbstractGraphicService.position(regular, match.getAwayTeam(), standings, seeds).label()).as("no table yet").isEmpty();
        assertThat(AbstractGraphicService.position(bracket, match.getHomeTeam(), standings, seeds)).isEqualTo(new AbstractGraphicService.Position(13, "#13"));
        assertThat(AbstractGraphicService.position(bracket, match.getAwayTeam(), standings, seeds)).as("no stored seed").isEqualTo(new AbstractGraphicService.Position(0, ""));
    }

    @Test
    void givenLabelThatNamesTheGroup_whenMatchdayContext_thenTheGroupIsNotRepeated() {
        // given
        matchday.setLabel("Group 1 Round 1");

        // when / then
        assertThat(AbstractGraphicService.matchdayContext(match, "Group 1")).isEqualTo("Group 1 Round 1");
    }

    @Test
    void givenMatch_whenMatchdayContext_thenOnlyTheGroupFollows() {
        // when / then
        assertThat(AbstractGraphicService.matchdayContext(match, "Group 1")).isEqualTo("MD 1 · Group 1");
        assertThat(AbstractGraphicService.matchdayContext(match, null)).isEqualTo("MD 1");
    }

    private Race playoffLeg(String label, int races) {
        var round = new PlayoffRound();
        round.setBestOfLegs(races);
        var race = new Race();
        race.setMatchday(new Matchday(matchday.getPhase(), label, 1));
        race.setPlayoffMatchup(new PlayoffMatchup(round, 0));
        race.getPlayoffMatchup().getRaces().add(race);
        return race;
    }

    private Race leg(Instant start) {
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setMatchday(matchday);
        race.setMatch(match);
        race.setDateTime(start);
        match.getRaces().add(race);
        return race;
    }
}
