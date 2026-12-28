package org.ctc.domain.service;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MatchdayServiceTest {
    @Mock private IncidentLifecycleGuard incidentGuard;
    @Mock private RacePenaltyLifecycleGuard penaltyGuard;
    @org.mockito.Mock private org.ctc.domain.service.RaceDisqualificationLifecycleGuard disqualificationGuard;
    @Mock private PickLifecycleGuard pickGuard;

    @Mock private MatchdayRepository matchdayRepository;
    @Mock private SeasonRepository seasonRepository;
    @Mock private RaceLineupRepository raceLineupRepository;
    @Mock private SeasonPhaseService seasonPhaseService;
    @Mock private RaceRepository raceRepository;
    @Mock private ScoringService scoringService;
    @Mock private org.ctc.domain.repository.MatchRepository matchRepository;
    @Mock private jakarta.persistence.EntityManager entityManager;

    @Mock
    private MatchGroupService matchGroups;

    @InjectMocks
    private MatchdayService service;


    @org.junit.jupiter.api.BeforeEach void admitCurrentSeasonLock() {
        org.mockito.Mockito.lenient().when(seasonRepository.findByIdForUpdate(any())).thenAnswer(call -> seasonRepository.findById(call.getArgument(0)));
    }

    @Test
    void givenSeasonId_whenGetMatchdayList_thenReturnsFilteredMatchdays() {
        // given
        var seasonId = UUID.randomUUID();
        var season = new Season();
        season.setId(seasonId);
        var matchday = PhaseTestFixtures.matchdayInRegularPhase(season, "MD1", 1);
        var semifinal = new Matchday(new SeasonPhase(season, PhaseType.PLAYOFF, PhaseLayout.BRACKET, 1), "Semifinal 1", 101);
        var placement = new Matchday(new SeasonPhase(season, PhaseType.PLACEMENT, PhaseLayout.BRACKET, 2), "9th Place Match", 101);
        var roundRobin = new Matchday(new SeasonPhase(season, PhaseType.PLACEMENT, PhaseLayout.LEAGUE, 3), "Placement MD 1", 201);

        when(matchdayRepository.findBySeasonIdOrderBySortIndexAsc(seasonId)).thenReturn(List.of(matchday, semifinal, placement, roundRobin));
        when(seasonRepository.findAll()).thenReturn(List.of(season));

        // when
        var result = service.getMatchdayList(seasonId);

        // then
        assertThat(result.matchdays()).as("only races of a bracket are listed under Playoffs").containsExactly(matchday, roundRobin);
        assertThat(result.knockoutRaces()).isTrue();
        assertThat(result.selectedSeasonId()).isEqualTo(seasonId);
        assertThat(result.seasons()).containsExactly(season);
    }

    @Test
    void givenNoSeasonIdAndActiveSeason_whenGetMatchdayList_thenUsesActiveSeason() {
        // given
        var season = new Season();
        season.setId(UUID.randomUUID());
        season.setActive(true);
        var matchday = PhaseTestFixtures.matchdayInRegularPhase(season, "MD1", 1);

        when(seasonRepository.findByActiveTrue()).thenReturn(Optional.of(season));
        when(matchdayRepository.findBySeasonIdOrderBySortIndexAsc(season.getId())).thenReturn(List.of(matchday));
        when(seasonRepository.findAll()).thenReturn(List.of(season));

        // when
        var result = service.getMatchdayList(null);

        // then
        assertThat(result.matchdays()).containsExactly(matchday);
        assertThat(result.selectedSeasonId()).isEqualTo(season.getId());
    }

    @Test
    void givenNoSeasonIdAndNoActiveSeason_whenGetMatchdayList_thenReturnsAll() {
        // given
        var matchday = PhaseTestFixtures.matchdayInRegularPhase(new Season(), "MD1", 1);

        when(seasonRepository.findByActiveTrue()).thenReturn(Optional.empty());
        when(matchdayRepository.findAll()).thenReturn(List.of(matchday));
        when(seasonRepository.findAll()).thenReturn(List.of());

        // when
        var result = service.getMatchdayList(null);

        // then
        assertThat(result.matchdays()).containsExactly(matchday);
        assertThat(result.selectedSeasonId()).isNull();
        assertThat(result.knockoutRaces()).isFalse();
    }


    @Test
    void givenKnockoutRaces_whenRead_thenOnlyThoseWithResultsHaveAScore() {
        // given
        var matchdayId = UUID.randomUUID();
        var raced = knockoutRace(java.time.Instant.parse("2031-01-01T19:00:00Z"));
        raced.getResults().add(new RaceResult());
        var open = knockoutRace(null);
        when(raceRepository.findByMatchdayId(matchdayId)).thenReturn(List.of(open, new Race(), raced));
        when(scoringService.calculateRaceTotals(raced, raced.getHomeTeam().getId())).thenReturn(RacePenaltyHistory.totals(raced, raced.getHomeTeam().getId(), 64, 52));

        // when
        var races = service.knockoutRaces(matchdayId);

        // then
        assertThat(races).extracting(MatchdayService.KnockoutRace::race).as("scheduled first, a regular race is none").containsExactly(raced, open);
        assertThat(races.getFirst()).extracting("homeScore", "awayScore").containsExactly(64, 52);
        assertThat(races.getFirst().homeOutcome()).isEqualTo("score-win");
        assertThat(races.getLast().homeScore()).isNull();
    }

    @Test
    void givenWalkoverWithoutResults_whenRead_thenTheForfeitingTeamIsMarkedAndTheScoreShown() {
        // given
        var matchdayId = UUID.randomUUID();
        var race = knockoutRace(null);
        race.getPlayoffMatchup().setWalkoverTeam(race.getHomeTeam());
        when(raceRepository.findByMatchdayId(matchdayId)).thenReturn(List.of(race));
        when(scoringService.calculateRaceTotals(race, race.getHomeTeam().getId())).thenReturn(RacePenaltyHistory.totals(new Race(), null, 0, 81));

        // when
        var entry = service.knockoutRaces(matchdayId).getFirst();

        // then
        assertThat(entry.isHomeForfeit()).isTrue();
        assertThat(entry.isAwayForfeit()).isFalse();
        assertThat(entry.awayScore()).isEqualTo(81);
    }

    private static Race knockoutRace(java.time.Instant start) {
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setDateTime(start);
        race.setPlayoffMatchup(new PlayoffMatchup());
        var home = new Team("Test Home", "T-H");
        home.setId(UUID.randomUUID());
        race.setHomeTeamOverride(home);
        race.setAwayTeamOverride(new Team("Test Away", "T-A"));
        return race;
    }

    @Test
    void givenNewMatchday_whenSaveMatchday_thenCreatesMatchday() {
        // given
        var seasonId = UUID.randomUUID();
        var season = new Season();
        season.setId(seasonId);
        var regular = PhaseTestFixtures.regularPhase(season, null, null);
        when(seasonPhaseService.findRegularPhase(seasonId)).thenReturn(regular);

        when(seasonRepository.findById(seasonId)).thenReturn(Optional.of(season));
        when(matchdayRepository.save(any(Matchday.class))).thenAnswer(inv -> inv.getArgument(0));

        // when
        var result = service.saveMatchday("New MD", 1, seasonId, null, null);

        // then
        assertThat(result.getLabel()).isEqualTo("New MD");
        assertThat(result.getSortIndex()).isEqualTo(1);
        assertThat(result.getSeason()).isEqualTo(season);
        verify(matchdayRepository).save(any(Matchday.class));
    }

    @Test
    void givenExistingMatchday_whenSaveMatchday_thenUpdatesMatchday() {
        // given
        var seasonId = UUID.randomUUID();
        var matchdayId = UUID.randomUUID();
        var season = new Season();
        season.setId(seasonId);
        var regular = PhaseTestFixtures.regularPhase(season, null, null);
        var existing = new Matchday(regular, "Old", 1);
        existing.setId(matchdayId);

        when(seasonRepository.findById(seasonId)).thenReturn(Optional.of(season));
        when(matchdayRepository.findById(matchdayId)).thenReturn(Optional.of(existing));
        when(matchdayRepository.save(any(Matchday.class))).thenAnswer(inv -> inv.getArgument(0));

        // when
        var result = service.saveMatchday("Updated", 5, seasonId, matchdayId, null);

        // then
        assertThat(result.getLabel()).isEqualTo("Updated");
        assertThat(result.getSortIndex()).isEqualTo(5);
        assertThat(result.getPhase()).as("an edit keeps the phase").isSameAs(regular);
        verifyNoInteractions(seasonPhaseService);
    }


    @Test
    void givenExistingMatchday_whenDeleteMatchday_thenReturnsSeasonId() {
        // given
        var seasonId = UUID.randomUUID();
        var matchdayId = UUID.randomUUID();
        var season = new Season();
        season.setId(seasonId);
        var matchday = new Matchday();
        matchday.setId(matchdayId);
        // matchday.getSeason() derives from phase; wire a phase so deleteMatchday can read seasonId.
        matchday.setPhase(PhaseTestFixtures.regularPhase(season, null, null));

        when(seasonRepository.findByIdForUpdate(seasonId)).thenReturn(Optional.of(season));
        when(matchdayRepository.findById(matchdayId)).thenReturn(Optional.of(matchday));

        // when
        var result = service.deleteMatchday(matchdayId);

        // then
        assertThat(result).isEqualTo(seasonId);
        verify(matchdayRepository).delete(matchday);
    }


    @Test
    void givenSeasonWithMatchdays_whenGetMatchdaysBySeason_thenReturnsMatchdayDataList() {
        // given
        var seasonId = UUID.randomUUID();
        var md1 = new Matchday();
        md1.setId(UUID.randomUUID());
        md1.setLabel("Round 1");
        md1.setSortIndex(1);
        var md2 = new Matchday();
        md2.setId(UUID.randomUUID());
        md2.setLabel("Round 2");
        md2.setSortIndex(2);

        when(matchdayRepository.findBySeasonIdOrderBySortIndexAsc(seasonId)).thenReturn(List.of(md1, md2));

        // when
        var result = service.getMatchdaysBySeason(seasonId);

        // then
        assertThat(result).hasSize(2);
        assertThat(result.get(0)).isInstanceOf(MatchdayService.MatchdayData.class);
        assertThat(result.get(0).id()).isEqualTo(md1.getId());
        assertThat(result.get(0).label()).isEqualTo("Round 1");
        assertThat(result.get(0).sortIndex()).isEqualTo(1);
        assertThat(result.get(1).label()).isEqualTo("Round 2");
    }


    @Test
    void givenExistingMatchdays_whenCreateInline_thenCalculatesNextSortIndex() {
        // given
        var season = new Season();
        season.setId(UUID.randomUUID());
        season.setName("Test Season");
        var regular = PhaseTestFixtures.regularPhase(season, null, null);
        var existing = new Matchday(regular, "MD1", 3);

        when(seasonRepository.findById(season.getId())).thenReturn(Optional.of(season));
        when(seasonPhaseService.findRegularPhase(season.getId())).thenReturn(regular);
        when(matchdayRepository.findByPhaseIdOrderBySortIndexAsc(regular.getId())).thenReturn(List.of(existing));
        when(matchdayRepository.save(any(Matchday.class))).thenAnswer(inv -> {
            Matchday md = inv.getArgument(0);
            md.setId(UUID.randomUUID());
            return md;
        });

        // when
        var result = service.createInline(season.getId(), "MD2");

        // then
        assertThat(result.label()).isEqualTo("MD2");
        assertThat(result.sortIndex()).isEqualTo(4);
    }

    @Test
    void givenMissingSeason_whenCreateInline_thenThrowsEntityNotFoundException() {
        // given
        var seasonId = UUID.randomUUID();
        when(seasonRepository.findById(seasonId)).thenReturn(Optional.empty());

        // when / then
        assertThatThrownBy(() -> service.createInline(seasonId, "Test"))
                .isInstanceOf(EntityNotFoundException.class)
                .hasMessageContaining("Season");
    }

    @Test
    void givenDuplicateLabel_whenCreateInline_thenThrowsBusinessRuleException() {
        // given
        var season = new Season();
        season.setId(UUID.randomUUID());
        season.setName("Test Season");
        var regular = PhaseTestFixtures.regularPhase(season, null, null);
        var existing = new Matchday(regular, "Existing", 1);

        when(seasonRepository.findById(season.getId())).thenReturn(Optional.of(season));
        when(seasonPhaseService.findRegularPhase(season.getId())).thenReturn(regular);
        when(matchdayRepository.findByPhaseIdOrderBySortIndexAsc(regular.getId())).thenReturn(List.of(existing));

        // when / then
        assertThatThrownBy(() -> service.createInline(season.getId(), "Existing"))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("already exists");
    }

    /**
     * REGULAR matchday creation must not be poisoned by PLAYOFF
     * matchdays. The pre-fix bug used {@code findBySeasonIdOrderBySortIndexAsc}, which
     * returns matchdays from BOTH the REGULAR and PLAYOFF phases. Playoff matchdays carry
     * sortIndex >= 100 (see {@code PlayoffService.addRaceToMatchup}), so the next REGULAR
     * matchday inherited the playoff's high sortIndex (e.g., 101) instead of the expected
     * {@code lastRegularSortIndex + 1}.
     */
    @Test
    void givenSeasonWithPlayoffMatchdays_whenCreateInline_thenSortIndexScopedToRegularPhase() {
        // given — REGULAR phase has matchdays with sortIndex 1..3; a PLAYOFF phase exists with
        // matchdays at sortIndex 100+. The mock simulates the phase-scoped finder; the fix MUST
        // call findByPhaseIdOrderBySortIndexAsc(regular) and ignore the playoff matchdays.
        var season = new Season();
        season.setId(UUID.randomUUID());
        season.setName("Test Season");
        var regular = PhaseTestFixtures.regularPhase(season, null, null);
        var existingRegular = new Matchday(regular, "Round 3", 3);

        when(seasonRepository.findById(season.getId())).thenReturn(Optional.of(season));
        when(seasonPhaseService.findRegularPhase(season.getId())).thenReturn(regular);
        when(matchdayRepository.findByPhaseIdOrderBySortIndexAsc(regular.getId()))
                .thenReturn(List.of(existingRegular));
        when(matchdayRepository.save(any(Matchday.class))).thenAnswer(inv -> {
            Matchday md = inv.getArgument(0);
            md.setId(UUID.randomUUID());
            return md;
        });

        // when
        var result = service.createInline(season.getId(), "Round 4");

        // then — sortIndex must be 4 (lastRegular + 1), NOT 101 (max across phases + 1)
        assertThat(result.sortIndex()).isEqualTo(4);
    }

    /**
     * a duplicate-label check must be scoped to the REGULAR phase.
     * Pre-fix, label "Round 1" in REGULAR was rejected when "Round 1" already existed in
     * PLAYOFF — a cross-phase false positive.
     */
    @Test
    void givenPlayoffMatchdayWithSameLabel_whenCreateInlineForRegular_thenAllowsCreation() {
        // given — REGULAR phase is empty; PLAYOFF "Round 1" exists but is NOT in scope of
        // findByPhaseIdOrderBySortIndexAsc(regular). The fix must accept "Round 1".
        var season = new Season();
        season.setId(UUID.randomUUID());
        season.setName("Test Season");
        var regular = PhaseTestFixtures.regularPhase(season, null, null);

        when(seasonRepository.findById(season.getId())).thenReturn(Optional.of(season));
        when(seasonPhaseService.findRegularPhase(season.getId())).thenReturn(regular);
        when(matchdayRepository.findByPhaseIdOrderBySortIndexAsc(regular.getId())).thenReturn(List.of());
        when(matchdayRepository.save(any(Matchday.class))).thenAnswer(inv -> {
            Matchday md = inv.getArgument(0);
            md.setId(UUID.randomUUID());
            return md;
        });

        // when
        var result = service.createInline(season.getId(), "Round 1");

        // then — duplicate check must NOT cross phase boundaries
        assertThat(result.label()).isEqualTo("Round 1");
        assertThat(result.sortIndex()).isEqualTo(1);
    }


    @Nested
    class GetMatchdayDetailGraphicStatus {

        @Test
        void givenMatchdayWithNonByeMatchesAndSchedule_whenGetMatchdayDetail_thenHasMatchesTrueAndHasScheduleTrue() {
            // given
            var matchdayId = UUID.randomUUID();
            var matchday = new Matchday(PhaseTestFixtures.regularPhase(new Season("Test_Detail", 2026, 1), null, null), "MD", 1);
            matchday.setId(matchdayId);

            var homeTeam = new Team("Home", "HOM");
            homeTeam.setId(UUID.randomUUID());
            var awayTeam = new Team("Away", "AWY");
            awayTeam.setId(UUID.randomUUID());

            var match = new Match(matchday, homeTeam, awayTeam);
            match.setId(UUID.randomUUID());
            match.setBye(false);

            var race = new Race();
            race.setId(UUID.randomUUID());
            race.setMatchday(matchday);
            race.setMatch(match);
            race.setDateTime(Instant.now());
            match.getRaces().add(race);
            matchday.getMatches().add(match);

            when(matchdayRepository.findById(matchdayId)).thenReturn(Optional.of(matchday));
            when(raceLineupRepository.findByRaceMatchdayId(matchdayId)).thenReturn(List.of());

            // when
            var data = service.getMatchdayDetail(matchdayId);

            // then
            assertThat(data.hasMatches()).isTrue();
            assertThat(data.hasSchedule()).isTrue();
        }

        @Test
        void givenOneRaceWithoutALineup_whenGetMatchdayDetail_thenTheMatchNamesIt() {
            // given
            var matchday = new Matchday(PhaseTestFixtures.regularPhase(new Season("Test_Lineups", 2026, 1), null, null), "MD", 1);
            matchday.setId(UUID.randomUUID());
            var home = team("Home", "HOM");
            var away = team("Away", "AWY");
            var sub = team("Away B", "AWY B");
            sub.setParentTeam(away);
            var played = match(matchday, home, away, 2);
            var walkover = match(matchday, home, away, 1);
            walkover.setWalkoverTeam(away);
            var open = match(matchday, home, null, 1);
            var withoutRace = match(matchday, home, away, 0);
            var first = played.getRaces().getFirst();
            var second = played.getRaces().getLast();
            when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));
            when(raceLineupRepository.findByRaceMatchdayId(matchday.getId())).thenReturn(List.of(
                    new RaceLineup(first, new Driver(), home), new RaceLineup(first, new Driver(), sub),
                    new RaceLineup(second, new Driver(), home)));

            // when
            var status = service.getMatchdayDetail(matchday.getId()).lineupStatus();

            // then
            assertThat(status.get(played.getId())).as("only one team is entered in the second race")
                    .isEqualTo(new MatchdayService.LineupStatus(1, 2, second.getId()));
            assertThat(status).as("matches that need no lineup").doesNotContainKeys(walkover.getId(), open.getId(), withoutRace.getId());
        }

        @Test
        void givenParentAgainstItsOwnSubTeam_whenGetMatchdayDetail_thenOneLineupCountsForOneSideOnly() {
            // given
            var matchday = new Matchday(PhaseTestFixtures.regularPhase(new Season("Test_Lineups_Sub", 2026, 1), null, null), "MD", 1);
            matchday.setId(UUID.randomUUID());
            var parent = team("Parent", "PAR");
            var sub = team("Parent B", "PAR B");
            sub.setParentTeam(parent);
            var match = match(matchday, parent, sub, 1);
            var race = match.getRaces().getFirst();
            when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));
            when(raceLineupRepository.findByRaceMatchdayId(matchday.getId())).thenReturn(
                    List.of(new RaceLineup(race, new Driver(), sub)),
                    List.of(new RaceLineup(race, new Driver(), sub), new RaceLineup(race, new Driver(), parent)));

            // when
            var onlySub = service.getMatchdayDetail(matchday.getId()).lineupStatus().get(match.getId());
            var both = service.getMatchdayDetail(matchday.getId()).lineupStatus().get(match.getId());

            // then
            assertThat(onlySub.isComplete()).as("the parent has no lineup").isFalse();
            assertThat(both.isComplete()).as("both are entered").isTrue();
        }

        @Test
        void givenQuickScore_whenGetMatchdayDetail_thenOnlyDriverResultsAskForALineup() {
            // given
            var matchday = new Matchday(PhaseTestFixtures.regularPhase(new Season("Test_Lineups_Quick", 2026, 1), null, null), "MD", 1);
            matchday.setId(UUID.randomUUID());
            var quick = match(matchday, team("Home", "HOM"), team("Away", "AWY"), 1);
            var driven = match(matchday, team("Home 2", "HO2"), team("Away 2", "AW2"), 1);
            for (var match : List.of(quick, driven)) {
                match.setHomeScore(80);
                match.setAwayScore(70);
            }
            driven.getRaces().getFirst().getResults().add(new RaceResult());
            when(matchdayRepository.findById(matchday.getId())).thenReturn(Optional.of(matchday));
            when(raceLineupRepository.findByRaceMatchdayId(matchday.getId())).thenReturn(List.of());

            // when
            var status = service.getMatchdayDetail(matchday.getId()).lineupStatus();

            // then
            assertThat(status).containsOnlyKeys(driven.getId());
        }

        private Team team(String name, String shortName) {
            var team = new Team(name, shortName);
            team.setId(UUID.randomUUID());
            return team;
        }

        private Match match(Matchday matchday, Team home, Team away, int races) {
            var match = new Match(matchday, home, away);
            match.setId(UUID.randomUUID());
            for (int i = 0; i < races; i++) {
                var race = new Race();
                race.setId(new UUID(0, i + 1));
                race.setMatchday(matchday);
                race.setMatch(match);
                match.getRaces().add(race);
            }
            matchday.getMatches().add(match);
            return match;
        }

        @Test
        void givenMatchdayWithAllByeMatches_whenGetMatchdayDetail_thenHasMatchesFalse() {
            // given
            var matchdayId = UUID.randomUUID();
            var matchday = new Matchday(PhaseTestFixtures.regularPhase(new Season("Test_Detail", 2026, 1), null, null), "MD", 1);
            matchday.setId(matchdayId);

            var homeTeam = new Team("Home", "HOM");
            homeTeam.setId(UUID.randomUUID());

            var match = new Match(matchday, homeTeam, null);
            match.setId(UUID.randomUUID());
            match.setBye(true);
            matchday.getMatches().add(match);

            when(matchdayRepository.findById(matchdayId)).thenReturn(Optional.of(matchday));
            when(raceLineupRepository.findByRaceMatchdayId(matchdayId)).thenReturn(List.of());

            // when
            var data = service.getMatchdayDetail(matchdayId);

            // then
            assertThat(data.hasMatches()).isFalse();
        }

        @Test
        void givenMatchdayWithPartialSchedule_whenGetMatchdayDetail_thenScheduleMissingCountCorrect() {
            // given
            var matchdayId = UUID.randomUUID();
            var matchday = new Matchday(PhaseTestFixtures.regularPhase(new Season("Test_Detail", 2026, 1), null, null), "MD", 1);
            matchday.setId(matchdayId);

            var homeTeam = new Team("Home", "HOM");
            homeTeam.setId(UUID.randomUUID());
            var awayTeam = new Team("Away", "AWY");
            awayTeam.setId(UUID.randomUUID());

            // Match 1: has schedule
            var match1 = new Match(matchday, homeTeam, awayTeam);
            match1.setId(UUID.randomUUID());
            match1.setBye(false);
            var race1 = new Race();
            race1.setId(UUID.randomUUID());
            race1.setMatchday(matchday);
            race1.setMatch(match1);
            race1.setDateTime(Instant.now());
            match1.getRaces().add(race1);

            // Match 2: no schedule
            var match2 = new Match(matchday, homeTeam, awayTeam);
            match2.setId(UUID.randomUUID());
            match2.setBye(false);
            var race2 = new Race();
            race2.setId(UUID.randomUUID());
            race2.setMatchday(matchday);
            race2.setMatch(match2);
            // no dateTime set
            match2.getRaces().add(race2);

            // Match 3: no schedule
            var match3 = new Match(matchday, homeTeam, awayTeam);
            match3.setId(UUID.randomUUID());
            match3.setBye(false);
            var race3 = new Race();
            race3.setId(UUID.randomUUID());
            race3.setMatchday(matchday);
            race3.setMatch(match3);
            // no dateTime set
            match3.getRaces().add(race3);

            matchday.getMatches().add(match1);
            matchday.getMatches().add(match2);
            matchday.getMatches().add(match3);

            when(matchdayRepository.findById(matchdayId)).thenReturn(Optional.of(matchday));
            when(raceLineupRepository.findByRaceMatchdayId(matchdayId)).thenReturn(List.of());

            // when
            var data = service.getMatchdayDetail(matchdayId);

            // then
            assertThat(data.scheduleMissingCount()).isEqualTo(2);
        }

        @Test
        void givenMatchdayWithResults_whenGetMatchdayDetail_thenHasResultsTrue() {
            // given
            var matchdayId = UUID.randomUUID();
            var matchday = new Matchday(PhaseTestFixtures.regularPhase(new Season("Test_Detail", 2026, 1), null, null), "MD", 1);
            matchday.setId(matchdayId);

            var homeTeam = new Team("Home", "HOM");
            homeTeam.setId(UUID.randomUUID());
            var awayTeam = new Team("Away", "AWY");
            awayTeam.setId(UUID.randomUUID());

            var match = new Match(matchday, homeTeam, awayTeam);
            match.setId(UUID.randomUUID());
            match.setBye(false);
            match.setHomeScore(3);
            match.setAwayScore(1);
            matchday.getMatches().add(match);

            when(matchdayRepository.findById(matchdayId)).thenReturn(Optional.of(matchday));
            when(raceLineupRepository.findByRaceMatchdayId(matchdayId)).thenReturn(List.of());

            // when
            var data = service.getMatchdayDetail(matchdayId);

            // then
            assertThat(data.hasResults()).isTrue();
        }
    }


    @Test
    void givenRegularAndPlayoffMatchdays_whenFindByPhaseId_thenSegmentedCorrectly() {
        // given
        var phaseId = UUID.randomUUID();
        var md1 = new Matchday();
        md1.setId(UUID.randomUUID());
        md1.setLabel("MD-1");
        var md2 = new Matchday();
        md2.setId(UUID.randomUUID());
        md2.setLabel("MD-2");
        when(matchdayRepository.findByPhaseIdOrderBySortIndexAsc(phaseId))
                .thenReturn(List.of(md1, md2));

        // when
        var result = service.findByPhaseId(phaseId);

        // then
        assertThat(result).containsExactly(md1, md2);
        verify(matchdayRepository).findByPhaseIdOrderBySortIndexAsc(phaseId);
    }

    @Test
    void givenSharedMatchdays_whenFindByPhaseIdAndGroupId_thenOnlyThoseWithAMatchOfTheGroup() {
        // given
        var phase = PhaseTestFixtures.regularPhase(new Season("Test_Shared", 2023, 1), null, null);
        phase.setId(UUID.randomUUID());
        var group = new org.ctc.domain.model.SeasonPhaseGroup(phase, "Group 1", 0);
        group.setId(UUID.randomUUID());
        var team = new Team("Test Home", "T-HOM");
        team.setId(UUID.randomUUID());
        var place = new org.ctc.domain.model.PhaseTeam(phase, team);
        place.setGroup(group);
        var played = new Matchday(phase, "MD 1", 1);
        played.getMatches().add(new Match(played, team, null));
        var otherGroup = new Matchday(phase, "MD 2", 2);
        when(matchdayRepository.findByPhaseIdOrderBySortIndexAsc(phase.getId())).thenReturn(List.of(played, otherGroup));
        when(matchGroups.of(phase)).thenReturn(PhaseGroups.of(phase, List.of(place)));

        // when
        var result = service.findByPhaseIdAndGroupId(phase.getId(), group.getId());

        // then
        assertThat(result).containsExactly(played);
    }

}
