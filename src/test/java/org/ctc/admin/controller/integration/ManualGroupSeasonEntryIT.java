package org.ctc.admin.controller.integration;

import java.time.LocalDate;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.Season;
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
import static org.assertj.core.api.Assertions.tuple;
import static org.hamcrest.Matchers.containsString;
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
        saveMatchday("Test_MG Matchday 1", null, groupOne.getId()).andExpect(status().is3xxRedirection());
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
    void givenGroupSeason_whenMatchdaySavedWithoutGroup_thenFormAsksForTheGroup() throws Exception {
        saveMatchday("Test_MG No Group", null, null)
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Choose the group this matchday belongs to")))
                .andExpect(content().string(containsString(groupTwo.getId().toString())));
        assertThat(matchdayRepository.findByPhaseIdOrderBySortIndexAsc(regular.getId())).isEmpty();
    }

    @Test
    void givenMatchdayWithoutGroup_whenEdited_thenGroupCanBeAddedEvenWithMatches() throws Exception {
        // given
        var matchday = matchdayRepository.save(new Matchday(regular, "Test_MG Legacy", 1));
        matchday.getMatches().add(testHelper.createMatch(matchday, replaced, opponent));

        // when
        saveMatchday("Test_MG Legacy", matchday.getId(), groupOne.getId()).andExpect(status().is3xxRedirection());

        // then
        assertThat(onlyMatchday().getGroup().getId()).isEqualTo(groupOne.getId());
    }

    @Test
    void givenGroupMatchdayWithMatches_whenGroupChanged_thenRejected() throws Exception {
        // given
        saveMatchday("Test_MG Fixed", null, groupOne.getId());
        var matchday = onlyMatchday();
        matchday.getMatches().add(testHelper.createMatch(matchday, replaced, opponent));

        // when / then
        saveMatchday("Test_MG Fixed", matchday.getId(), groupTwo.getId())
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Delete them before changing the group")));
        assertThat(onlyMatchday().getGroup().getId()).isEqualTo(groupOne.getId());
    }

    @Test
    void givenGroupOfAnotherSeason_whenMatchdaySaved_thenRejected() throws Exception {
        saveMatchday("Test_MG Foreign", null, UUID.randomUUID())
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("The group does not belong to the phase of this matchday")));
        assertThat(matchdayRepository.findByPhaseIdOrderBySortIndexAsc(regular.getId())).isEmpty();
    }

    @Test
    void givenGroupSeason_whenCreatedInlineOnTheImportPage_thenRejectedInsteadOfLosingTheGroup() throws Exception {
        mockMvc.perform(post("/admin/matchdays/create-inline").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"seasonId\":\"" + season.getId() + "\",\"label\":\"Test_MG Inline\"}"))
                .andExpect(status().isBadRequest());
        assertThat(matchdayRepository.findByPhaseIdOrderBySortIndexAsc(regular.getId())).isEmpty();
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
