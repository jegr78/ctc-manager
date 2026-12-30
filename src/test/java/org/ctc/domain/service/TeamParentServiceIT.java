package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.ctc.TestHelper;
import org.ctc.admin.dto.SignupTeamOptions;
import org.ctc.admin.dto.TeamForm;
import org.ctc.admin.dto.TeamParentField;
import org.ctc.domain.exception.TeamParentException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonTeamPerson;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TeamPickChannelBinding;
import org.ctc.domain.model.TeamRole;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.repository.TeamPickChannelBindingRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.stats.StatsPeriod;
import org.ctc.testsupport.ConcurrentAttempts;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Commits its data, because locks only show across transactions. */
@CtcDevSpringBootContext
@Tag("integration")
class TeamParentServiceIT {

    @Autowired TeamManagementService service;
    @Autowired TeamParentService parents;
    @Autowired SeasonManagementService seasonService;
    @Autowired SeasonPhaseService phases;
    @Autowired StandingsService standings;
    @Autowired ScoringService scoring;
    @Autowired PhaseTeamRepository phaseTeams;
    @Autowired RaceService raceService;
    @Autowired TeamRepository teams;
    @Autowired SeasonRepository seasons;
    @Autowired SeasonTeamRepository seasonTeams;
    @Autowired MatchRepository matches;
    @Autowired RaceRepository races;
    @Autowired RaceLineupRepository lineups;
    @Autowired PlayoffMatchupRepository matchups;
    @Autowired TeamPickChannelBindingRepository bindings;
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;

    private final String id = UUID.randomUUID().toString().substring(0, 5);
    private Season season;
    private Team team;
    private Team community;
    private Team rival;

    @BeforeEach
    void createSeason() {
        season = helper.createSeason("Test_Parent_" + id);
        team = helper.createTeam("Test Parent Red " + id, "TR" + id);
        community = helper.createTeam("Test Parent Community " + id, "TC" + id);
        rival = helper.createTeam("Test Parent Rival " + id, "TV" + id);
    }

    @AfterEach
    void removeData() {
        helper.deleteCreated();
    }

    @Test
    void givenTeamWithoutRaces_whenSettingChangingAndRemovingTheParent_thenEachIsStoredWithTheOtherFields() {
        // given
        enter(team);

        // when
        var form = form(community);
        form.setName("Test Renamed " + id);
        service.save(form);

        // then
        assertThat(teams.findById(team.getId()).orElseThrow().getName()).isEqualTo("Test Renamed " + id);
        assertThat(parentId()).isEqualTo(community.getId());

        // when
        service.save(form(rival));

        // then
        assertThat(parentId()).isEqualTo(rival.getId());

        // when
        service.save(form(null));

        // then
        assertThat(parentId()).isNull();
    }

    @Test
    void givenTeamWithoutALogo_whenSettingTheParent_thenItInheritsLogoAndColors() {
        // given
        tx.executeWithoutResult(status -> {
            var parent = teams.findById(community.getId()).orElseThrow();
            parent.setLogoUrl("/uploads/teams/test-parent.png");
            parent.setPrimaryColor("#112233");
        });

        // when
        service.save(form(community));

        // then
        var stored = teams.findById(team.getId()).orElseThrow();
        assertThat(stored.getLogoUrl()).isEqualTo("/uploads/teams/test-parent.png");
        assertThat(stored.getPrimaryColor()).isEqualTo("#112233");
    }

    @Test
    void givenLogoOfThePreviousParent_whenTheParentChanges_thenTheLogoOfTheNewOneReplacesItButAnOwnLogoStays() {
        // given
        tx.executeWithoutResult(status -> {
            teams.findById(community.getId()).orElseThrow().setLogoUrl("/uploads/teams/test-community.png");
            teams.findById(rival.getId()).orElseThrow().setLogoUrl("/uploads/teams/test-rival.png");
        });
        service.save(form(community));

        // when
        service.save(form(rival));

        // then
        assertThat(teams.findById(team.getId()).orElseThrow().getLogoUrl()).isEqualTo("/uploads/teams/test-rival.png");

        // given
        tx.executeWithoutResult(status -> teams.findById(team.getId()).orElseThrow().setLogoUrl("/uploads/teams/test-own.png"));

        // when
        service.save(form(community));

        // then
        assertThat(teams.findById(team.getId()).orElseThrow().getLogoUrl()).isEqualTo("/uploads/teams/test-own.png");
    }

