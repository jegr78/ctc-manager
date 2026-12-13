package org.ctc.racecast;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.ctc.TestHelper;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Race;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.racecast.api.EventList;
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
class RacecastEventListServiceIT {

    private static final Instant NOW = Instant.parse("2031-06-01T12:00:00Z");

    @Autowired RacecastEventService events;
    @Autowired TestHelper helper;
    @Autowired RaceRepository races;
    @Autowired MatchRepository matches;
    @Autowired PlayoffMatchupRepository matchups;

    @Test
    void givenPairingsAroundTheWindow_whenListing_thenListThoseWhoseFirstLegStartsInsideSortedByStart() {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcList");
        var later = withLegs(fixture, NOW.plus(Duration.ofDays(3)), NOW.plus(Duration.ofDays(4)));
        var earlier = withLegs(fixture, NOW.minus(Duration.ofHours(23)));
        var atWindowStart = withLegs(fixture, NOW.minus(Duration.ofHours(24)));
        var atWindowEnd = withLegs(fixture, NOW.plus(Duration.ofDays(14)));
        var tooOld = withLegs(fixture, NOW.minus(Duration.ofHours(25)), NOW.plus(Duration.ofHours(1)));
        var tooFar = withLegs(fixture, NOW.plus(Duration.ofDays(14)).plusSeconds(1));
        var withoutStart = withLegs(fixture, (Instant) null);
        var bye = withLegs(fixture, NOW.plus(Duration.ofHours(2)));
        bye.setBye(true);
        var walkover = withLegs(fixture, NOW.plus(Duration.ofHours(2)));
        walkover.setWalkoverTeam(fixture.homeTeam());
        matches.saveAll(List.of(bye, walkover));

        // when
        var list = events.events(NOW);

        // then
        assertThat(list.v()).isEqualTo(1);
        assertThat(list.events()).extracting(EventList.Event::ref)
                .as("first leg from 24 hours ago to 14 days ahead, by start; no leg in a window, bye, walkover or start-less pairing")
                .containsExactly(ref(atWindowStart), ref(earlier), ref(later), ref(atWindowEnd));
        assertThat(list.events()).extracting(EventList.Event::startsAt)
                .containsExactly("2031-05-31T12:00:00Z", "2031-05-31T13:00:00Z", "2031-06-04T12:00:00Z", "2031-06-15T12:00:00Z");
        assertThat(list.events().getFirst().title())
                .as("the title GET /v1/event answers")
                .isEqualTo(events.event(ref(atWindowStart)).orElseThrow().title());
        assertThat(List.of(ref(tooOld), ref(tooFar), ref(withoutStart), ref(bye), ref(walkover)))
                .doesNotContainAnyElementsOf(list.events().stream().map(EventList.Event::ref).toList());
    }

    @Test
    void givenPlayoffMatchupWithLegInWindow_whenListing_thenListItsPlayoffReference() {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcListPo");
        var playoff = helper.createPlayoffInPhase(fixture.season(), "Test_RcListPo Cup", 2);
        var matchup = playoff.getRounds().getFirst().getMatchups().getFirst();
        matchup.setTeam1(fixture.homeTeam());
        matchup.setTeam2(fixture.awayTeam());
        var leg = new Race();
        leg.setMatchday(fixture.matchday());
        leg.setPlayoffMatchup(matchup);
        leg.setDateTime(NOW.plus(Duration.ofDays(1)));
        leg = races.save(leg);
        matchup.getRaces().add(leg);
        matchups.save(matchup);

        // when
        var list = events.events(NOW);

        // then
        assertThat(list.events()).extracting(EventList.Event::ref)
                .containsExactly(RacecastReference.playoff(matchup.getId()).value());
        assertThat(list.events().getFirst().title()).startsWith(matchup.getRound().getLabel() + " · ");
    }

    @Test
    void givenImportedPlayoffLegThatAlsoCarriesAMatch_whenListing_thenListThePairingOnceAsPlayoff() {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcListCsv");
        var playoff = helper.createPlayoffInPhase(fixture.season(), "Test_RcListCsv Cup", 2);
        var matchup = playoff.getRounds().getFirst().getMatchups().getFirst();
        matchup.setTeam1(fixture.homeTeam());
        matchup.setTeam2(fixture.awayTeam());
        var leg = fixture.race();
        leg.setPlayoffMatchup(matchup);
        leg.setDateTime(NOW.plus(Duration.ofDays(1)));
        leg = races.save(leg);
        matchup.getRaces().add(leg);
        fixture.match().getRaces().add(leg);
        matchups.save(matchup);

        // when
        var list = events.events(NOW);

        // then
        assertThat(list.events()).extracting(EventList.Event::ref)
                .as("a CSV playoff import also creates a Match; the leg belongs to its playoff matchup")
                .containsExactly(RacecastReference.playoff(matchup.getId()).value());
    }

    @Test
    void givenMoreThanFiftyPairingsInWindow_whenListing_thenKeepTheFiftyEarliest() {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcListMax");
        var created = new ArrayList<Match>();
        for (int i = 0; i < 52; i++) {
            created.add(withLegs(fixture, NOW.plus(Duration.ofHours(51 - i))));
        }

        // when
        var list = events.events(NOW);

        // then
        assertThat(list.events()).as("the contract allows at most 50 entries").hasSize(50);
        assertThat(list.events()).extracting(EventList.Event::ref)
                .as("the two latest starts fall off")
                .doesNotContain(ref(created.get(0)), ref(created.get(1)))
                .startsWith(ref(created.get(51)));
    }

    private Match withLegs(TestHelper.SeasonFixture fixture, Instant... starts) {
        var match = helper.createMatch(fixture.matchday(), fixture.homeTeam(), fixture.awayTeam());
        for (var start : starts) {
            var leg = helper.createRace(fixture.matchday(), match);
            leg.setDateTime(start);
            match.getRaces().add(races.save(leg));
        }
        return match;
    }

    private static String ref(Match match) {
        return RacecastReference.match(match.getId()).value();
    }
}
