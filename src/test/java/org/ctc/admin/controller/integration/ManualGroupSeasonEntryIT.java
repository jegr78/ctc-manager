package org.ctc.admin.controller.integration;

import java.time.LocalDate;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonFormat;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonPhaseRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.service.SeasonManagementService;
import org.ctc.domain.service.SeasonPhaseService;
import org.ctc.domain.service.StandingsService;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
@Tag("integration")
class ManualGroupSeasonEntryIT {

    @Autowired private MockMvc mockMvc;
    @Autowired private TestHelper testHelper;
    @Autowired private SeasonRepository seasonRepository;
    @Autowired private SeasonPhaseRepository seasonPhaseRepository;
    @Autowired private PhaseTeamRepository phaseTeamRepository;
    @Autowired private MatchdayRepository matchdayRepository;
    @Autowired private MatchRepository matchRepository;
    @Autowired private RaceRepository raceRepository;
    @Autowired private org.ctc.domain.repository.RaceLineupRepository raceLineupRepository;
    @Autowired private SeasonPhaseService seasonPhaseService;
    @Autowired private SeasonManagementService seasonManagementService;
    @Autowired private StandingsService standingsService;

    private Season season;
    private SeasonPhase regular;
    private SeasonPhaseGroup groupOne;
    private SeasonPhaseGroup groupTwo;
    private Team replaced;
    private Team successor;
    private Team opponent;

    @BeforeEach
    void createGroupSeasonWithReplacedTeam() {
        season = testHelper.createSeason("Test_Manual_Groups");
        replaced = testHelper.createTeam("Test Manual Old", "Test_MGO");
        successor = testHelper.createTeam("Test Manual New", "Test_MGN");
        opponent = testHelper.createTeam("Test Manual Opponent", "Test_MGX");
        season.addTeam(replaced);
        season.addTeam(opponent);
        season = seasonRepository.save(season);
        regular = season.getPhases().getFirst();
        regular.setLayout(PhaseLayout.GROUPS);
        regular = seasonPhaseRepository.save(regular);
        groupOne = seasonPhaseService.createGroup(regular.getId(), "Test Group 1", 0);
        groupTwo = seasonPhaseService.createGroup(regular.getId(), "Test Group 2", 1);
        for (var team : new Team[] {replaced, opponent}) {
            var place = new PhaseTeam(regular, team);
            place.setGroup(groupOne);
            phaseTeamRepository.save(place);
        }
        seasonManagementService.replaceTeam(season.getId(), replaced.getId(), successor.getId(), LocalDate.of(2023, 3, 12));
    }

    @Test
    void givenReplacedTeam_whenFirstMatchdayEnteredByHand_thenItsResultCountsForTheSuccessorInTheGroup() throws Exception {
        // given
        var replacedDriver = testHelper.createDriver("Test_MG_Old", "Test Manual Old Driver");
        var opponentDriver = testHelper.createDriver("Test_MG_Opp", "Test Manual Opponent Driver");
        testHelper.createSeasonDriver(season, replacedDriver, replaced);
        testHelper.createSeasonDriver(season, opponentDriver, opponent);

        // when
        saveMatchday("Test_MG Matchday 1", null, null).andExpect(status().is3xxRedirection());
        var matchday = onlyMatchday();
        mockMvc.perform(get("/admin/matches/new").param("matchdayId", matchday.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(replaced.getId().toString())));
        mockMvc.perform(post("/admin/matches/save").param("matchdayId", matchday.getId().toString())
                        .param("homeTeamId", replaced.getId().toString()).param("awayTeamId", opponent.getId().toString()))
                .andExpect(flash().attribute("successMessage", "Match created: Test_MGO vs Test_MGX"));
        var match = matchRepository.findByMatchdayId(matchday.getId()).getFirst();
        var raceId = raceRepository.findByMatchId(match.getId()).getFirst().getId();
        mockMvc.perform(post("/admin/races/{id}/lineup", raceId)
                        .param("driver_" + replacedDriver.getId(), replaced.getId().toString())
                        .param("driver_" + opponentDriver.getId(), opponent.getId().toString()))
                .andExpect(flash().attributeExists("successMessage"));
        mockMvc.perform(post("/admin/races/{id}/results", raceId)
                        .param("results[0].driverId", replacedDriver.getId().toString())
                        .param("results[0].position", "1").param("results[0].qualiPosition", "1")
                        .param("results[1].driverId", opponentDriver.getId().toString())
                        .param("results[1].position", "2").param("results[1].qualiPosition", "2"))
                .andExpect(flash().attributeExists("successMessage"));

        // then
        assertThat(standingsService.calculateStandings(regular.getId(), groupOne.getId()))
                .extracting(standing -> standing.getTeam().getShortName(), StandingsService.TeamStanding::getPlayed)
                .as("group standings")
                .containsExactly(tuple("Test_MGN", 1),
                        tuple("Test_MGX", 1));
        assertThat(match.getHomeTeam().getId()).as("the match keeps the original team").isEqualTo(replaced.getId());
    }