    @Test
    void givenTeamInTheSeason_whenItsParentChanges_thenOnlyTheNewParentIsInTheSeasonWithoutAPhasePlace() {
        // given
        enter(team);

        // when
        service.save(form(rival));

        // then
        assertThat(teamsOfSeason()).containsExactlyInAnyOrder(team.getId(), rival.getId());

        // when
        service.save(form(community));

        // then
        assertThat(teamsOfSeason()).containsExactlyInAnyOrder(team.getId(), community.getId());
        assertThat(phaseTeams()).containsExactly(team.getId());

        // when
        service.save(form(null));

        // then
        assertThat(teamsOfSeason()).containsExactly(team.getId());
    }

    @Test
    void givenPreviousParentWithAnotherSubTeam_whenTheParentIsRemoved_thenItStaysInTheSeason() {
        // given
        enter(team);
        enter(helper.createSubTeam("Test Parent Blue " + id, "TB" + id, community));
        service.save(form(community));

        // when
        service.save(form(null));

        // then
        assertThat(teamsOfSeason()).contains(community.getId());
    }

    @Test
    void givenPreviousParentWithPeopleOrAPrivateChannel_whenTheParentIsRemoved_thenItKeepsThemInTheSeason() {
        // given
        enter(team);
        service.save(form(community));
        tx.executeWithoutResult(status -> {
            var place = seasonTeams.findBySeasonIdAndTeamId(season.getId(), community.getId()).orElseThrow();
            var person = new SeasonTeamPerson(place);
            person.setRole(TeamRole.MANAGER);
            person.setName("Test Manager");
            place.getPeople().add(person);
        });

        // when
        service.save(form(rival));

        // then
        assertThat(teamsOfSeason()).as("its people stay").contains(community.getId());

        // given
        tx.executeWithoutResult(status -> bindings.save(new TeamPickChannelBinding(seasons.findById(season.getId()).orElseThrow(),
                teams.findById(rival.getId()).orElseThrow(), "111111111111111111", "9" + UUID.randomUUID().toString().replaceAll("\\D", ""))));

        // when
        service.save(form(null));

        // then
        assertThat(teamsOfSeason()).as("its channel stays").contains(rival.getId());
    }

    @Test
    void givenPreviousParentWithARatingInTheSeason_whenTheParentIsRemoved_thenItsEntryStays() {
        // given
        enter(team);
        service.save(form(community));
        tx.executeWithoutResult(status -> seasonTeams.findBySeasonIdAndTeamId(season.getId(), community.getId()).orElseThrow().setRating(80));

        // when
        service.save(form(null));

        // then
        assertThat(teamsOfSeason()).contains(community.getId());
    }

    @Test
    void givenTheRuleOfOneLevel_whenBreakingIt_thenTheFieldIsRefusedAndNothingChanges() {
        // given
        var sub = helper.createSubTeam("Test Parent Sub " + id, "TS" + id, community);

        // when / then
        refused(form(team), "A team cannot be its own parent team.");
        refused(form(sub), "This team cannot be a parent team. Choose another one.");
        var unknown = form(null);
        unknown.setParentTeamId(UUID.randomUUID());
        refused(unknown, "This team cannot be a parent team. Choose another one.");
        var withSubTeams = form(rival);
        withSubTeams.setId(community.getId());
        refused(withSubTeams, "This team has sub-teams (TS" + id + ") and can therefore not be a sub-team itself. "
                + "Choose another parent team for them first.");
        assertThatThrownBy(() -> service.addSubTeam(sub.getId(), "Test Below " + id, "TX" + id)).isInstanceOf(TeamParentException.class);
        assertThat(parentId()).isNull();
    }

    @Test
    void whenReadingTheField_thenItOffersPossibleParentsOrSaysWhyNot() {
        // given
        var sub = helper.createSubTeam("Test Parent Sub " + id, "TS" + id, community);

        // when / then
        assertThat(field(team)).satisfies(field -> {
            assertThat(field.refusal()).isNull();
            assertThat(field.pastResults()).isNull();
            assertThat(field.parents()).extracting(SignupTeamOptions.Option::id)
                    .contains(community.getId(), rival.getId()).doesNotContain(team.getId(), sub.getId());
        });
        assertThat(field(sub).refusal()).isNull();
        assertThat(field(community).refusal()).contains("sub-teams (TS" + id + ")");
    }

