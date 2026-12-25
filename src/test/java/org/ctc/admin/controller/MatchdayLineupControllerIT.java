package org.ctc.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.LineupStatus;
import org.ctc.domain.repository.*;
import org.ctc.domain.service.PickSessionEpoch;
import org.ctc.domain.service.PlayoffSeedingService;
import org.ctc.domain.service.PlayoffService;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@AutoConfigureMockMvc
@Tag("integration")
class MatchdayLineupControllerIT {
    @Autowired MockMvc mvc;
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    @Autowired SeasonRepository seasons;
    @Autowired TeamRepository teams;
    @Autowired DriverRepository drivers;
    @Autowired RaceLineupRepository raceLineups;
    @Autowired LineupSubmissionRepository submissions;
    @Autowired PickSessionEpoch epoch;
    @Autowired org.ctc.domain.service.LineupSubmissionService lineupSubmissions;
    @Autowired LineupSubmissionRevisionRepository revisions;
    TestHelper.SeasonFixture fixture;
    @Autowired PlayoffRepository playoffs;
    @Autowired PlayoffMatchupRepository matchups;
    @Autowired LineupWindowEventRepository windows;
    @Autowired PlayoffService playoffService;
    @Autowired PlayoffSeedingService seeding;
    final List<UUID> driverIds = new ArrayList<>();
    final List<UUID> extraTeams = new ArrayList<>();

    @BeforeEach
    void setUp() {
        // given
        tx.executeWithoutResult(status -> {
            fixture = helper.createFullSeasonFixture("TLC" + UUID.randomUUID().toString().substring(0, 6));
            fixture.race().setDateTime(Instant.parse("2035-02-01T19:00:00Z"));
            for (int i = 0; i < 6; i++) {
                var driver = helper.createDriver("TLC_D" + i + fixture.homeTeam().getShortName(), "TLC driver " + i);
                driverIds.add(driver.getId());
                helper.createSeasonDriver(fixture.season(), driver, fixture.homeTeam());
            }
        });
    }

    @AfterEach
    void cleanUp() {
        tx.executeWithoutResult(status -> {
            raceLineups.deleteAll(raceLineups.findByRaceId(fixture.race().getId()));
            helper.deleteSeasonCascade(seasons.findById(fixture.season().getId()).orElseThrow());
            seasons.flush();
            drivers.deleteAllById(driverIds);
            teams.deleteAllById(extraTeams);
            teams.deleteAllById(List.of(fixture.homeTeam().getId(), fixture.awayTeam().getId()));
        });
    }

    @Test
    void givenUnsubmittedLeg_whenOpeningOverview_thenListBothTeamsAsMissing() throws Exception {
        // when / then
        mvc.perform(get("/admin/matchday-lineups").param("seasonId", fixture.season().getId().toString()))
                .andExpect(status().isOk()).andExpect(view().name("admin/matchday-lineups"))
                .andExpect(content().string(containsString(fixture.homeTeam().getShortName() + " vs " + fixture.awayTeam().getShortName() + " (home)")))
                .andExpect(content().string(containsString(fixture.awayTeam().getShortName() + " vs " + fixture.homeTeam().getShortName() + " (away)")))
                .andExpect(content().string(containsString("Opens when the settings for this race are published")));
    }

