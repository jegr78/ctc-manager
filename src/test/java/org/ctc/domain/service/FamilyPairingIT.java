package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.ctc.TestHelper;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/** A match, race or matchup never names a team and its own parent, not even in a season that holds places of both. */
@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class FamilyPairingIT {

    private static final String REASON = " cannot play against each other, because TS%s is a sub-team of TP%s.";

    @Autowired private MatchService matchService;
    @Autowired private RaceService raceService;
    @Autowired private PlayoffService playoffService;
    @Autowired private PlayoffSeedingService seeding;
    @Autowired private SeasonManagementService seasonService;
    @Autowired private MatchRepository matches;
    @Autowired private PlayoffMatchupRepository matchups;
    @Autowired private TestHelper helper;

    private final String id = UUID.randomUUID().toString().substring(0, 5);
    private Season season;
    private Matchday matchday;
    private Team parent;
    private Team sub;
    private Team rival;
    private Team other;

    @BeforeEach
    void createSeason() {
        season = helper.createSeason("Test_Family_" + id);
        parent = helper.createTeam("Test Family Parent " + id, "TP" + id);
        sub = helper.createSubTeam("Test Family Sub " + id, "TS" + id, parent);
        rival = helper.createTeam("Test Family Rival " + id, "TR" + id);
        other = helper.createTeam("Test Family Other " + id, "TO" + id);
        List.of(sub, rival, other).forEach(team -> seasonService.addTeamToSeason(season.getId(), team.getId()));
        matchday = helper.createMatchday(season, "MD 1", 1);
    }

    @Test
    void givenParentAndSubTeam_whenCreatingAMatch_thenItIsRefusedOnBothSides() {
        refused(() -> matchService.createMatch(matchday.getId(), parent.getId(), sub.getId(), false));
        refused(() -> matchService.createMatch(matchday.getId(), sub.getId(), parent.getId(), false));
        assertThat(matchService.createMatch(matchday.getId(), sub.getId(), rival.getId(), false).getId()).isNotNull();
    }

    @Test
    void givenSisterTeams_whenCreatingAMatch_thenItIsAllowed() {
        // given
        var sister = helper.createSubTeam("Test Family Sister " + id, "TX" + id, parent);
        seasonService.addTeamToSeason(season.getId(), sister.getId());

        // when / then
        assertThat(matchService.createMatch(matchday.getId(), sub.getId(), sister.getId(), false).getId()).isNotNull();
    }

    @Test
    void givenSubTeamThatReplacedItsMainTeam_whenCreatingAMatchAgainstItsSister_thenItIsAllowed() {
        // given
        var main = helper.createTeam("Test Family Main " + id, "TM" + id);
        var successor = helper.createSubTeam("Test Family Red " + id, "TA" + id, main);
        var sister = helper.createSubTeam("Test Family Blue " + id, "TB" + id, main);
        seasonService.addTeamToSeason(season.getId(), main.getId());
        seasonService.replaceTeam(season.getId(), main.getId(), successor.getId(), null);
        seasonService.addTeamToSeason(season.getId(), sister.getId());

        // when / then
        assertThat(matchService.createMatch(matchday.getId(), successor.getId(), sister.getId(), false).getId()).isNotNull();
    }

    @Test
    void givenTeamThatTheSubTeamReplaced_whenCreatingAMatchAgainstTheParent_thenItIsRefused() {
        // given
        var late = helper.createSubTeam("Test Family Late " + id, "TL" + id, parent);
        seasonService.replaceTeam(season.getId(), rival.getId(), late.getId(), null);

        // when / then
        assertThatThrownBy(() -> matchService.createMatch(matchday.getId(), rival.getId(), parent.getId(), false))
                .hasMessage("TR" + id + " and TP" + id + " cannot play against each other, because TL" + id + " is a sub-team of TP" + id + ".");
    }

    @Test
    void givenRaceForm_whenChoosingParentAndSubTeam_thenNothingIsSaved() {
        // given
        var race = helper.createRace(matchday, match(sub, rival));

        // when
        var created = saveRace(null, parent, sub);
        var changed = saveRace(race.getId(), sub, parent);

        // then
        assertThat(created.success()).isFalse();
        assertThat(created.message()).isEqualTo("TP" + id + " and TS" + id + REASON.formatted(id, id));
        assertThat(changed.success()).isFalse();
        assertThat(changed.message()).isEqualTo("TS" + id + " and TP" + id + REASON.formatted(id, id));
        assertThat(race.getAwayTeam().getId()).isEqualTo(rival.getId());
    }

    @Test
    void givenBracket_whenSeedingParentAgainstSubTeam_thenItIsRefused() {
        // given
        var playoff = helper.createPlayoffInPhase(season, "Test Playoff " + id, 2);
        var last = matchups.findByRoundPlayoffId(playoff.getId()).getFirst();
        seeding.seedTeam(last.getId(), parent.getId(), 1);

        // when / then
        refused(() -> seeding.seedTeam(last.getId(), sub.getId(), 2));
        refused(() -> seeding.saveSeed(playoff.getId(), List.of(new PlayoffSeedingService.SeedEntry(last.getId(), 1, sub.getId(), 1),
                new PlayoffSeedingService.SeedEntry(last.getId(), 2, parent.getId(), 2))));
        assertThat(last.getTeam2()).isNull();
    }

    @Test
    void givenSemifinals_whenTheWinnerWouldMeetItsParent_thenTheDecisionIsRefused() {
        // given
        var playoff = semifinals();
        var first = semifinal(playoff, 0);
        var second = semifinal(playoff, 1);
        playoffService.setWinnerManually(first.getId(), parent.getId(), "Test");

        // when / then
        refused(() -> playoffService.setWinnerManually(second.getId(), sub.getId(), "Test"));
        assertThat(second.getWinner()).isNull();
        playoffService.setWinnerManually(second.getId(), other.getId(), "Test");
        assertThat(second.getWinner().getId()).isEqualTo(other.getId());
    }

    private org.ctc.domain.model.Playoff semifinals() {
        var playoff = helper.createPlayoffInPhase(season, "Test Playoff " + id, 4);
        seeding.seedTeam(semifinal(playoff, 0).getId(), parent.getId(), 1);
        seeding.seedTeam(semifinal(playoff, 0).getId(), rival.getId(), 2);
        seeding.seedTeam(semifinal(playoff, 1).getId(), sub.getId(), 1);
        seeding.seedTeam(semifinal(playoff, 1).getId(), other.getId(), 2);
        return playoff;
    }

    private PlayoffMatchup semifinal(org.ctc.domain.model.Playoff playoff, int position) {
        return matchups.findByRoundPlayoffId(playoff.getId()).stream()
                .filter(matchup -> matchup.getNextMatchup() != null && matchup.getBracketPosition() == position).findFirst().orElseThrow();
    }

    private Match match(Team home, Team away) {
        return helper.createMatch(matchday, home, away);
    }

    private RaceService.SaveResult saveRace(UUID raceId, Team home, Team away) {
        return raceService.saveRace(raceId, matchday.getId(), home.getId(), away.getId(), null, null, null,
                null, null, null, null, null, null, null, null, null, null, null);
    }

    private void refused(ThrowingCallable write) {
        assertThatThrownBy(write).hasMessageContaining(REASON.formatted(id, id));
    }
}