    @Test
    void givenParentChangedMeanwhile_whenSavingAnOldPage_thenItIsRefused() {
        // given
        var old = form(rival);
        service.save(form(community));

        // when / then
        refused(old, "The parent team was changed meanwhile. Reload the page and try again.");
        assertThat(parentId()).isEqualTo(community.getId());
    }

    @Test
    void givenPastResults_whenChangingTheParent_thenItNeedsTheConfirmationAndTheAllTimeRowMoves() {
        // given
        enter(team);
        enter(rival);
        decided(team, rival);
        var form = form(community);

        // when / then
        assertThat(field(team).pastResults()).contains("TR" + id + " has results in ", StatsPeriod.StatsSeason.title(season));
        assertThatThrownBy(() -> service.save(form)).isInstanceOfSatisfying(TeamParentException.class,
                refusal -> assertThat(refusal.getField()).isEqualTo(TeamParentException.CONFIRMATION));
        assertThat(parentId()).isNull();

        // when
        form.setParentChangeConfirmed(true);
        service.save(form);

        // then
        assertThat(allTimeTeams()).containsExactlyInAnyOrder(community.getId(), rival.getId());
    }

    @Test
    void givenResultsOnlyOfTheTeamItReplaced_whenChangingTheParent_thenItNeedsTheConfirmation() {
        // given
        enter(community);
        enter(rival);
        decided(community, rival);
        seasonService.replaceTeam(season.getId(), community.getId(), team.getId(), null);

        // when / then
        assertThat(field(team).pastResults()).contains(StatsPeriod.StatsSeason.title(season));
    }

    @Test
    void givenDriverInARaceOfTheCommunity_whenMakingItTheParent_thenItIsRefusedBecauseHisPointsWouldChangeSides() {
        // given
        var race = race(match(rival, community));
        var driver = driver("A");
        result(race, driver);
        row(race, driver, team);

        // when / then
        assertThat(points(race, community)).as("a team outside the race").isZero();
        refused(form(community), "TR" + id + " has drivers in races of TC" + id + ": MD 1 (" + StatsPeriod.StatsSeason.title(season)
                + "). Their points would count for another team. Correct the lineups of these races first.");
        tx.executeWithoutResult(status -> teams.findById(team.getId()).orElseThrow().setParentTeam(community));
        assertThat(points(race, community)).as("the points the refusal protects").isPositive();
    }

    @Test
    void givenSubTeamWithADriverInARaceOfItsParent_whenRemovingTheParent_thenItIsRefused() {
        // given
        service.save(form(community));
        row(race(match(community, rival)), driver("A"), team);

        // when / then
        refusedFor(form(null), "has drivers in races of TC" + id);
        refusedFor(form(rival), "has drivers in races of T");
        assertThat(parentId()).isEqualTo(community.getId());
    }

    @Test
    void givenResultWithoutALineupRow_whenTheRegistrationDecidesTheSide_thenTheChangeIsRefused() {
        // given
        service.save(form(community));
        var race = race(match(community, rival));
        var driver = driver("A");
        helper.createSeasonDriver(season, driver, team);
        result(race, driver);

        // when / then
        refusedFor(form(null), "has drivers in races of TC" + id);

        // given
        row(race, driver, rival);

        // when
        service.save(form(null));

        // then
        assertThat(parentId()).as("the lineup row names another team").isNull();
    }

    @Test
    void givenImportedRaceThatNamesTheSubTeamOfItsPairing_whenRemovingTheParent_thenItIsRefused() {
        // given
        service.save(form(community));
        var race = race(match(community, rival));
        race.setHomeTeamOverride(team);
        race.setAwayTeamOverride(rival);
        races.save(race);

        // when / then
        refused(form(null), "Races of TC" + id + " name TR" + id + " in its place: MD 1 (" + StatsPeriod.StatsSeason.title(season)
                + "). The parent team can only change after their results are removed: delete these races, or delete them and import them again for TC" + id + ".");

        // when
        raceService.deleteRace(race.getId());
        service.save(form(null));

        // then
        assertThat(parentId()).as("the advice works").isNull();
    }