    @Test
    void givenManagementCorrection_whenApplying_thenWriteTeamRowsAndShowAppliedRevision() throws Exception {
        // given
        String detail = "/admin/matchday-lineups/" + fixture.race().getId() + "/" + fixture.homeTeam().getId();
        var correction = post(detail + "/correction").param("expectedVersion", "0").param("expectedGeneration", epoch.managementGeneration())
                .param("requestId", UUID.randomUUID().toString()).param("reason", "Lineup sent by e-mail");
        for (int i = 0; i < driverIds.size(); i++) correction.param("drivers[" + i + "]", driverIds.get(i).toString());
        mvc.perform(correction).andExpect(status().is3xxRedirection()).andExpect(redirectedUrl(detail));
        // when
        mvc.perform(post(detail + "/apply").param("expectedVersion", "1").param("revisionNumber", "1")
                        .param("expectedGeneration", epoch.managementGeneration()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("successMessage", "Lineup applied to the race lineup. Publication remains separate."));
        // then
        assertThat(raceLineups.findByRaceId(fixture.race().getId())).hasSize(6);
        assertThat(submissions.findByRaceIdAndTeamId(fixture.race().getId(), fixture.homeTeam().getId()).orElseThrow().status())
                .isEqualTo(LineupStatus.APPLIED);
        mvc.perform(get(detail)).andExpect(status().isOk())
                .andExpect(content().string(containsString("Revision 1 (applied)")))
                .andExpect(content().string(containsString("Reason: Lineup sent by e-mail")));
    }

    @Test
    void givenStaleVersion_whenApplying_thenRenderTheErrorWithoutWriting() throws Exception {
        // given
        String detail = "/admin/matchday-lineups/" + fixture.race().getId() + "/" + fixture.homeTeam().getId();
        var correction = post(detail + "/correction").param("expectedVersion", "0").param("expectedGeneration", epoch.managementGeneration())
                .param("requestId", UUID.randomUUID().toString()).param("reason", "Phone call").param("drivers[0]", driverIds.getFirst().toString());
        mvc.perform(correction).andExpect(status().is3xxRedirection());
        // when / then
        mvc.perform(post(detail + "/apply").param("expectedVersion", "0").param("revisionNumber", "1").param("expectedGeneration", epoch.managementGeneration()))
                .andExpect(status().isOk()).andExpect(view().name("admin/matchday-lineup-detail"))
                .andExpect(content().string(containsString("The lineup submission changed; reload its current version")));
        assertThat(raceLineups.findByRaceId(fixture.race().getId())).isEmpty();
    }

    @Test
    void givenWindowDecision_whenOpeningLeg_thenRecordReasonAndOpenTheTeamWindow() throws Exception {
        // given
        String detail = "/admin/matchday-lineups/" + fixture.race().getId() + "/" + fixture.awayTeam().getId();
        // when
        mvc.perform(post(detail + "/window").param("kind", "OPEN").param("expectedSequence", "0")
                        .param("expectedGeneration", epoch.managementGeneration()).param("reason", "Settings posted manually"))
                .andExpect(status().is3xxRedirection()).andExpect(flash().attribute("successMessage", "Lineups opened for this race until its deadline."));
        // then
        mvc.perform(get(detail)).andExpect(status().isOk())
                .andExpect(content().string(containsString("Opened by development-manager: Settings posted manually")))
                .andExpect(content().string(containsString("Open until the deadline")));
        mvc.perform(post(detail + "/window").param("kind", "CLOSE").param("expectedSequence", "0")
                        .param("expectedGeneration", epoch.managementGeneration()).param("reason", "Stale form"))
                .andExpect(status().isOk()).andExpect(content().string(containsString("The lineup window changed; reload before deciding")));
    }

    @Test
    void givenLegWaitingForItsFirstTeam_whenDecidingTheWindow_thenRejectAndLetTheSemiFinalAdvance() throws Exception {
        // given
        var home = fixture.homeTeam().getId();
        var away = fixture.awayTeam().getId();
        UUID finalist = tx.execute(status -> {
            var team = helper.createTeam("Test lineup finalist " + fixture.homeTeam().getShortName(), "TLF" + UUID.randomUUID().toString().substring(0, 6));
            seasons.findById(fixture.season().getId()).orElseThrow().addTeam(team);
            return team.getId();
        });
        extraTeams.add(finalist);
        var playoff = playoffService.createPlayoff(fixture.season().getId(), "Test lineup playoff", 4).getId();
        List<UUID> bracket = tx.execute(status -> playoffs.findById(playoff).orElseThrow().getRounds().stream()
                .sorted(Comparator.comparingInt(round -> round.getRoundIndex()))
                .flatMap(round -> round.getMatchups().stream().sorted(Comparator.comparingInt(matchup -> matchup.getBracketPosition())))
                .map(matchup -> matchup.getId()).toList());
        UUID semiFinal = bracket.get(0);
        UUID finale = bracket.get(2);
        seeding.seedTeam(semiFinal, home, 1);
        seeding.seedTeam(semiFinal, away, 2);
        seeding.seedTeam(bracket.get(1), finalist, 1);
        playoffService.declareBye(bracket.get(1));
        playoffService.declareWalkover(semiFinal, away, "Did not start");
        UUID leg = playoffService.addRaceToMatchup(finale, null, null, Instant.parse("2035-03-01T19:00:00Z")).getId();
        String detail = "/admin/matchday-lineups/" + leg + "/" + finalist;
        mvc.perform(get(detail)).andExpect(status().isOk()).andExpect(content().string(containsString("Save window decision")));
        playoffService.reopen(semiFinal, "Wrong team recorded");
        // when / then
        mvc.perform(get(detail)).andExpect(status().isOk())
                .andExpect(content().string(containsString("vs TBD (away)")))
                .andExpect(content().string(not(containsString("Save window decision"))));
        mvc.perform(post(detail + "/window").param("kind", "OPEN").param("expectedSequence", "0")
                        .param("expectedGeneration", epoch.managementGeneration()).param("reason", "Open early"))
                .andExpect(status().isOk()).andExpect(content().string(containsString("This race still waits for a team")));
        assertThat(windows.existsByRaceId(leg)).as("no permanent decision protects the incomplete leg").isFalse();
        playoffService.declareWalkover(semiFinal, away, "Did not start");
        assertThat(tx.<UUID>execute(status -> matchups.findById(finale).orElseThrow().getTeam1().getId()))
                .as("the semi-final advances its winner again").isEqualTo(home);
    }

    @Test
    void givenProposedDriver_whenCorrecting_thenKeepItUnlessManagementUnchecksIt() throws Exception {
        // given
        String detail = "/admin/matchday-lineups/" + fixture.race().getId() + "/" + fixture.homeTeam().getId();
        var entries = new ArrayList<org.ctc.domain.model.LineupPayload.Entry>();
        entries.add(new org.ctc.domain.model.LineupPayload.Entry(driverIds.getFirst(), "x", null));
        entries.add(org.ctc.domain.model.LineupPayload.Entry.proposal("Test_Rookie", "Rookie"));
        lineupSubmissions.correct(fixture.race().getId(), fixture.homeTeam().getId(), 0, UUID.randomUUID(),
                new org.ctc.domain.picks.ManagementPickActor("test-manager"), new org.ctc.domain.model.LineupPayload(6, entries), "Team e-mail");
        mvc.perform(get(detail)).andExpect(content().string(containsString("Keep Rookie (Test_Rookie)")));
        // when
        mvc.perform(post(detail + "/correction").param("expectedVersion", "1").param("expectedGeneration", epoch.managementGeneration())
                        .param("requestId", UUID.randomUUID().toString()).param("reason", "Swap driver")
                        .param("drivers[0]", driverIds.get(1).toString()).param("keptProposals", "test_rookie"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(post(detail + "/correction").param("expectedVersion", "2").param("expectedGeneration", epoch.managementGeneration())
                        .param("requestId", UUID.randomUUID().toString()).param("reason", "Rookie withdrawn")
                        .param("drivers[0]", driverIds.get(1).toString()))
                .andExpect(status().is3xxRedirection());
        // then
        tx.executeWithoutResult(status -> {
            var submission = submissions.findByRaceIdAndTeamId(fixture.race().getId(), fixture.homeTeam().getId()).orElseThrow();
            var history = revisions.findBySubmissionIdOrderByRevisionNumberDesc(submission.getId());
            assertThat(history.get(1).lineup().proposed()).as("a checked proposal stays").extracting(e -> e.psnId()).containsExactly("Test_Rookie");
            assertThat(history.get(0).lineup().proposed()).as("an unchecked proposal is removed").isEmpty();
        });
    }
}