    @Test
    void givenGroupSeason_whenMatchdaySavedTwiceUnderOneName_thenTheSecondIsRejected() throws Exception {
        // given
        saveMatchday("Test_MG MD 1", null, null).andExpect(status().is3xxRedirection());

        // when / then
        saveMatchday("test_mg md 1", null, null)
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("One matchday holds the matches of all groups of its phase")));
        assertThat(onlyMatchday().getGroup()).as("own group").isNull();
    }

    @Test
    void givenGroupSeason_whenCreatedInlineOnTheImportPage_thenAllGroupsShareIt() throws Exception {
        // when
        mockMvc.perform(post("/admin/matchdays/create-inline").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"seasonId\":\"" + season.getId() + "\",\"label\":\"Test_MG Inline\"}"))
                .andExpect(status().isCreated());

        // then
        assertThat(onlyMatchday().getGroup()).isNull();
    }

    @Test
    void givenSwissGroups_whenRoundSaved_thenItNeedsAGroupThatHoldsItsTeams() throws Exception {
        // given
        regular.setFormat(SeasonFormat.SWISS);
        seasonPhaseRepository.save(regular);

        // when / then
        saveMatchday("Test_MG Round", null, null)
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Choose the group this matchday belongs to")));
        saveMatchday("Test_MG Round", null, groupTwo.getId()).andExpect(status().is3xxRedirection());
        var round = onlyMatchday();
        round.getMatches().add(testHelper.createMatch(round, replaced, opponent));
        saveMatchday("Test_MG Round", round.getId(), groupOne.getId()).andExpect(status().is3xxRedirection());
        assertThat(onlyMatchday().getGroup().getId()).isEqualTo(groupOne.getId());
        saveMatchday("Test_MG Round", round.getId(), groupTwo.getId())
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Test_MGO, which has no place in group")));
    }

    @Test
    void givenTeamsOfTwoGroups_whenMatchCreated_thenItIsRejectedAndTheFormNamesTheGroups() throws Exception {
        // given
        var stranger = teamInGroupTwo();
        var matchday = matchdayRepository.save(new Matchday(regular, "Test_MG Mixed", 1));

        // when / then
        mockMvc.perform(get("/admin/matches/new").param("matchdayId", matchday.getId().toString()))
                .andExpect(content().string(containsString("Test_MGS — Test Manual Stranger (Test Group 2)")))
                .andExpect(content().string(containsString("data-group=\"" + groupOne.getId() + "\"")));
        mockMvc.perform(post("/admin/matches/save").param("matchdayId", matchday.getId().toString())
                        .param("homeTeamId", replaced.getId().toString()).param("awayTeamId", stranger.getId().toString()))
                .andExpect(flash().attribute("errorMessage",
                        "Test_MGO plays in Test Group 1 and Test_MGS in Test Group 2. A match needs two teams of one group"));
        assertThat(matchRepository.findByMatchdayId(matchday.getId())).isEmpty();
    }

    @Test
    void givenScoredMatchOnTheWrongMatchday_whenMoved_thenLegsAndScoreFollow() throws Exception {
        // given
        var wrong = matchdayRepository.save(new Matchday(regular, "Test_MG Wrong", 1));
        var right = matchdayRepository.save(new Matchday(regular, "Test_MG Right", 2));
        var match = testHelper.createMatch(wrong, replaced, opponent);
        match.setHomeScore(60);
        match.setAwayScore(40);
        matchRepository.save(match);
        var race = testHelper.createRace(wrong, match);

        // when
        mockMvc.perform(post("/admin/matches/{id}/move", match.getId()).param("matchdayId", right.getId().toString()))
                .andExpect(flash().attribute("successMessage", "Match moved to Test_MG Right"));

        // then
        var moved = matchRepository.findById(match.getId()).orElseThrow();
        assertThat(moved.getMatchday().getId()).isEqualTo(right.getId());
        assertThat(moved.getHomeScore()).isEqualTo(60);
        assertThat(raceRepository.findById(race.getId()).orElseThrow().getMatchday().getId()).as("leg").isEqualTo(right.getId());
    }

    @Test
    void givenTargetMatchdayWithTheSamePairing_whenMatchMoved_thenRejected() throws Exception {
        // given
        var from = matchdayRepository.save(new Matchday(regular, "Test_MG From", 1));
        var to = matchdayRepository.save(new Matchday(regular, "Test_MG To", 2));
        var match = testHelper.createMatch(from, replaced, opponent);
        testHelper.createMatch(to, opponent, replaced);

        // when / then
        mockMvc.perform(post("/admin/matches/{id}/move", match.getId()).param("matchdayId", to.getId().toString()))
                .andExpect(flash().attribute("errorMessage", "Test_MG To already has this match"));
        assertThat(matchRepository.findById(match.getId()).orElseThrow().getMatchday().getId()).isEqualTo(from.getId());
    }

    @Test
    void givenDriverWhoFieldsForASisterTeamThere_whenMatchMoved_thenRejected() throws Exception {
        // given
        var sister = testHelper.createSubTeam("Test Manual Sister", "Test_MGO 2", replaced);
        var from = matchdayRepository.save(new Matchday(regular, "Test_MG From", 1));
        var to = matchdayRepository.save(new Matchday(regular, "Test_MG To", 2));
        var match = testHelper.createMatch(from, replaced, opponent);
        var driver = testHelper.createDriver("Test_MG_Both", "Test Manual Both");
        raceLineupRepository.save(new org.ctc.domain.model.RaceLineup(testHelper.createRace(from, match), driver, replaced));
        raceLineupRepository.save(new org.ctc.domain.model.RaceLineup(
                testHelper.createRace(to, testHelper.createMatch(to, sister, null)), driver, sister));

        // when / then
        mockMvc.perform(post("/admin/matches/{id}/move", match.getId()).param("matchdayId", to.getId().toString()))
                .andExpect(flash().attribute("errorMessage", "Test_MG_Both already drives for Test_MGO 2 on Test_MG To"));
    }

    @Test
    void givenMatchWithADiscordChannel_whenMoved_thenRejected() throws Exception {
        // given
        var from = matchdayRepository.save(new Matchday(regular, "Test_MG From", 1));
        var to = matchdayRepository.save(new Matchday(regular, "Test_MG To", 2));
        var match = testHelper.createMatch(from, replaced, opponent);
        match.setDiscordChannelId("123");
        matchRepository.save(match);

        // when / then
        mockMvc.perform(post("/admin/matches/{id}/move", match.getId()).param("matchdayId", to.getId().toString()))
                .andExpect(flash().attribute("errorMessage", "The match has a Discord channel named after its matchday"));
    }

    @Test
    void givenATeamWithoutAGroup_whenPlacedAwayFromItsOpponent_thenRejected() {
        // given
        var placeless = testHelper.createTeam("Test Manual Placeless", "Test_MGP");
        season.addTeam(placeless);
        seasonRepository.save(season);
        var matchday = matchdayRepository.save(new Matchday(regular, "Test_MG MD", 1));
        testHelper.createMatch(matchday, placeless, opponent);

        // when / then
        assertThatThrownBy(() -> seasonPhaseService.assignTeamsToPhase(regular.getId(), java.util.List.of(
                new SeasonPhaseService.Assignment(successor.getId(), true, groupOne.getId()),
                new SeasonPhaseService.Assignment(opponent.getId(), true, groupOne.getId()),
                new SeasonPhaseService.Assignment(placeless.getId(), true, groupTwo.getId()))))
                .hasMessage("Test_MGP has 1 match against teams of another group. Move its opponents too, or delete these matches first");
    }

    @Test
    void givenGroupsWithAMatchday_whenChangedToSwiss_thenRejected() {
        // given
        matchdayRepository.save(new Matchday(regular, "Test_MG MD", 1));

        // when / then
        assertThatThrownBy(() -> seasonPhaseService.update(regular.getId(), PhaseLayout.GROUPS, SeasonFormat.SWISS, null, null,
                null, null, null, 1, null, null, null, null))
                .hasMessageStartingWith("This phase with groups has 1 matchdays. Swiss groups keep their own rounds");
    }

    private Team teamInGroupTwo() {
        var team = testHelper.createTeam("Test Manual Stranger", "Test_MGS");
        season.addTeam(team);
        seasonRepository.save(season);
        var place = new PhaseTeam(regular, team);
        place.setGroup(groupTwo);
        phaseTeamRepository.save(place);
        return team;
    }

    @Test
    void givenDriverRegisteredForTheParentTeam_whenSubTeamLineupOpened_thenTheDriverIsOffered() throws Exception {
        // given
        var parent = testHelper.createTeam("Test Manual Parent", "Test_MGP");
        var subTeam = testHelper.createSubTeam("Test Manual Parent 1", "Test_MGP 1", parent);
        season.addTeam(parent);
        season.addTeam(subTeam);
        seasonRepository.save(season);
        var driver = testHelper.createDriver("Test_MG_Parent", "Test Manual Parent Driver");
        testHelper.createSeasonDriver(season, driver, parent);
        var matchday = matchdayRepository.save(new Matchday(regular, "Test_MG Parent", 1));
        var race = testHelper.createRace(matchday, testHelper.createMatch(matchday, subTeam, opponent));

        // when / then
        mockMvc.perform(get("/admin/races/{id}/lineup", race.getId()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"driver_" + driver.getId() + "\"")));
    }

    @Test
    void givenNoSeasonPreselected_whenMatchdayFormOpened_thenOnlyTheSeasonIsAsked() throws Exception {
        // when / then
        mockMvc.perform(get("/admin/matchdays/new"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"seasonSelect\"")))
                .andExpect(content().string(not(containsString("id=\"groupId\""))));
    }

    @Test
    void givenPlayoffMatchday_whenEdited_thenNoGroupIsAskedAndTheLabelIsSaved() throws Exception {
        // given
        var playoff = testHelper.createPlayoffInPhase(season, "Test_MG Playoff", 2);
        var matchday = matchdayRepository.save(new Matchday(playoff.getPhase(), "Test_MG Semi", 100));

        // when
        mockMvc.perform(get("/admin/matchdays/{id}/edit", matchday.getId()))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("id=\"groupId\""))));
        saveMatchday("Test_MG Final", matchday.getId(), null).andExpect(status().is3xxRedirection());

        // then
        assertThat(matchdayRepository.findById(matchday.getId()).orElseThrow().getLabel()).isEqualTo("Test_MG Final");
    }

    @Test
    void givenTwoSubTeamsInOneRace_whenLineupOpened_thenAParentDriverIsOfferedOnceForBoth() throws Exception {
        // given
        var parent = testHelper.createTeam("Test Manual Derby", "Test_MGD");
        var first = testHelper.createSubTeam("Test Manual Derby 1", "Test_MGD 1", parent);
        var second = testHelper.createSubTeam("Test Manual Derby 2", "Test_MGD 2", parent);
        season.addTeam(parent);
        season.addTeam(first);
        season.addTeam(second);
        seasonRepository.save(season);
        var driver = testHelper.createDriver("Test_MG_Derby", "Test Manual Derby Driver");
        testHelper.createSeasonDriver(season, driver, parent);
        var matchday = matchdayRepository.save(new Matchday(regular, "Test_MG Derby", 1));
        var race = testHelper.createRace(matchday, testHelper.createMatch(matchday, first, second));

        // when
        var html = mockMvc.perform(get("/admin/races/{id}/lineup", race.getId()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        // then
        var select = Jsoup.parse(html).select("[name=driver_" + driver.getId() + "]");
        assertThat(select).hasSize(1);
        assertThat(select.select("option").eachText()).contains("Test_MGD 1", "Test_MGD 2");
    }

    @Test
    void givenParentAgainstItsSubTeam_whenLineupOpened_thenAParentDriverIsOfferedOnce() throws Exception {
        // given
        var parent = testHelper.createTeam("Test Manual Family", "Test_MGF");
        var subTeam = testHelper.createSubTeam("Test Manual Family 1", "Test_MGF 1", parent);
        season.addTeam(parent);
        season.addTeam(subTeam);
        seasonRepository.save(season);
        var driver = testHelper.createDriver("Test_MG_Family", "Test Manual Family Driver");
        testHelper.createSeasonDriver(season, driver, parent);
        var matchday = matchdayRepository.save(new Matchday(regular, "Test_MG Family", 1));
        var race = testHelper.createRace(matchday, testHelper.createMatch(matchday, subTeam, parent));

        // when
        var html = mockMvc.perform(get("/admin/races/{id}/lineup", race.getId()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        // then
        assertThat(Jsoup.parse(html).select("[name=driver_" + driver.getId() + "]")).hasSize(1);
    }

    @Test
    void givenRaceWithoutLineup_whenResultsOpened_thenThePageLinksToTheLineupUntilOneIsSaved() throws Exception {
        // given
        var driver = testHelper.createDriver("Test_MG_Hint", "Test Manual Hint Driver");
        testHelper.createSeasonDriver(season, driver, opponent);
        var matchday = matchdayRepository.save(new Matchday(regular, "Test_MG Hint", 1));
        var race = testHelper.createRace(matchday, testHelper.createMatch(matchday, replaced, opponent));

        // when / then
        mockMvc.perform(get("/admin/races/{id}/results", race.getId()))
                .andExpect(content().string(containsString("data-testid=\"lineup-missing\"")));
        mockMvc.perform(post("/admin/races/{id}/lineup", race.getId())
                .param("driver_" + driver.getId(), opponent.getId().toString()));
        mockMvc.perform(get("/admin/races/{id}/results", race.getId()))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("data-testid=\"lineup-missing\""))));
    }

    private ResultActions saveMatchday(String label, UUID id, UUID groupId) throws Exception {
        var request = post("/admin/matchdays/save").param("label", label).param("sortIndex", "1")
                .param("seasonId", season.getId().toString());
        if (id != null) request.param("id", id.toString());
        if (groupId != null) request.param("groupId", groupId.toString());
        return mockMvc.perform(request);
    }

    private Matchday onlyMatchday() {
        var matchdays = matchdayRepository.findByPhaseIdOrderBySortIndexAsc(regular.getId());
        assertThat(matchdays).hasSize(1);
        return matchdays.getFirst();
    }
}