    @Test
    void givenImportedRaceOfADecidedMatchup_whenThePointsWouldMoveWithTheParent_thenTheRoundIsNamedAndNothingChanges() {
        // given
        var playoff = helper.createPlayoffInPhase(season, "Test Playoff " + id, 2);
        var matchup = matchups.findByRoundPlayoffId(playoff.getId()).getFirst();
        matchup.setTeam1(community);
        matchup.setTeam2(rival);
        matchup.setHomeScore(0);
        matchup.setAwayScore(20);
        matchup.setWinner(rival);
        matchup = matchups.save(matchup);
        var race = race(match(team, rival));
        race.setPlayoffMatchup(matchup);
        race = races.save(race);
        var driver = driver("A");
        result(race, driver);
        row(race, driver, team);
        var form = form(community);
        form.setParentChangeConfirmed(true);
        form.setConfirmedParentTeamId(community.getId());

        // when / then
        refused(form, "The score of the decided matchup in the Final (" + StatsPeriod.StatsSeason.title(season)
                + ") would change with this parent team. Reopen the matchup first.");
        assertThat(parentId()).isNull();
    }

    @Test
    void givenUndecidedMatchOfTheTeamItReplaced_whenMakingTheOpponentItsParent_thenItIsRefused() {
        // given
        enter(rival);
        match(rival, community);
        seasonService.replaceTeam(season.getId(), rival.getId(), team.getId(), null);

        // when / then
        refusedFor(form(community), "still have to play against each other: MD 1");
    }

    @Test
    void givenLogoUploadOfTheParent_whenASubTeamMovesMeanwhile_thenTheMoveWaitsAndBothSucceed() throws Exception {
        // given
        service.save(form(community));
        var form = form(rival);

        // when
        var failure = ConcurrentAttempts.second(tx, () -> {
            service.uploadLogo(community.getId(), new MockMultipartFile("logo", "logo.png", "image/png", TestImages.png(10, 10)));
            return null;
        }, () -> service.save(form));

        // then
        assertThat(failure).isNull();
        assertThat(parentId()).isEqualTo(rival.getId());
    }

    @Test
    void givenParentPage_whenSavingIt_thenItsFamilyIsLockedInTheOrderOfAParentChange() throws Exception {
        // given
        service.save(form(community));
        var parentForm = form(null);
        parentForm.setId(community.getId());
        parentForm.setLoadedParentTeamId(null);
        parentForm.setPrimaryColor("#112233");
        var form = form(rival);

        // when
        var failure = ConcurrentAttempts.second(tx, () -> service.save(parentForm), () -> service.save(form));

        // then
        assertThat(failure).isNull();
        assertThat(parentId()).isEqualTo(rival.getId());
        assertThat(teams.findById(community.getId()).orElseThrow().getPrimaryColor()).isEqualTo("#112233");
    }

    @Test
    void givenUndecidedMatchAgainstTheCommunity_whenMakingItTheParent_thenItIsRefusedUntilTheMatchIsDecided() {
        // given
        var match = match(community, team);

        // when / then
        refused(form(community), "TR" + id + " and TC" + id + " still have to play against each other: MD 1 ("
                + StatsPeriod.StatsSeason.title(season) + "). Between a parent and its sub-team the home team would get every point. "
                + "Change or delete this pairing first.");

        // given
        match.setHomeScore(60);
        match.setAwayScore(40);
        matches.save(match);
        var form = form(community);
        form.setParentChangeConfirmed(true);

        // when
        service.save(form);

        // then
        assertThat(parentId()).as("a quick score").isEqualTo(community.getId());
    }

    @Test
    void givenWalkoverAgainstTheCommunity_whenMakingItTheParent_thenItIsAllowed() {
        // given
        var match = match(team, community);
        match.setWalkoverTeam(community);
        matches.save(match);
        var form = form(community);
        form.setParentChangeConfirmed(true);

        // when
        service.save(form);

        // then
        assertThat(parentId()).isEqualTo(community.getId());
    }

