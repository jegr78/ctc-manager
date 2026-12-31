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
import java.util.Locale;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.LineupPayload;
import org.ctc.domain.model.LineupStatus;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.RosterRequest;
import org.ctc.domain.model.RosterRequestKind;
import org.ctc.domain.model.RosterRequestStatus;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.*;
import org.ctc.domain.service.PickSessionEpoch;
import org.ctc.domain.service.PlayoffSeedingService;
import org.ctc.domain.service.PlayoffService;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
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
    @Autowired SeasonDriverRepository seasonDrivers;
    @Autowired LineupSubmissionRepository submissions;
    @Autowired PickSessionEpoch epoch;
    @Autowired org.ctc.domain.service.LineupSubmissionService lineupSubmissions;
    @Autowired LineupSubmissionRevisionRepository revisions;
    TestHelper.SeasonFixture fixture;
    @Autowired PlayoffRepository playoffs;
    @Autowired PlayoffMatchupRepository matchups;
    @Autowired LineupWindowEventRepository windows;
    @Autowired RosterRequestRepository rosterRequests;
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
            rosterRequests.deleteAll(rosterRequests.findBySeasonId(fixture.season().getId()));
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

    @Test
    void givenDriversRegisteredElsewhere_whenOpeningTheLineup_thenOfferOneUncheckedMovePerDriver() throws Exception {
        // given
        String home = fixture.homeTeam().getShortName(), away = fixture.awayTeam().getShortName();
        var selected = driver(fixture.awayTeam());
        var suggested = driver(fixture.awayTeam());
        var own = driver(fixture.homeTeam());
        correct(known(driverIds.getFirst()), known(selected), LineupPayload.Entry.proposal(suggested.getPsnId() + "x", null),
                LineupPayload.Entry.proposal(own.getPsnId() + "x", null));
        // when
        var page = page(get(detail()));
        // then
        assertThat(moves(page)).as("one choice per driver of another team, none for the own ones").containsExactly(
                "Move " + selected.getPsnId() + " from " + away + " to " + home + ". Both teams and the driver agreed.",
                "Move " + suggested.getPsnId() + " from " + away + " to " + home + ". Both teams and the driver agreed. Only if you link him.");
        assertThat(page.select("input[name^=moves]").eachAttr("name")).containsExactly(move(selected), move(suggested));
        assertThat(page.select("input[name^=moves]").eachAttr("value")).as("the team the page names").containsOnly(fixture.awayTeam().getId().toString());
        assertThat(page.select("#lineup-apply").text()).contains("A driver of another team is only applied with a confirmed move.");
        assertThat(page.select("input[name^=moves][checked]")).as("nothing is confirmed in advance").isEmpty();
        assertThat(page.select("[data-testid=lineup-refusals]")).isEmpty();
        assertThat(page.select("#lineup-status").text()).as("the hint stays").contains(selected.getPsnId() + " is registered for " + away);
    }

    @Test
    void givenDriversWhoRacedForAnotherTeam_whenOpeningTheLineup_thenShowTheRefusalInsteadOfAMove() throws Exception {
        // given
        String away = fixture.awayTeam().getShortName();
        var selected = driver(fixture.awayTeam());
        var suggested = driver(fixture.awayTeam());
        correct(known(selected), LineupPayload.Entry.proposal(suggested.getPsnId() + "x", null));
        scoreElsewhere(selected, suggested);
        String refusal = " already raced for " + away + " this season and cannot race for another team. The only option is a guest start in the race lineup.";
        // when
        var page = page(get(detail()));
        // then
        assertThat(moves(page)).isEmpty();
        assertThat(page.select("[data-testid=lineup-refusals] li").eachText()).containsExactly(selected.getPsnId() + refusal,
                suggested.getPsnId() + refusal + " Only if you link him.");
    }

    @Test
    void givenARefusedApply_whenTheFormReturns_thenKeepTheLinkButNoConfirmedMove() throws Exception {
        // given
        String home = fixture.homeTeam().getShortName();
        var selected = driver(fixture.awayTeam());
        var suggested = driver(fixture.awayTeam());
        var proposal = suggested.getPsnId() + "x";
        correct(known(selected), LineupPayload.Entry.proposal(proposal, null));
        // when
        var page = page(applyRequest().param("links[" + proposal.toLowerCase(Locale.ROOT) + "]", suggested.getId().toString())
                .param(move(selected), fixture.awayTeam().getId().toString()));
        // then
        assertThat(page.select("#lineup-apply [role=alert]").text()).contains("Confirm that " + suggested.getPsnId() + " moves from "
                + fixture.awayTeam().getShortName() + " to " + home);
        assertThat(page.select("#link-0 option[selected]").eachAttr("value")).containsExactly(suggested.getId().toString());
        assertThat(page.select("input[name^=moves]")).hasSize(2);
        assertThat(page.select("input[name^=moves][checked]")).as("every move is confirmed anew").isEmpty();
        assertThat(raceLineups.findByRaceId(fixture.race().getId())).isEmpty();
    }

    @Test
    void givenAConfirmedMove_whenApplying_thenNameItAndOfferItNoMore() throws Exception {
        // given
        var selected = driver(fixture.awayTeam());
        correct(known(selected));
        // when
        mvc.perform(applyRequest().param(move(selected), fixture.awayTeam().getId().toString())).andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("successMessage", "Lineup applied to the race lineup. Publication remains separate. Note: "
                        + selected.getPsnId() + " moved from " + fixture.awayTeam().getShortName() + " to " + fixture.homeTeam().getShortName() + "."));
        // then
        assertThat(moves(page(get(detail())))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void givenADriverRegisteredForAThirdTeamSince_whenSubmittingTheOldChoice_thenRefuseAndOfferTheNewMove(boolean linked) throws Exception {
        // given
        String home = fixture.homeTeam().getShortName();
        var driver = driver(fixture.awayTeam());
        var proposal = driver.getPsnId() + "x";
        correct(LineupPayload.Entry.proposal("Test_Unsaved", null), linked ? LineupPayload.Entry.proposal(proposal, null) : known(driver));
        var box = page(get(detail())).select("input[name^=moves]");
        var request = applyRequest().param(box.attr("name"), box.attr("value"));
        if (linked) request.param("links[" + proposal.toLowerCase(Locale.ROOT) + "]", driver.getId().toString());
        var third = registerForAThirdTeam(driver);
        // when
        var page = page(request);
        // then
        assertThat(page.select("#lineup-apply [role=alert]").text())
                .contains("Confirm that " + driver.getPsnId() + " moves from " + third.getShortName() + " to " + home);
        assertThat(moves(page)).containsExactly("Move " + driver.getPsnId() + " from " + third.getShortName() + " to " + home
                + ". Both teams and the driver agreed." + (linked ? " Only if you link him." : ""));
        assertThat(page.select("input[name^=moves]").eachAttr("value")).containsExactly(third.getId().toString());
        assertThat(page.select("input[name^=moves][checked]")).as("the new move is not confirmed").isEmpty();
        assertThat(raceLineups.findByRaceId(fixture.race().getId())).as("rows").isEmpty();
        assertThat(drivers.findByPsnIdIgnoreCase("Test_Unsaved")).as("proposed driver").isEmpty();
        assertThat(registeredTeam(driver)).as("registration").isEqualTo(third.getId());
    }

    @ParameterizedTest
    @CsvSource({"moves[DRIVER],''", "moves[DRIVER],'   '", "moves[DRIVER],nonsense", "moves[DRIVER],UNKNOWN", "moves[DRIVER],DRIVER",
            "moves[UNKNOWN],TEAM", "moves[nonsense],TEAM", "moves[],TEAM", "moves[DRIVER,TEAM", "moves,DRIVER", "moves,''"})
    void givenAChoiceWithoutAValidTeam_whenApplying_thenShowTheFormAndStoreNothing(String name, String value) throws Exception {
        // given
        var driver = driver(fixture.awayTeam());
        correct(known(driver));
        // when
        var page = page(applyRequest().param(ids(name, driver), ids(value, driver)));
        // then
        assertThat(page.select("#lineup-apply [role=alert]").text()).contains("The lineup was not applied.");
        assertThat(moves(page)).hasSize(1);
        assertThat(page.select("input[name^=moves][checked]")).isEmpty();
        assertThat(raceLineups.findByRaceId(fixture.race().getId())).isEmpty();
        assertThat(registeredTeam(driver)).isEqualTo(fixture.awayTeam().getId());
    }

    private String ids(String text, Driver driver) {
        return text.replace("DRIVER", driver.getId().toString()).replace("TEAM", fixture.awayTeam().getId().toString())
                .replace("UNKNOWN", UUID.randomUUID().toString());
    }

    private static String move(Driver driver) { return "moves[" + driver.getId() + "]"; }

    @Test
    void givenADriverOfAnotherOrganisationInTheRevision_whenCorrecting_thenTheFormKeepsHim() throws Exception {
        // given
        var driver = driver(fixture.awayTeam());
        correct(known(driver));
        scoreElsewhere(driver);
        // when
        var page = page(get(detail()));
        // then
        assertThat(page.select("#correction-driver-0 option[selected]").eachAttr("value")).containsExactly(driver.getId().toString());
    }

    @Test
    void givenAFormerDriverInTheRevision_whenCorrecting_thenTheFormKeepsHim() throws Exception {
        // given
        var former = driver(fixture.homeTeam());
        correct(known(former));
        tx.executeWithoutResult(status -> seasonDrivers.findBySeasonIdAndDriverId(fixture.season().getId(), former.getId())
                .orElseThrow().setInRoster(false));
        // when
        var page = page(get(detail()));
        // then
        assertThat(page.select("#correction-driver-0 option[selected]").eachAttr("value")).containsExactly(former.getId().toString());
    }

    @Test
    void givenRejectedRosterRequests_whenOpeningTheLineup_thenNameThoseWithoutALaterApproval() throws Exception {
        // given
        var known = driver(fixture.homeTeam());
        var approvedLater = driver(fixture.homeTeam());
        var removalOnly = driver(fixture.homeTeam());
        var ofAnotherTeam = driver(fixture.homeTeam());
        request(fixture.homeTeam(), RosterRequestKind.ADD, known, null, RosterRequestStatus.APPROVED, 1);
        request(fixture.homeTeam(), RosterRequestKind.ADD, known, null, RosterRequestStatus.REJECTED, 2);
        request(fixture.homeTeam(), RosterRequestKind.BRING_BACK, known, null, RosterRequestStatus.WITHDRAWN, 3);
        request(fixture.homeTeam(), RosterRequestKind.ADD, null, "Test_Rookie", RosterRequestStatus.REJECTED, 4);
        request(fixture.homeTeam(), RosterRequestKind.ADD, approvedLater, null, RosterRequestStatus.REJECTED, 5);
        request(fixture.homeTeam(), RosterRequestKind.ADD, approvedLater, null, RosterRequestStatus.APPROVED, 6);
        request(fixture.homeTeam(), RosterRequestKind.REMOVE, removalOnly, null, RosterRequestStatus.REJECTED, 7);
        request(fixture.awayTeam(), RosterRequestKind.ADD, ofAnotherTeam, null, RosterRequestStatus.REJECTED, 8);
        correct(known(known), known(approvedLater), known(removalOnly), known(ofAnotherTeam), LineupPayload.Entry.proposal("test_rookie", null));
        // when
        var page = page(get(detail()));
        // then
        assertThat(page.select("[data-testid=lineup-rejected-requests] li").eachText()).containsExactly(
                known.getPsnId() + ": roster request rejected on 2027-02-02: Test <reason> 2",
                "test_rookie: roster request rejected on 2027-02-04: Test <reason> 4");
        assertThat(page.select("#lineup-apply button[type=submit]")).as("it does not block").hasSize(1);
    }

    private void request(Team team, RosterRequestKind kind, Driver driver, String psnId, RosterRequestStatus status, int day) {
        var request = new RosterRequest();
        request.setSeason(fixture.season());
        request.setTeam(team);
        request.setKind(kind);
        request.setDriver(driver);
        request.setPsnId(psnId);
        request.setBatchId(UUID.randomUUID());
        request.setChannelId("200000000000000031");
        request.setSubmittedBy("300000000000000031");
        request.setSubmittedAt(Instant.parse("2027-01-31T18:00:00Z"));
        request.setStatus(status);
        request.setDecidedBy("300000000000000031");
        request.setDecidedAt(Instant.parse("2027-02-0" + day + "T18:00:00Z"));
        if (status == RosterRequestStatus.REJECTED) request.setReason("Test <reason> " + day);
        rosterRequests.save(request);
    }

    private UUID registeredTeam(Driver driver) {
        return seasonDrivers.findBySeasonIdAndDriverId(fixture.season().getId(), driver.getId()).orElseThrow().getTeam().getId();
    }

    private Team registerForAThirdTeam(Driver driver) {
        return tx.execute(status -> {
            var third = thirdTeam();
            seasonDrivers.findBySeasonIdAndDriverId(fixture.season().getId(), driver.getId()).orElseThrow().setTeam(third);
            return third;
        });
    }

    private Team thirdTeam() {
        var third = helper.createTeam("Test lineup third " + fixture.homeTeam().getShortName(), "TLT" + UUID.randomUUID().toString().substring(0, 6));
        extraTeams.add(third.getId());
        seasons.findById(fixture.season().getId()).orElseThrow().addTeam(third);
        return third;
    }

    private String detail() { return "/admin/matchday-lineups/" + fixture.race().getId() + "/" + fixture.homeTeam().getId(); }

    private MockHttpServletRequestBuilder applyRequest() {
        return post(detail() + "/apply").param("expectedVersion", "1").param("revisionNumber", "1").param("expectedGeneration", epoch.managementGeneration());
    }

    private Document page(MockHttpServletRequestBuilder request) throws Exception {
        return Jsoup.parse(mvc.perform(request).andExpect(status().isOk()).andExpect(view().name("admin/matchday-lineup-detail"))
                .andReturn().getResponse().getContentAsString());
    }

    private static List<String> moves(Document page) {
        return page.select("input[name^=moves]").stream().map(box -> page.select("label[for=" + box.id() + "]").text()).toList();
    }

    private Driver driver(Team team) {
        return tx.execute(status -> {
            String psnId = "TLC" + UUID.randomUUID().toString().substring(24);
            var driver = helper.createDriver(psnId, psnId);
            driverIds.add(driver.getId());
            helper.createSeasonDriver(fixture.season(), driver, team);
            return driver;
        });
    }

    private void correct(LineupPayload.Entry... entries) {
        lineupSubmissions.correct(fixture.race().getId(), fixture.homeTeam().getId(), 0, UUID.randomUUID(),
                new org.ctc.domain.picks.ManagementPickActor("test-manager"), new LineupPayload(6, List.of(entries)), "Team e-mail");
    }

    private static LineupPayload.Entry known(UUID driver) { return new LineupPayload.Entry(driver, driver.toString(), null); }

    private static LineupPayload.Entry known(Driver driver) { return known(driver.getId()); }

    private void scoreElsewhere(Driver... scorers) {
        tx.executeWithoutResult(status -> {
            var season = seasons.findById(fixture.season().getId()).orElseThrow();
            var third = thirdTeam();
            var day = helper.createMatchday(season, "Test lineup other MD", 2);
            var away = teams.findById(fixture.awayTeam().getId()).orElseThrow();
            var race = helper.createRace(day, helper.createMatch(day, away, third));
            for (int i = 0; i < scorers.length; i++) {
                var driver = drivers.findById(scorers[i].getId()).orElseThrow();
                raceLineups.save(new RaceLineup(race, driver, away));
                race.getResults().add(new RaceResult(race, driver, i + 1, i + 1, false));
            }
        });
    }
}
