package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.ctc.TestHelper;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PlacementMatches;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.PlayoffSeed;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.PlayoffSeedRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/** A match, race or matchup never names a team and its own parent, and never a main team that is only registered. */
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
    @Autowired private PlayoffSeedRepository seeds;
    @Autowired private PhaseTeamRepository places;
    @Autowired private SeasonPhaseService phases;
    @Autowired private MatchGroupService matchGroups;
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
        parentHoldsAPlace();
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

    @Test
    void givenParentAndSubTeamBeatenInTheSemifinals_whenAddingThePlacementMatches_thenTheyAreRefused() {
        // given
        var playoff = semifinals();
        playoffService.setWinnerManually(semifinal(playoff, 0).getId(), rival.getId(), "Test");
        playoffService.setWinnerManually(semifinal(playoff, 1).getId(), other.getId(), "Test");

        // when / then
        refused(() -> playoffService.addPlacementMatches(playoff.getId(), PlacementMatches.ALL));
    }

    @Test
    void givenSubTeamAndAnotherTeamBeatenInTheSemifinals_whenAddingThePlacementMatches_thenTheyMeetForThirdPlace() {
        // given
        var playoff = semifinals();
        playoffService.setWinnerManually(semifinal(playoff, 0).getId(), parent.getId(), "Test");
        playoffService.setWinnerManually(semifinal(playoff, 1).getId(), other.getId(), "Test");

        // when
        playoffService.addPlacementMatches(playoff.getId(), PlacementMatches.ALL);

        // then
        var thirdPlace = semifinal(playoff, 0).getLoserNextMatchup();
        assertThat(List.of(thirdPlace.getTeam1().getId(), thirdPlace.getTeam2().getId())).containsExactly(rival.getId(), sub.getId());
    }

    @Test
    void givenHistoricBracketWhereTheSubTeamMetItsParent_whenReopeningAMatchup_thenOnlyTheSameDecisionIsPossibleAgain() {
        // given
        var playoff = semifinals();
        var second = semifinal(playoff, 1);
        var last = second.getNextMatchup();
        playoffService.setWinnerManually(semifinal(playoff, 0).getId(), parent.getId(), "Test");
        playoffService.setWinnerManually(second.getId(), other.getId(), "Test");
        second.setWinner(sub);
        last.setTeam2(sub);
        matchups.saveAndFlush(second);
        matchups.saveAndFlush(last);

        // when
        playoffService.reopen(second.getId(), "Look again");
        playoffService.setWinnerManually(second.getId(), sub.getId(), "Same result");

        // then
        assertThat(last.getTeam1().getId()).isEqualTo(parent.getId());
        assertThat(last.getTeam2().getId()).isEqualTo(sub.getId());

        // when
        playoffService.reopen(second.getId(), "Look again");
        playoffService.setWinnerManually(second.getId(), other.getId(), "Another result");
        playoffService.reopen(second.getId(), "Look again");

        // then
        refused(() -> playoffService.setWinnerManually(second.getId(), sub.getId(), "Back"));
    }

    @Test
    void givenMainTeamThatIsOnlyRegistered_whenCreatingAMatchOrRace_thenItIsRefusedAgainstEveryTeam() {
        notNamed(() -> matchService.createMatch(matchday.getId(), parent.getId(), rival.getId(), false));
        notNamed(() -> matchService.createMatch(matchday.getId(), rival.getId(), parent.getId(), false));
        notNamed(() -> matchService.createMatch(matchday.getId(), parent.getId(), null, true));
        var race = helper.createRace(matchday, match(sub, rival));
        assertThat(saveRace(null, rival, parent).message()).isEqualTo(notNamed());
        assertThat(saveRace(race.getId(), parent, rival).message()).isEqualTo(notNamed());
        assertThat(race.getHomeTeam().getId()).isEqualTo(sub.getId());
    }

    @Test
    void givenStoredMatchOfAMainTeamThatIsOnlyRegistered_whenAddingARaceOrSwappingTheSides_thenItStaysUsable() {
        // given
        var match = match(parent, rival);

        // when
        var added = saveRace(null, parent, rival);
        var swapped = saveRace(added.raceId(), rival, parent);

        // then
        assertThat(added.success()).as(added.message()).isTrue();
        assertThat(swapped.success()).as(swapped.message()).isTrue();
        assertThat(match.getHomeTeam().getId()).isEqualTo(rival.getId());
    }

    @Test
    void givenMainTeamThatIsOnlyRegistered_whenSeedingInAnyWay_thenItIsRefused() {
        // given
        var playoff = helper.createPlayoffInPhase(season, "Test Playoff " + id, 2);
        var last = matchups.findByRoundPlayoffId(playoff.getId()).getFirst();

        // when / then
        notNamed(() -> seeding.seedTeam(last.getId(), parent.getId(), 1));
        notNamed(() -> seeding.saveSeed(playoff.getId(), List.of(new PlayoffSeedingService.SeedEntry(last.getId(), 1, rival.getId(), 1),
                new PlayoffSeedingService.SeedEntry(last.getId(), 2, parent.getId(), 2))));
        notNamed(() -> seeding.saveSeedNumbers(playoff.getId(), Map.of(parent.getId(), 1, rival.getId(), 2)));
        seeds.saveAndFlush(new PlayoffSeed(playoff, parent, 1));
        seeds.saveAndFlush(new PlayoffSeed(playoff, rival, 2));
        notNamed(() -> seeding.autoSeedBracket(playoff.getId()));
        assertThat(last.getTeam1()).isNull();
        assertThat(last.getTeam2()).isNull();
    }

    @Test
    void givenMainTeamAndSubTeamOnTopOfTheTable_whenSeedingFromTheStandings_thenTheirFinalIsRefusedAndNothingIsStored() {
        // given
        parentHoldsAPlace();
        for (var match : List.of(match(parent, rival), match(sub, other))) {
            match.setHomeScore(60);
            match.setAwayScore(40);
            matches.saveAndFlush(match);
        }
        var playoff = helper.createPlayoffInPhase(season, "Test Playoff " + id, 2);

        // when / then
        refused(() -> seeding.autoSeedBracket(playoff.getId()));
        assertThat(seeds.findByPlayoffId(playoff.getId())).isEmpty();
        assertThat(places.findByPhaseId(playoff.getPhase().getId())).isEmpty();
    }

    @Test
    void givenMainTeamAlreadyInTheBracket_whenChangingOnlyItsOpponent_thenItStaysUsable() {
        // given
        var playoff = helper.createPlayoffInPhase(season, "Test Playoff " + id, 2);
        var last = matchups.findByRoundPlayoffId(playoff.getId()).getFirst();
        last.setTeam1(parent);
        last.setTeam2(rival);
        matchups.saveAndFlush(last);

        // when
        seeding.seedTeam(last.getId(), other.getId(), 2);

        // then
        assertThat(last.getTeam1().getId()).isEqualTo(parent.getId());
        assertThat(last.getTeam2().getId()).isEqualTo(other.getId());
        assertThat(seeding.getSeedingData(playoff.getId()).teams()).extracting(Team::getId).contains(parent.getId());
    }

    @Test
    void givenPhaseWithoutARoster_whenOfferingTeams_thenTheMainTeamIsMissingUnlessItHoldsAPlaceItself() {
        // given
        var playoff = helper.createPlayoffInPhase(season, "Test Playoff " + id, 2);
        var day = helper.createMatchday(season, "MD 2", 2);
        day.setPhase(playoff.getPhase());

        // when / then
        assertThat(offered(playoff, day)).allSatisfy(teams -> assertThat(teams).contains(sub.getId(), rival.getId()).doesNotContain(parent.getId()));
        parentHoldsAPlace();
        assertThat(offered(playoff, day)).allSatisfy(teams -> assertThat(teams).contains(sub.getId(), rival.getId(), parent.getId()));
        assertThat(matchService.createMatch(matchday.getId(), parent.getId(), rival.getId(), false).getId()).isNotNull();
    }

    private List<List<UUID>> offered(org.ctc.domain.model.Playoff playoff, Matchday day) {
        return List.of(matchGroups.teamChoices(day).stream().map(MatchGroupService.TeamChoice::id).toList(),
                seeding.getSeedingData(playoff.getId()).teams().stream().map(Team::getId).toList());
    }

    /** As in a season from before the rule. */
    private void parentHoldsAPlace() {
        places.saveAndFlush(new PhaseTeam(phases.findByType(season.getId(), PhaseType.REGULAR).orElseThrow(), parent));
    }

    private String notNamed() {
        return "TP" + id + " cannot play in " + season.title() + ", because its community takes part with TS" + id
                + ". In a season a community enters either its main team or only sub-teams.";
    }

    private void notNamed(ThrowingCallable write) {
        assertThatThrownBy(write).hasMessage(notNamed());
    }

    private org.ctc.domain.model.Playoff semifinals() {
        parentHoldsAPlace();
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