    @Test
    void givenMatchupAgainstTheCommunity_whenMakingItTheParent_thenItIsRefusedUntilItHasAWinner() {
        // given
        var playoff = helper.createPlayoffInPhase(season, "Test Playoff " + id, 2);
        var matchup = matchups.findByRoundPlayoffId(playoff.getId()).getFirst();
        matchup.setTeam1(team);
        matchup.setTeam2(community);
        matchup = matchups.save(matchup);

        // when / then
        refusedFor(form(community), "still have to play against each other: ");

        // given
        matchup.setWinner(team);
        matchups.save(matchup);
        var form = form(community);
        form.setParentChangeConfirmed(true);

        // when
        service.save(form);

        // then
        assertThat(parentId()).isEqualTo(community.getId());
    }

    @Test
    void givenRaceAgainstTheCommunityWithADriver_whenMakingItTheParent_thenItIsRefused() {
        // given
        var match = match(community, team);
        row(race(match), driver("A"), team);
        match.setHomeScore(60);
        match.setAwayScore(40);
        matches.save(match);

        // when / then
        refused(form(community), "TR" + id + " drove against TC" + id + " in " + StatsPeriod.StatsSeason.title(season)
                + ". The points of a sub-team count for its parent team, so the scores of these races would change.");
    }

    @Test
    void givenSubTeamReplacedInTheSeason_whenItsParentChanges_thenOnlyTheOldParentLeaves() {
        // given
        enter(team);
        service.save(form(community));
        seasonService.replaceTeam(season.getId(), team.getId(), rival.getId(), null);
        var other = helper.createTeam("Test Parent Other " + id, "TO" + id);

        // when
        service.save(form(other));

        // then
        assertThat(teamsOfSeason()).containsExactlyInAnyOrder(team.getId(), rival.getId());
    }

    @Test
    void givenSubTeamAsSuccessor_whenItReplacesATeam_thenItsParentJoinsTheSeason() {
        // given
        enter(rival);
        service.save(form(community));

        // when
        seasonService.replaceTeam(season.getId(), rival.getId(), team.getId(), null);

        // then
        assertThat(teamsOfSeason()).containsExactlyInAnyOrder(rival.getId(), team.getId(), community.getId());
    }

    @Test
    void givenCommunityWithItsOwnPhasePlace_whenMakingItTheParent_thenItIsRefusedAndTheSeasonsAreNamed() {
        // given
        enter(team);
        enter(community);
        var form = form(community);
        form.setParentChangeConfirmed(true);
        form.setConfirmedParentTeamId(community.getId());

        // when / then
        refused(form, "TC" + id + " takes part itself in " + StatsPeriod.StatsSeason.title(season) + ", like TR" + id
                + ". In a season a community enters either its main team or only sub-teams. Take TC" + id + " out of the phases of this season first.");

        // given
        tx.executeWithoutResult(status -> phaseTeams.deleteAll(phaseTeams.findAll().stream()
                .filter(place -> place.getTeam().getId().equals(community.getId())).toList()));

        // when
        service.save(form(community));

        // then
        assertThat(parentId()).isEqualTo(community.getId());
        assertThat(phaseTeams()).containsExactly(team.getId());
    }

    @Test
    void givenSeasonInWhichBothCompeted_whenMakingTheCommunityTheParent_thenItIsRefusedForGood() {
        // given
        enter(team);
        enter(community);
        enter(rival);
        decided(team, rival);
        decided(community, rival);

        // when / then
        refused(form(community), "TC" + id + " cannot be the parent team of TR" + id + ", because both competed in " + StatsPeriod.StatsSeason.title(season)
                + ". In a season a community enters either its main team or only sub-teams.");
    }

    @Test
    void givenTeamReplacedInTheSeasonOfTheCommunity_whenMakingItTheParent_thenItDoesNotCountAsEntered() {
        // given
        enter(team);
        enter(community);
        seasonService.replaceTeam(season.getId(), team.getId(), rival.getId(), null);

        // when
        service.save(form(community));

        // then
        assertThat(parentId()).isEqualTo(community.getId());
    }

    @Test
    void givenOnlyABye_whenReadingTheField_thenItCountsAsAResult() {
        // given
        enter(team);
        var bye = match(team, null);
        bye.setBye(true);
        matches.save(bye);

        // when / then
        assertThat(field(team).pastResults()).contains(StatsPeriod.StatsSeason.title(season));
    }

