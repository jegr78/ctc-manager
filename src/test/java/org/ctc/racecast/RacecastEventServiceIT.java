package org.ctc.racecast;

import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Race;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.racecast.api.EventInfo;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class RacecastEventServiceIT {

    @Autowired RacecastEventService events;
    @Autowired TestHelper helper;
    @Autowired RaceRepository races;
    @Autowired MatchRepository matches;
    @Autowired PlayoffMatchupRepository matchups;

    @Test
    void givenTwoLegMatch_whenLoadingEvent_thenListLegsInLegOrderKeyedByRaceId() {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcEvent");
        var firstLeg = fixture.race();
        firstLeg.setDateTime(Instant.parse("2026-12-03T21:00:00Z"));
        var secondLeg = helper.createRace(fixture.matchday(), fixture.match());
        secondLeg.setDateTime(Instant.parse("2026-12-03T20:00:00Z"));
        secondLeg.setHomeTeamOverride(fixture.awayTeam());
        secondLeg.setAwayTeamOverride(fixture.homeTeam());
        races.save(firstLeg);
        races.save(secondLeg);
        fixture.match().getRaces().add(firstLeg);
        fixture.match().getRaces().add(secondLeg);

        // when
        var event = events.event(RacecastReference.match(fixture.match().getId()).value()).orElseThrow();

        // then
        assertThat(event.v()).isEqualTo(1);
        assertThat(event.races()).extracting(EventInfo.EventRace::race)
                .as("legs follow the tie-break leg order: date and time first")
                .containsExactly(secondLeg.getId().toString(), firstLeg.getId().toString());
        assertThat(event.races()).extracting(EventInfo.EventRace::title)
                .containsExactly("Race 1: Test_RcEvent_AWY vs Test_RcEvent_HOM", "Race 2: Test_RcEvent_HOM vs Test_RcEvent_AWY");
        assertThat(event.title()).isEqualTo("Test_RcEvent MD1 · Test_RcEvent_HOM vs Test_RcEvent_AWY");
    }

    @Test
    void givenMatchWithOneRace_whenLoadingEvent_thenItsRaceHasNoNumber() {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcSingle");
        fixture.match().getRaces().add(fixture.race());

        // when
        var event = events.event(RacecastReference.match(fixture.match().getId()).value()).orElseThrow();

        // then
        assertThat(event.races()).extracting(EventInfo.EventRace::title).containsExactly("Test_RcSingle_HOM vs Test_RcSingle_AWY");
    }

    @Test
    void givenUnknownMalformedByeOrWalkoverReference_whenLoadingEvent_thenNoEvent() {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcNone");
        fixture.match().getRaces().add(fixture.race());
        var bye = helper.createMatch(fixture.matchday(), fixture.homeTeam(), fixture.awayTeam());
        bye.setBye(true);
        bye.getRaces().add(helper.createRace(fixture.matchday(), bye));
        var walkover = helper.createMatch(fixture.matchday(), fixture.awayTeam(), fixture.homeTeam());
        walkover.setWalkoverTeam(fixture.homeTeam());
        walkover.getRaces().add(helper.createRace(fixture.matchday(), walkover));
        var withoutLegs = helper.createMatch(fixture.matchday(), fixture.homeTeam(), fixture.awayTeam());
        matches.saveAll(java.util.List.of(bye, walkover, withoutLegs));

        // when / then
        assertThat(events.event(RacecastReference.match(UUID.randomUUID()).value())).as("unknown match").isEmpty();
        assertThat(events.event("not-a-reference")).as("malformed reference").isEmpty();
        assertThat(events.event(RacecastReference.match(bye.getId()).value())).as("a bye has no race to broadcast").isEmpty();
        assertThat(events.event(RacecastReference.match(walkover.getId()).value())).as("a walkover is a team-only result").isEmpty();
        assertThat(events.event(RacecastReference.match(withoutLegs.getId()).value())).as("racecast needs at least one race").isEmpty();
        assertThat(events.referenceForMatch(bye.getId())).as("the match page offers no reference for a bye").isEmpty();
        assertThat(events.referenceForMatch(fixture.match().getId()))
                .contains(RacecastReference.match(fixture.match().getId()).value());
    }

    @Test
    void givenPlayoffMatchupWithLeg_whenLoadingPlayoffReference_thenListItsLeg() {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcPlayoff");
        var playoff = helper.createPlayoffInPhase(fixture.season(), "Test_RcPlayoff Cup", 2);
        var matchup = playoff.getRounds().getFirst().getMatchups().getFirst();
        matchup.setTeam1(fixture.homeTeam());
        matchup.setTeam2(fixture.awayTeam());
        var leg = new Race();
        leg.setMatchday(fixture.matchday());
        leg.setPlayoffMatchup(matchup);
        leg = races.save(leg);
        matchup.getRaces().add(leg);
        matchups.save(matchup);

        // when
        var event = events.event(RacecastReference.playoff(matchup.getId()).value()).orElseThrow();

        // then
        assertThat(event.races()).extracting(EventInfo.EventRace::race).containsExactly(leg.getId().toString());
        assertThat(event.title()).as("a playoff event names its round").startsWith(matchup.getRound().getLabel() + " · ");
        assertThat(events.referenceForPlayoffMatchup(matchup.getId()))
                .contains(RacecastReference.playoff(matchup.getId()).value());
    }

    @Test
    void givenTheSecondTeamAtHomeInRace1_whenLoadingThePlayoff_thenItComesFirstInTheWholePairing() {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcHome");
        var playoff = helper.createPlayoffInPhase(fixture.season(), "Test_RcHome Cup", 2);
        var matchup = playoff.getRounds().getFirst().getMatchups().getFirst();
        matchup.setTeam1(fixture.homeTeam());
        matchup.setTeam2(fixture.awayTeam());
        for (int number = 0; number < 2; number++) {
            var race = new Race();
            race.setMatchday(fixture.matchday());
            race.setPlayoffMatchup(matchup);
            race.setDateTime(Instant.parse("2031-02-03T20:00:00Z").plusSeconds(3600L * number));
            race.seatPlayoffTeams(number == 0);
            matchup.getRaces().add(races.save(race));
        }
        matchups.save(matchup);
        var reference = RacecastReference.playoff(matchup.getId()).value();

        // when
        var pairing = events.pairing(reference).orElseThrow();
        var event = events.event(reference).orElseThrow();

        // then
        assertThat(List.of(pairing.first().id(), pairing.second().id())).containsExactly(fixture.awayTeam().getId(), fixture.homeTeam().getId());
        assertThat(event.title()).endsWith(fixture.awayTeam().getShortName() + " vs " + fixture.homeTeam().getShortName());
        assertThat(event.races()).extracting(EventInfo.EventRace::race).as("the race references stay in start order")
                .containsExactlyElementsOf(pairing.legs().stream().map(race -> race.getId().toString()).toList());
    }
}