    @Test
    void givenResultsOfATeamReplacedInTheSeason_whenReadingTheField_thenTheyBelongToItsSuccessor() {
        // given
        enter(team);
        enter(rival);
        decided(team, rival);
        var successor = helper.createTeam("Test Parent Other " + id, "TO" + id);
        seasonService.replaceTeam(season.getId(), team.getId(), successor.getId(), null);

        // when / then
        assertThat(field(team).pastResults()).isNull();
        assertThat(field(successor).pastResults()).contains(StatsPeriod.StatsSeason.title(season));
    }

    @Test
    void givenImportedRaceThatNamesTheTeamForTheCommunity_whenMakingItTheParent_thenItsPointsReachTheMatch() {
        // given
        var match = match(community, rival);
        var race = race(match);
        race.setHomeTeamOverride(team);
        race.setAwayTeamOverride(rival);
        race = races.save(race);
        var driver = driver("A");
        result(race, driver);
        row(race, driver, team);
        var form = form(community);

        // when / then
        assertThat(parents.field(team.getId(), community.getId()).chosenEffects()).singleElement().asString()
                .contains("TR" + id + " in place of TC" + id, "MD 1 (" + StatsPeriod.StatsSeason.title(season) + ")");
        needsConfirmation(form);
        form.setParentChangeConfirmed(true);
        needsConfirmation(form);
        assertThat(parentId()).isNull();

        // when
        form.setConfirmedParentTeamId(community.getId());
        service.save(form);

        // then
        assertThat(parentId()).isEqualTo(community.getId());
        assertThat(matches.findById(match.getId()).orElseThrow().getHomeScore()).isPositive();
    }

    @Test
    void givenRenameThatLoadedTheTeamBeforeTheParentChange_whenItCommitsLater_thenTheNewParentStays() {
        // given
        var readCommitted = readCommitted();

        // when
        readCommitted.executeWithoutResult(status -> {
            var stale = teams.findById(team.getId()).orElseThrow();
            inOtherThread(() -> service.save(form(community)));
            stale.setName("Test Renamed " + id);
        });

        // then
        assertThat(parentId()).isEqualTo(community.getId());
        assertThat(teams.findById(team.getId()).orElseThrow().getName()).isEqualTo("Test Renamed " + id);
    }

    @Test
    void givenParentPassingOnItsColorsWhileTheSubTeamMoves_whenItCommitsLater_thenTheNewParentStays() {
        // given
        service.save(form(community));
        tx.executeWithoutResult(status -> teams.findById(community.getId()).orElseThrow().setPrimaryColor("#112233"));

        // when
        readCommitted().executeWithoutResult(status -> {
            var stale = teams.findById(community.getId()).orElseThrow();
            assertThat(stale.getSubTeams()).hasSize(1);
            inOtherThread(() -> service.save(form(rival)));
            service.propagateLookToSubTeams(stale);
        });

        // then
        assertThat(parentId()).isEqualTo(rival.getId());
    }

    @Test
    void givenParentBeingSet_whenTheTeamEntersASeasonMeanwhile_thenTheParentJoinsIt() throws Exception {
        // when
        var failure = ConcurrentAttempts.second(tx, () -> service.save(form(community)),
                () -> seasonService.addTeamToSeason(season.getId(), team.getId()));

        // then
        assertThat(failure).isNull();
        assertThat(teamsOfSeason()).containsExactlyInAnyOrder(team.getId(), community.getId());
    }

    @Test
    void givenParentBeingSet_whenASubTeamIsAddedMeanwhile_thenItIsRefused() throws Exception {
        // when
        var failure = ConcurrentAttempts.second(tx, () -> service.save(form(community)),
                () -> service.addSubTeam(team.getId(), "Test Below " + id, "TX" + id));

        // then
        assertThat(failure).isInstanceOf(TeamParentException.class).hasMessage("This team cannot be a parent team. Choose another one.");
        assertThat(parentId()).isEqualTo(community.getId());
    }

    @Test
    void givenPlayoffRaceOfTheCommunityWithADriver_whenMakingItTheParent_thenItIsRefused() {
        // given
        var playoff = helper.createPlayoffInPhase(season, "Test Playoff " + id, 2);
        var matchup = matchups.findByRoundPlayoffId(playoff.getId()).getFirst();
        matchup.setTeam1(rival);
        matchup.setTeam2(community);
        matchups.save(matchup);
        var race = new Race();
        race.setMatchday(helper.createMatchday(season, "MD 1", 1));
        race.setPlayoffMatchup(matchup);
        row(races.save(race), driver("A"), team);

        // when / then
        refusedFor(form(community), "has drivers in races of TC" + id);
    }

    @Test
    void givenGuestStartOfACommunityDriver_whenJoiningTheCommunity_thenTheRecordedMarkStays() {
        // given
        var guest = driver("G");
        helper.createSeasonDriver(season, guest, community);
        var row = new RaceLineup(race(match(team, rival)), guest, team);
        row.setGuest(true);
        var rowId = lineups.save(row).getId();

        // when
        service.save(form(community));

        // then
        assertThat(parentId()).isEqualTo(community.getId());
        assertThat(lineups.findById(rowId).orElseThrow().isGuest()).isTrue();
    }

    @Test
    void givenDriverForBothTeamsOnOneMatchday_whenJoiningThem_thenItIsRefusedAndAnotherMatchdayIsFine() {
        // given
        var sister = helper.createSubTeam("Test Parent Blue " + id, "TB" + id, community);
        var other = helper.createTeam("Test Parent Other " + id, "TO" + id);
        var driver = driver("A");
        var first = helper.createMatchday(season, "MD 1", 1);
        var second = helper.createMatchday(season, "MD 2", 2);
        row(helper.createRace(first, helper.createMatch(first, team, rival)), driver, team);
        row(helper.createRace(second, helper.createMatch(second, sister, rival)), driver, sister);

        // when
        service.save(form(community));

        // then
        assertThat(parentId()).isEqualTo(community.getId());

        // given
        service.save(form(null));
        row(helper.createRace(first, helper.createMatch(first, sister, other)), driver, sister);

        // when / then
        refused(form(community), "A driver may field for only one team of an organisation on a matchday, but Test_Parent_" + id
                + "_A drove for TR" + id + " and TB" + id + " on MD 1 (" + StatsPeriod.StatsSeason.title(season) + ").");
    }

    @Test
    void givenDriverForTwoSisterTeams_whenOneLeavesTheCommunity_thenItIsRefusedAndNothingChanges() {
        // given
        var sister = helper.createSubTeam("Test Parent Blue " + id, "TB" + id, community);
        enter(team);
        service.save(form(community));
        var driver = driver("A");
        start(1, team, driver);
        start(2, sister, driver);
        var message = "Test_Parent_" + id + "_A raced for TB" + id + " and TR" + id + " in " + StatsPeriod.StatsSeason.title(season)
                + ". A driver races for one organisation per season, so this team cannot leave or change its organisation.";

        // when / then
        refused(form(null), message);
        refused(form(rival), message);
        assertThat(parentId()).isEqualTo(community.getId());
        assertThat(teamsOfSeason()).containsExactlyInAnyOrder(team.getId(), community.getId());
    }

    @Test
    void givenOldBreachOfTheRule_whenAParentChangeAddsNone_thenItIsSavedAndAThirdOrganisationIsRefused() {
        // given
        var sister = helper.createSubTeam("Test Parent Blue " + id, "TB" + id, community);
        service.save(form(community));
        var driver = driver("A");
        start(1, sister, driver);
        start(2, rival, driver);

        // when
        service.save(form(null));

        // then
        assertThat(parentId()).as("the breach was there before").isNull();

        // given
        service.save(form(community));
        start(3, team, driver);

        // when / then
        refusedFor(form(null), " raced for ");
        assertThat(parentId()).isEqualTo(community.getId());
    }

    @Test
    void givenCommunityBecomingASubTeam_whenAnotherTeamChoosesItMeanwhile_thenOnlyOneLevelIsStored() throws Exception {
        // given
        var below = form(community);
        below.setId(rival.getId());
        var above = form(team);
        above.setId(community.getId());

        // when
        var failure = ConcurrentAttempts.second(tx, () -> service.save(above), () -> service.save(below));

        // then
        assertThat(failure).isInstanceOf(TeamParentException.class).hasMessage("This team cannot be a parent team. Choose another one.");
        assertThat(teams.findAllForBackup()).filteredOn(row -> row.getId().equals(rival.getId())).allMatch(Team::canBeParent);
    }

    @Test
    void givenSubTeamBeingAdded_whenItsParentChoosesAParentMeanwhile_thenItIsRefused() throws Exception {
        // when
        var failure = ConcurrentAttempts.second(tx, () -> helper.created(service.addSubTeam(team.getId(), "Test Below " + id, "TX" + id)),
                () -> service.save(form(community)));

        // then
        assertThat(failure).isInstanceOf(TeamParentException.class).hasMessageContaining("has sub-teams (TX" + id + ")");
        assertThat(parentId()).isNull();
    }

    private TeamForm form(Team parent) {
        var stored = teams.findAllForBackup().stream().filter(row -> row.getId().equals(team.getId())).findFirst().orElseThrow();
        var form = new TeamForm();
        form.setId(stored.getId());
        form.setName(stored.getName());
        form.setShortName(stored.getShortName());
        form.setLoadedParentTeamId(parentId());
        form.setParentTeamId(parent == null ? null : parent.getId());
        return form;
    }

    private void refused(TeamForm form, String message) {
        assertThatThrownBy(() -> service.save(form)).isInstanceOf(TeamParentException.class).hasMessage(message);
    }

    private void refusedFor(TeamForm form, String part) {
        assertThatThrownBy(() -> service.save(form)).isInstanceOf(TeamParentException.class).hasMessageContaining(part);
    }

    private void needsConfirmation(TeamForm form) {
        assertThatThrownBy(() -> service.save(form)).isInstanceOfSatisfying(TeamParentException.class,
                refusal -> assertThat(refusal.getField()).isEqualTo(TeamParentException.CONFIRMATION));
    }

    private TransactionTemplate readCommitted() {
        var template = new TransactionTemplate(tx.getTransactionManager());
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return template;
    }

    private static void inOtherThread(Runnable work) {
        CompletableFuture.runAsync(work).join();
    }

    private TeamParentField field(Team of) {
        return parents.field(of.getId(), null);
    }

    private UUID parentId() {
        return tx.execute(status -> {
            var parent = teams.findById(team.getId()).orElseThrow().getParentTeam();
            return parent == null ? null : parent.getId();
        });
    }

    private void enter(Team entered) {
        seasonService.addTeamToSeason(season.getId(), entered.getId());
    }

    private List<UUID> teamsOfSeason() {
        return seasonTeams.findBySeasonId(season.getId()).stream().map(place -> place.getTeam().getId()).toList();
    }

    private List<UUID> phaseTeams() {
        return tx.execute(status -> phases.getRosterEditorState(phases.findByType(season.getId(), PhaseType.REGULAR).orElseThrow().getId())
                .assignedTeamIds().stream().toList());
    }

    private List<UUID> allTimeTeams() {
        return tx.execute(status -> standings.calculateAlltimeStandings(List.of(seasons.findById(season.getId()).orElseThrow())).stream()
                .map(row -> row.getTeam().getId()).toList());
    }

    private Match match(Team home, Team away) {
        Matchday matchday = helper.createMatchday(season, "MD 1", 1);
        return helper.createMatch(matchday, home, away);
    }

    private void decided(Team home, Team away) {
        var match = match(home, away);
        match.setHomeScore(60);
        match.setAwayScore(40);
        matches.save(match);
    }

    private Race race(Match match) {
        return helper.createRace(match.getMatchday(), match);
    }

    private Driver driver(String name) {
        return helper.createDriver("Test_Parent_" + id + "_" + name, "Test Parent " + name);
    }

    private void row(Race race, Driver driver, Team fielded) {
        lineups.save(new RaceLineup(race, driver, fielded));
    }

    private void start(int number, Team fielded, Driver driver) {
        var opponent = helper.createTeam("Test Parent Opponent " + number + id, "O" + number + id);
        var matchday = helper.createMatchday(season, "MD " + number, number);
        var race = helper.createRace(matchday, helper.createMatch(matchday, fielded, opponent));
        row(race, driver, fielded);
        result(race, driver);
    }

    private void result(Race race, Driver driver) {
        tx.executeWithoutResult(status -> {
            var stored = races.findById(race.getId()).orElseThrow();
            var result = new RaceResult(stored, driver, 1, 1, false);
            result.setPointsTotal(20);
            stored.getResults().add(result);
        });
    }

    private int points(Race race, Team side) {
        return tx.execute(status -> scoring.calculateRaceTotals(races.findById(race.getId()).orElseThrow(), side.getId()).home().official());
    }
}
