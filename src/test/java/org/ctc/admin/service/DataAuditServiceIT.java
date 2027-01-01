package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.ctc.admin.dto.DataAuditFinding.Category.PAIRING;
import static org.ctc.admin.dto.DataAuditFinding.Category.PHASE_GROUP;
import static org.ctc.admin.dto.DataAuditFinding.Category.PLAYOFF;
import static org.ctc.admin.dto.DataAuditFinding.Category.STALE_AGGREGATE;
import static org.ctc.admin.dto.DataAuditFinding.Category.SUCCESSION;
import static org.ctc.admin.dto.DataAuditFinding.Resolution.AMBIGUOUS;
import static org.ctc.admin.dto.DataAuditFinding.Resolution.RECONSTRUCTIBLE;
import static org.ctc.admin.dto.DataAuditFinding.Resolution.UNDETERMINABLE;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.ctc.TestHelper;
import org.ctc.admin.dto.DataAuditFinding;
import org.ctc.admin.dto.DataAuditFinding.Category;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RosterRequest;
import org.ctc.domain.model.RosterRequestKind;
import org.ctc.domain.model.RosterRequestStatus;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.SeasonFormat;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.SeasonTeamPerson;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TeamRole;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonPhaseGroupRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.service.DriverOrganisationRule;
import org.ctc.domain.service.PlayoffService;
import org.ctc.domain.service.RaceService;
import org.ctc.domain.service.SeasonPhaseService;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.hibernate.Session;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Builds synthetic inconsistent records directly through the repositories, past every service
 * check, and asserts that the audit reports each one with its resolution and changes nothing.
 */
@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class DataAuditServiceIT {
    @Test
    void givenMusicTrackWithoutItsFile_whenAuditing_thenReportItWithoutDeletingTheRow() {
        // given
        var track = new org.ctc.domain.model.MusicTrack();
        track.setTitle("Test_Audit music " + id); track.setArtist("Test artist");
        track.setFilePath("/uploads/music/" + id + "/missing.mp3"); track.setDurationSeconds(30);
        track = entityManager.merge(track);
        entityManager.flush(); entityManager.clear();
        // when
        var findings = dataAuditService.audit().findings(Category.MUSIC_LIBRARY);
        // then
        var trackId = track.getId();
        assertThat(findings).anySatisfy(finding -> {
            assertThat(finding.subject()).isEqualTo("Music Test_Audit music " + id);
            assertThat(finding.evidence()).contains(trackId.toString(), "missing.mp3");
        });
        assertThat(entityManager.find(org.ctc.domain.model.MusicTrack.class, trackId)).as("the audit changes nothing").isNotNull();
    }

    @Test
    void givenRecordedIncidentsWithOneNumberAndAForeignTeam_whenAuditing_thenReportThemByIdOnly() {
        // given
        var fixture = testHelper.createFullSeasonFixture("TAR" + id);
        var second = testHelper.createRace(fixture.matchday(), fixture.match());
        var stranger = testHelper.createTeam("Test_Audit stranger " + id, "TAS" + id);
        var consistent = recordedIncident(fixture.race(), 1, fixture.homeTeam());
        var repeated = recordedIncident(second, 1, null);
        var foreign = recordedIncident(second, 2, stranger);
        flushAndClear();
        // when
        var findings = dataAuditService.audit().findings(Category.INCIDENT_REPORTS);
        // then
        assertThat(findings).filteredOn(finding -> finding.subject().contains(repeated.toString()) || finding.subject().contains(foreign.toString())).hasSize(2)
                .allSatisfy(finding -> assertThat(finding.subject() + finding.evidence() + finding.correction()).doesNotContain("Private"));
        assertThat(findings).noneMatch(finding -> finding.subject().contains(consistent.toString()));
    }

    @Test
    void givenSubTeamBelowASubTeam_whenAuditing_thenReportOnlyTheLowestTeam() {
        // given
        var middle = testHelper.createSubTeam("Test_Audit middle " + id, "TAM" + id, alpha);
        var lowest = testHelper.createSubTeam("Test_Audit lowest " + id, "TAL" + id, middle);
        flushAndClear();
        // when
        var findings = dataAuditService.audit().findings(Category.TEAM_PARENTS);
        // then
        assertThat(findings).filteredOn(finding -> (finding.subject() + finding.evidence()).contains(id)).singleElement().satisfies(finding -> {
            assertThat(finding.subject()).contains(lowest.getId().toString());
            assertThat(finding.evidence()).contains("TAM" + id);
        });
        assertThat(entityManager.find(Team.class, lowest.getId()).getParentTeam().getId()).as("the audit changes nothing").isEqualTo(middle.getId());
    }

    @Test
    void givenSubTeamsWithAndWithoutTheLogoOfTheirParent_whenAuditing_thenReportOnlyTheOneWithout() {
        // given
        var parent = testHelper.createTeam("Test_Audit parent " + id, "TAP" + id);
        parent.setLogoUrl("/uploads/teams/test-audit.png");
        var without = testHelper.createSubTeam("Test_Audit without " + id, "TAW" + id, parent);
        var own = testHelper.createSubTeam("Test_Audit own " + id, "TAO" + id, parent);
        own.setLogoUrl("/uploads/teams/test-audit-own.png");
        for (var team : List.of(parent, without, own)) {
            team.setPrimaryColor("#112233");
            team.setSecondaryColor("#112233");
            team.setAccentColor("#112233");
            entityManager.merge(team);
        }
        flushAndClear();
        // when
        var findings = dataAuditService.audit().findings(Category.TEAM_PARENTS);
        // then
        assertThat(findings).filteredOn(finding -> (finding.subject() + finding.evidence()).contains(id)).singleElement()
                .satisfies(finding -> assertThat(finding.subject()).contains(without.getId().toString()));
    }

    @Test
    void givenSubTeamInASeasonWithoutItsParent_whenAuditing_thenReportItUnlessItWasReplaced() {
        // given
        var parent = testHelper.createTeam("Test_Audit parent " + id, "TAP" + id);
        alpha.setParentTeam(parent);
        bravo.setParentTeam(parent);
        var stored = entityManager.find(Season.class, season.getId());
        stored.findSeasonTeam(bravo).orElseThrow().setSuccessor(stored.findSeasonTeam(charlie).orElseThrow());
        flushAndClear();
        // when
        var findings = findings(Category.TEAM_PARENTS, season.getId());
        // then
        assertThat(findings).singleElement().satisfies(finding -> assertThat(finding.evidence()).contains(alpha.getShortName(), "TAP" + id));
    }

    @Test
    void givenPlacesOfAMainTeamAndItsSubTeam_whenAuditing_thenReportTheSeasonUnlessTheSubTeamWasReplaced() {
        // given
        bravo.setParentTeam(alpha);
        flushAndClear();
        // when / then
        assertThat(findings(Category.TEAM_PARENTS, season.getId())).singleElement()
                .satisfies(finding -> assertThat(finding.evidence()).contains(alpha.getShortName(), bravo.getShortName(), "place"));
        // given
        var stored = entityManager.find(Season.class, season.getId());
        stored.findSeasonTeam(bravo).orElseThrow().setSuccessor(stored.findSeasonTeam(charlie).orElseThrow());
        flushAndClear();
        // when / then
        assertThat(findings(Category.TEAM_PARENTS, season.getId())).isEmpty();
    }

    @Test
    void givenOpenPairingOfAParentAndATeamThatItsSubTeamReplaced_whenAuditing_thenReportIt() {
        // given
        bravo.setParentTeam(alpha);
        var stored = entityManager.find(Season.class, season.getId());
        stored.findSeasonTeam(charlie).orElseThrow().setSuccessor(stored.findSeasonTeam(bravo).orElseThrow());
        var open = testHelper.createMatch(matchday, charlie, alpha);
        flushAndClear();
        // when
        var findings = dataAuditService.audit().findings(Category.TEAM_PARENTS);
        // then
        assertThat(findings).anySatisfy(finding -> assertThat(finding.subject()).contains(open.getId().toString()));
    }

    @Test
    void givenPairingsOfAMainTeamWithoutAPlaceBesideItsSubTeam_whenAuditing_thenReportItOnceForTheSeason() {
        // given
        bravo.setParentTeam(alpha);
        testHelper.createMatch(matchday, alpha, charlie);
        testHelper.createMatch(testHelper.createMatchdayInRegularPhase(season, "Test_Audit MD2 " + id, 2), charlie, alpha);
        entityManager.createQuery("delete from PhaseTeam place where place.team.id = :team").setParameter("team", alpha.getId()).executeUpdate();
        flushAndClear();
        // when
        var findings = findings(Category.TEAM_PARENTS, season.getId());
        // then
        assertThat(findings).singleElement().satisfies(finding -> assertThat(finding.evidence()).contains(alpha.getShortName() + " is named in 2 pairings", bravo.getShortName()));
    }

    @Test
    void givenPairingsOfParentAndSubTeam_whenAuditing_thenReportOnlyTheUndecidedOne() {
        // given
        bravo.setParentTeam(alpha);
        var open = testHelper.createMatch(matchday, bravo, alpha);
        var decided = testHelper.createMatch(testHelper.createMatchdayInRegularPhase(season, "Test_Audit MD2 " + id, 2), alpha, bravo);
        decided.setHomeScore(1);
        decided.setAwayScore(0);
        flushAndClear();
        // when
        var findings = dataAuditService.audit().findings(Category.TEAM_PARENTS);
        // then
        assertThat(findings).anySatisfy(finding -> {
            assertThat(finding.subject()).contains(open.getId().toString());
            assertThat(finding.correction()).doesNotContain("quick score");
        });
        assertThat(findings).noneMatch(finding -> finding.subject().contains(decided.getId().toString()));
    }

    private UUID recordedIncident(org.ctc.domain.model.Race race, int number, org.ctc.domain.model.Team team) {
        var incident = new org.ctc.domain.model.RecordedIncident();
        incident.setRace(race);
        incident.setCaseNumber(number);
        incident.setReportingTeam(team);
        incident.setDescription("Private report");
        entityManager.persist(incident);
        return incident.getId();
    }

    @Test
    void givenStoredCommunityLinksThatTheFormRefuses_whenAuditing_thenReportThemWithoutChangingThem() {
        // given
        assertThat(dataAuditService.audit().findings(Category.COMMUNITY_LINKS)).as("the links of the migration are valid").isEmpty();
        var valid = communityLink("Test_Audit valid", "https://example.test/" + id);
        var script = communityLink("Test_Audit script", "javascript:alert('" + id + "')");
        var login = communityLink("Test_Audit login", "https://user:secret@example.test/" + id);
        var nameless = communityLink(" ", "https://example.test/nameless-" + id);
        var spaced = communityLink("Test_Audit  spaced", "https://example.test/spaced-" + id);
        var repeated = communityLink("Test_Audit repeated", "https://EXAMPLE.test/" + id);
        var misplaced = communityLink("Test_Audit misplaced", "https://example.test/misplaced-" + id);
        entityManager.find(org.ctc.domain.model.CommunityLink.class, misplaced).setSortIndex(-1);
        flushAndClear();
        // when
        var findings = dataAuditService.audit().findings(Category.COMMUNITY_LINKS);
        // then
        assertThat(findings).extracting(DataAuditFinding::subject).containsExactlyInAnyOrder("Community link " + script, "Community link " + login,
                "Community link " + nameless, "Community link " + spaced, "Community link " + repeated, "Community link " + misplaced).doesNotContain("Community link " + valid);
        assertThat(findings).noneMatch(finding -> finding.evidence().contains("secret"));
        assertThat(entityManager.find(org.ctc.domain.model.CommunityLink.class, spaced).getName()).as("the audit changes nothing").isEqualTo("Test_Audit  spaced");
    }

    private UUID communityLink(String name, String url) {
        var link = new org.ctc.domain.model.CommunityLink();
        link.setName(name);
        link.setUrl(url);
        link.setSortIndex(100 + ++communityLinks);
        entityManager.persist(link);
        return link.getId();
    }

    private int communityLinks;

    @Test
    void givenTwoSeasonsThatAcceptSignups_whenAuditing_thenReportBothWithoutClosingThem() {
        // given
        var other = testHelper.createSeason("Test_Audit second " + id);
        openSignups(season, null);
        openSignups(other, Instant.now().plusSeconds(3600));
        flushAndClear();
        // when
        var findings = dataAuditService.audit().findings(Category.TEAM_SIGNUPS);
        // then
        assertThat(findings).anySatisfy(finding -> assertThat(finding.subject()).contains(season.getId().toString(), other.getId().toString()));
        assertThat(entityManager.find(Season.class, other.getId()).isSignupOpen()).as("the audit changes nothing").isTrue();
    }

    @Test
    void givenSecondSeasonWhoseClosingTimeHasPassed_whenAuditing_thenReportNothing() {
        // given
        var other = testHelper.createSeason("Test_Audit second " + id);
        openSignups(season, null);
        openSignups(other, Instant.now().minusSeconds(1));
        flushAndClear();
        // when / then
        assertThat(findings(Category.TEAM_SIGNUPS, other.getId())).isEmpty();
    }

    @Test
    void givenConsistentSignupsAndAnApprovedOneWhoseTeamLeftTheSeason_whenAuditing_thenReportNothing() {
        // given
        var open = signup(SignupStatus.OPEN, "Alpha");
        var approved = signup(SignupStatus.APPROVED, "Bravo");
        var rejected = signup(SignupStatus.REJECTED, "Alpha");
        seasonTeamPerson(alpha, 0, "123456789012345678");
        flushAndClear();
        // when
        var findings = dataAuditService.audit().findings(Category.TEAM_SIGNUPS);
        // then
        assertThat(findings).noneSatisfy(finding -> assertThat(finding.subject())
                .containsAnyOf(open.getId().toString(), approved.getId().toString(), rejected.getId().toString(), seasonTeam(alpha).getId().toString()));
    }

    @ParameterizedTest
    @EnumSource(SignupStatus.class)
    void givenEnteredSignupWithoutDiscordNamesOrPeople_whenAuditing_thenReportNothing(SignupStatus status) {
        // given
        var nameless = signup(status, "Alpha");
        nameless.getPeople().forEach(person -> {
            person.setRole(TeamRole.BROADCASTER);
            person.setDiscordName(null);
            person.setDiscordUserId(null);
        });
        var empty = signup(status, "Bravo");
        empty.getPeople().clear();
        flushAndClear();
        // when / then
        assertThat(findings(Category.TEAM_SIGNUPS, nameless.getId())).isEmpty();
        assertThat(findings(Category.TEAM_SIGNUPS, empty.getId())).isEmpty();
    }

    @Test
    void givenSignupWhoseLogoFileIsMissing_whenAuditing_thenReportItWithoutChangingTheSignup() {
        // given
        var signup = signup(SignupStatus.OPEN, "Alpha");
        String logo = "/uploads/signups/" + signup.getId() + "/missing.png";
        signup.setLogoUrl(logo);
        flushAndClear();
        // when
        var findings = findings(Category.TEAM_SIGNUPS, signup.getId());
        // then
        assertThat(findings).singleElement().satisfies(finding -> assertThat(finding.evidence()).contains("missing.png", "Backups leave this logo out"));
        assertThat(entityManager.find(TeamSignup.class, signup.getId()).getLogoUrl()).as("the audit changes nothing").isEqualTo(logo);
    }

    static Stream<Arguments> brokenSignups() {
        return Stream.of(
                brokenSignup(SignupStatus.APPROVED, true, "no decision time", signup -> signup.setDecidedAt(null)),
                brokenSignup(SignupStatus.APPROVED, false, "no linked person", signup -> signup.getPeople().forEach(person -> person.setDiscordUserId(null))),
                brokenSignup(SignupStatus.OPEN, false, "a decision time", signup -> signup.setDecidedAt(Instant.parse("2027-01-06T10:00:00Z"))),
                brokenSignup(SignupStatus.REJECTED, false, "a season team", signup -> signup.setSeasonTeam(signup.getSeason().getSeasonTeams().getFirst())),
                brokenSignup(SignupStatus.OPEN, true, "invalid name", signup -> signup.setName("---")),
                brokenSignup(SignupStatus.OPEN, true, "invalid color", signup -> signup.setAccentColor("yellow")),
                brokenSignup(SignupStatus.OPEN, true, "submission time", signup -> signup.setSubmittedAt(Instant.parse("2019-12-31T10:00:00Z"))),
                brokenSignup(SignupStatus.OPEN, false, "submitted in the future", signup -> signup.setSubmittedAt(Instant.now().plusSeconds(86_400))),
                brokenSignup(SignupStatus.OPEN, true, "submission time", signup -> signup.setSubmittedAt(Instant.parse("2100-01-01T10:00:00Z"))),
                brokenSignup(SignupStatus.REJECTED, true, "decision time", signup -> signup.setDecidedAt(Instant.parse("2019-12-31T10:00:00Z"))),
                brokenSignup(SignupStatus.OPEN, false, "outside its folder", signup -> signup.setLogoUrl("/uploads/teams/logo.png")),
                brokenSignup(SignupStatus.OPEN, true, "share a position", signup -> signup.getPeople().forEach(person -> person.setSortIndex(0))),
                brokenSignup(SignupStatus.OPEN, true, "position outside", signup -> signup.getPeople().getLast().setSortIndex(200)),
                brokenSignup(SignupStatus.OPEN, true, "invalid name, Discord name or user ID", signup -> signup.getPeople().getFirst().setDiscordUserId("12")));
    }

    private static Arguments brokenSignup(SignupStatus status, boolean blocksRestore, String evidence, Consumer<TeamSignup> change) {
        return Arguments.of(status, blocksRestore, evidence, change);
    }

    @ParameterizedTest(name = "{0}: {2}")
    @MethodSource("brokenSignups")
    void givenSignupThatBreaksARule_whenAuditing_thenReportItWithItsEffectOnBackupsAndWithoutNamingAPerson(SignupStatus status, boolean blocksRestore,
            String evidence, Consumer<TeamSignup> change) {
        // given
        var signup = signup(status, "Alpha");
        change.accept(signup);
        flushAndClear();
        // when
        var findings = findings(Category.TEAM_SIGNUPS, signup.getId());
        // then
        assertThat(findings).singleElement().satisfies(finding -> {
            assertThat(finding.toString()).doesNotContain("Test Person");
            assertThat(finding.evidence()).contains(evidence);
            assertThat(finding.evidence().contains("cannot be restored")).as("said to block a restore").isEqualTo(blocksRestore);
            assertThat(finding.correction().contains("no correction for an approved signup")).as("remedy for " + status)
                    .isEqualTo(status == SignupStatus.APPROVED);
        });
    }

    @Test
    void givenInvalidSignupsChannel_whenAuditing_thenReportThatBackupsCannotBeRestored() {
        // given
        var config = discordConfigs.getOrInitialize();
        config.setSignupChannelId("general");
        flushAndClear();
        // when
        var findings = findings(Category.TEAM_SIGNUPS, "Discord settings");
        // then
        assertThat(findings).singleElement().satisfies(finding -> assertThat(finding.evidence()).contains("signups and roster requests channel ID", "cannot be restored"));
    }

    @Test
    void givenTwoOpenSignupsOfOneTeam_whenAuditing_thenReportTheSecond() {
        // given
        var first = signup(SignupStatus.OPEN, "Alpha");
        var second = signup(SignupStatus.OPEN, "ALPHA");
        second.setSubmittedAt(first.getSubmittedAt().plusSeconds(1));
        flushAndClear();
        // when / then
        assertThat(findings(Category.TEAM_SIGNUPS, second.getId())).singleElement()
                .satisfies(finding -> assertThat(finding.evidence()).contains(first.getId().toString()));
    }

    @Test
    void givenSeasonTeamPeopleOnOnePositionAndWithAnInvalidUserId_whenAuditing_thenReportTheTeamWithoutNames() {
        // given
        seasonTeamPerson(alpha, 0, null);
        seasonTeamPerson(alpha, 0, "12");
        flushAndClear();
        // when
        var findings = findings(Category.TEAM_SIGNUPS, seasonTeam(alpha).getId());
        // then
        assertThat(findings).singleElement().satisfies(finding -> {
            assertThat(finding.evidence()).contains("share a position", "invalid name, Discord name or user ID", "cannot be restored");
            assertThat(finding.toString()).doesNotContain("Test Person");
        });
    }

    @Test
    void givenPeopleOfAReplacedTeam_whenAuditing_thenReportThatTheSeasonPageDoesNotShowThem() {
        // given
        seasonTeam(alpha).setSuccessor(seasonTeam(bravo));
        seasonTeamPerson(alpha, 0, "12");
        flushAndClear();
        // when
        var findings = findings(Category.TEAM_SIGNUPS, seasonTeam(alpha).getId());
        // then
        assertThat(findings).hasSize(2).noneSatisfy(finding -> assertThat(finding.toString()).contains("Test Person"))
                .noneSatisfy(finding -> assertThat(finding.correction()).contains("in the team's dialog"));
        assertThat(findings).filteredOn(finding -> finding.evidence().contains("belongs to a replaced team")).singleElement()
                .satisfies(finding -> assertThat(finding.evidence()).doesNotContain("cannot be restored"));
    }

    @Autowired
    private org.ctc.discord.service.DiscordGlobalConfigService discordConfigs;

    @Test
    void givenRosterRequestsThatBreakARule_whenAuditing_thenReportThemByIdAndFieldOnly() {
        // given
        var driver = testHelper.createDriver("Private_" + id, "Private name");
        var valid = rosterRequest(RosterRequestKind.RENAME, request -> request.setDriver(driver));
        var withoutDriver = rosterRequest(RosterRequestKind.REMOVE, request -> request.setPsnId(null));
        var withoutReason = rosterRequest(RosterRequestKind.ADD, request -> {
            request.setStatus(RosterRequestStatus.REJECTED);
            request.setDecidedBy("Private admin");
            request.setDecidedAt(Instant.parse("2027-01-06T10:00:00Z"));
        });
        var decidedWhileOpen = rosterRequest(RosterRequestKind.ADD, request -> request.setReason("Private reason"));
        flushAndClear();
        // when
        var findings = dataAuditService.audit().findings(Category.ROSTER_REQUESTS);
        // then
        assertThat(findings).filteredOn(finding -> finding.subject().contains(valid.toString())).isEmpty();
        assertThat(findings).filteredOn(finding -> finding.subject().contains(withoutDriver.toString())).singleElement()
                .satisfies(finding -> assertThat(finding.evidence()).contains("driver", "cannot be restored"));
        assertThat(findings).filteredOn(finding -> finding.subject().contains(withoutReason.toString())).singleElement()
                .satisfies(finding -> assertThat(finding.evidence()).contains("reason"));
        assertThat(findings).filteredOn(finding -> finding.subject().contains(decidedWhileOpen.toString())).singleElement()
                .satisfies(finding -> assertThat(finding.evidence()).contains("open"));
        assertThat(findings).allSatisfy(finding -> assertThat(finding.subject() + finding.evidence() + finding.correction()).doesNotContain("Private"));
        assertThat(entityManager.find(RosterRequest.class, withoutReason).getStatus()).as("the audit changes nothing").isEqualTo(RosterRequestStatus.REJECTED);
    }

    @Test
    void givenInvalidDiscordAccountsOfDrivers_whenAuditing_thenReportThemByIdOnly() {
        // given
        var invalid = testHelper.createDriver("Private_a" + id, "Private name");
        invalid.setDiscordUserId("Private account");
        var contradicting = testHelper.createDriver("Private_b" + id, "Private name");
        contradicting.setDiscordUserId("523456789012345678");
        contradicting.setNotOnDiscord(true);
        flushAndClear();
        // when
        var findings = dataAuditService.audit().findings(Category.ROSTER_REQUESTS);
        // then
        for (var driver : List.of(invalid, contradicting)) {
            assertThat(findings).filteredOn(finding -> finding.subject().equals("Driver " + driver.getId())).singleElement()
                    .satisfies(finding -> assertThat(finding.evidence()).contains("cannot be restored").doesNotContain("Private", "523456789012345678"));
        }
    }

    @Test
    void givenInvalidTeamManagerRole_whenAuditing_thenReportThatBackupsCannotBeRestored() {
        // given
        discordConfigs.getOrInitialize().setTeamManagerRoleId("Team Manager");
        flushAndClear();
        // when
        var findings = findings(Category.ROSTER_REQUESTS, "Discord settings");
        // then
        assertThat(findings).singleElement().satisfies(finding -> assertThat(finding.evidence()).contains("Team Manager role ID", "cannot be restored"));
    }

    private UUID rosterRequest(RosterRequestKind kind, Consumer<RosterRequest> change) {
        var request = new RosterRequest();
        request.setSeason(season);
        request.setTeam(alpha);
        request.setKind(kind);
        request.setPsnId("Private_New");
        request.setBatchId(UUID.randomUUID());
        request.setChannelId("223456789012345678");
        request.setSubmittedBy("123456789012345678");
        request.setSubmittedAt(Instant.parse("2027-01-05T10:00:00Z"));
        change.accept(request);
        entityManager.persist(request);
        return request.getId();
    }

    private static void openSignups(Season season, Instant closesAt) {
        season.setSignupOpen(true);
        season.setSignupClosesAt(closesAt);
    }

    private TeamSignup signup(SignupStatus status, String name) {
        var signup = new TeamSignup();
        signup.setSeason(season);
        signup.setStatus(status);
        signup.setName("Test " + name);
        signup.setShortName("T" + name);
        signup.setSubmittedAt(Instant.parse("2026-01-05T10:00:00Z"));
        if (status != SignupStatus.OPEN) signup.setDecidedAt(Instant.parse("2027-01-06T10:00:00Z"));
        signup.addPerson(TeamRole.MANAGER, "Test Person One", "test.person");
        signup.addPerson(TeamRole.STEWARD, "Test Person Two", null);
        if (status == SignupStatus.APPROVED) signup.getPeople().getFirst().setDiscordUserId("123456789012345678");
        entityManager.persist(signup);
        return signup;
    }

    private void seasonTeamPerson(Team team, int position, String userId) {
        var person = new SeasonTeamPerson(seasonTeam(team));
        person.setRole(TeamRole.MANAGER);
        person.setName("Test Person " + position);
        person.setSortIndex(position);
        person.setDiscordUserId(userId);
        entityManager.persist(person);
    }

    @Test
    void givenGalleryImageWithoutItsFile_whenAuditing_thenReportItWithoutDeletingTheRow() {
        // given
        var car = entityManager.merge(new org.ctc.domain.model.Car("Test", "Test audit gallery " + id));
        var image = new org.ctc.domain.model.CarImage();
        image.setCar(car); image.setKind(org.ctc.domain.model.CarImageKind.STUDIO); image.setSource(org.ctc.domain.model.ImageSource.MANUAL);
        image.setImagePath("/uploads/car-images/" + car.getId() + "/missing.png"); image.setWidth(10); image.setHeight(10);
        image = entityManager.merge(image);
        entityManager.flush(); entityManager.clear();
        // when
        var findings = dataAuditService.audit().findings(Category.CATALOG_IMAGES);
        // then
        var imageId = image.getId();
        assertThat(findings).anySatisfy(finding -> {
            assertThat(finding.subject()).isEqualTo("Car Test audit gallery " + id);
            assertThat(finding.evidence()).contains(imageId.toString(), "missing.png");
        });
        assertThat(entityManager.find(org.ctc.domain.model.CarImage.class, imageId)).as("the audit changes nothing").isNotNull();
    }

    @Test
    void givenTwoGtEngineImagesOfWhichOneBreaksKeyAndKind_whenAuditing_thenReportBothRulesWithoutChangingRows() {
        // given
        var track = entityManager.merge(new org.ctc.domain.model.Track("Test audit map track " + id));
        var map = gtEngineImage(track, "map", org.ctc.domain.model.TrackImageKind.LAYOUT);
        var wrong = gtEngineImage(track, "other", org.ctc.domain.model.TrackImageKind.BACKGROUND);
        entityManager.flush(); entityManager.clear();
        // when
        var findings = dataAuditService.audit().findings(Category.CATALOG_IMAGES).stream()
                .filter(finding -> finding.subject().equals("Track Test audit map track " + id)).toList();
        // then
        assertThat(findings).extracting(finding -> finding.evidence()).anySatisfy(evidence ->
                assertThat(evidence).isEqualTo("GT-Engine image " + wrong.getId() + " has source key other and kind BACKGROUND instead of map and LAYOUT"));
        assertThat(findings).extracting(finding -> finding.evidence()).contains("The track has more than one GT-Engine map");
        assertThat(entityManager.find(org.ctc.domain.model.TrackImage.class, map.getId())).as("the audit changes nothing").isNotNull();
        assertThat(entityManager.find(org.ctc.domain.model.TrackImage.class, wrong.getId())).isNotNull();
    }

    private org.ctc.domain.model.TrackImage gtEngineImage(org.ctc.domain.model.Track track, String key, org.ctc.domain.model.TrackImageKind kind) {
        var image = new org.ctc.domain.model.TrackImage();
        image.setTrack(track); image.setKind(kind); image.setSource(org.ctc.domain.model.ImageSource.GTENGINE); image.setSourceKey(key);
        image.setImagePath("/uploads/track-images/" + track.getId() + "/" + key + ".png"); image.setWidth(10); image.setHeight(10);
        return entityManager.merge(image);
    }

    @Test
    void givenLineupRowOfASisterTeam_whenAuditing_thenReportItWithoutChangingTheRow() {
        // given
        var season = testHelper.createSeason("Test_Sister_Audit_" + id);
        var org = testHelper.createTeam("Test sister org " + id, "TSO" + id);
        var racing = testHelper.createSubTeam("Test sister one " + id, "TS1" + id, org);
        var sister = testHelper.createSubTeam("Test sister two " + id, "TS2" + id, org);
        var other = testHelper.createTeam("Test sister other " + id, "TSX" + id);
        var day = testHelper.createMatchday(season, "Test sister MD " + id, 1);
        var race = testHelper.createRace(day, testHelper.createMatch(day, racing, other));
        var stored = raceLineupRepository.save(new RaceLineup(race, testHelper.createDriver("Test_Sister_" + id, "Sister"), sister));
        raceLineupRepository.save(new RaceLineup(race, testHelper.createDriver("Test_Racing_" + id, "Racing"), racing));
        race.getResults().add(new org.ctc.domain.model.RaceResult(race, stored.getDriver(), 1, 1, false));
        raceLineupRepository.save(new RaceLineup(race, testHelper.createDriver("Test_Leftover_" + id, "Leftover"), sister));
        entityManager.flush(); entityManager.clear();
        // when
        var findings = dataAuditService.audit().findings(Category.LINEUPS);
        // then
        assertThat(findings).as("row of a team outside the race").anySatisfy(finding -> {
            assertThat(finding.subject()).isEqualTo("Driver Test_Sister_" + id + " in race " + race.getId());
            assertThat(finding.evidence()).contains("TS2" + id + ", which does not take part in this race");
        });
        assertThat(findings).as("row without a result").noneMatch(finding -> finding.subject().contains("Test_Leftover_" + id));
        assertThat(findings).as("row of a racing team").noneMatch(finding -> finding.subject().contains("Test_Racing_" + id));
        assertThat(raceLineupRepository.findById(stored.getId()).orElseThrow().getTeam().getId()).as("stored team").isEqualTo(sister.getId());
    }

    @Test
    void givenDriverWithResultsForTwoOrganisations_whenAuditing_thenReportHimOnceUntilOneSideIsAGuestStart() {
        // given
        var driver = testHelper.createDriver("Test_Two_Orgs_" + id, "Two organisations");
        var nextDay = testHelper.createMatchdayInRegularPhase(season, "Test_Audit MD2 " + id, 2);
        raceFor(matchday, alpha, driver);
        raceFor(nextDay, bravo, driver);
        raceFor(testHelper.createMatchdayInRegularPhase(season, "Test_Audit MD3 " + id, 3), bravo, driver);
        flushAndClear();
        // when
        var findings = findings(Category.LINEUPS, "Test_Two_Orgs_" + id);
        // then
        assertThat(findings).singleElement().satisfies(finding -> {
            assertThat(finding.resolution()).isEqualTo(AMBIGUOUS);
            assertThat(finding.subject()).startsWith("Driver Test_Two_Orgs_" + id + " in Test_Audit_" + id);
            assertThat(finding.evidence()).contains(alpha.getShortName(), bravo.getShortName());
            assertThat(finding.correction()).contains("guest start", "wrong team", "Reopen a decided playoff matchup");
        });
        var rows = raceLineupRepository.findByDriverIdAndRaceMatchdaySeasonId(driver.getId(), season.getId());
        assertThat(rows).as("the audit changes nothing").hasSize(3).noneMatch(RaceLineup::isGuest);

        // when
        rows.stream().filter(row -> row.getTeam().getId().equals(alpha.getId())).forEach(row -> row.setGuest(true));
        flushAndClear();
        // then
        assertThat(findings(Category.LINEUPS, "Test_Two_Orgs_" + id)).as("one side is a guest start").isEmpty();
    }

    @Test
    void givenSeededData_whenAuditing_thenNoDriverRacedForTwoOrganisations() {
        // given
        var seeded = seasonRepository.findAll().stream().filter(candidate -> !candidate.getId().equals(season.getId())).toList();
        assertThat(seeded).as("seeded seasons with results").anyMatch(candidate ->
                !raceResultRepository.findByRaceMatchdaySeasonId(candidate.getId()).isEmpty());
        // when
        var findings = dataAuditService.audit().findings(Category.LINEUPS);
        // then
        assertThat(findings).noneMatch(finding -> finding.evidence().contains("several organisations"));
        assertThat(seeded).allSatisfy(candidate -> assertThat(organisations.violations(candidate)).as(candidate.getName()).isEmpty());
    }

    @Test
    void givenFormerDriverInLineupsOfUnfinishedRaces_whenAuditing_thenReportHimOnceUntilHeIsBackInTheRoster() {
        // given
        var driver = testHelper.createDriver("Test_Former_" + id, "Former");
        var registration = testHelper.createSeasonDriver(season, driver, alpha);
        registration.setInRoster(false);
        var nextDay = testHelper.createMatchdayInRegularPhase(season, "Test_Audit MD2 " + id, 2);
        fieldIn(nextDay, alpha, driver);
        fieldIn(matchday, alpha, driver);
        flushAndClear();
        // when
        var findings = findings(Category.LINEUPS, driver.getPsnId());
        // then
        assertThat(findings).singleElement().satisfies(finding -> {
            assertThat(finding.resolution()).isEqualTo(AMBIGUOUS);
            assertThat(finding.subject()).startsWith("Driver " + driver.getPsnId() + " in Test_Audit_" + id);
            assertThat(finding.evidence()).isEqualTo("Driver " + driver.getPsnId() + " left the roster of "
                    + alpha.getShortName() + " but is in the lineup of " + alpha.getShortName() + " for "
                    + matchday.getLabelWithGroup() + ", "
                    + nextDay.getLabelWithGroup() + ".");
            assertThat(finding.correction()).contains("driver page", "out of the lineup");
        });

        // when
        entityManager.find(SeasonDriver.class, registration.getId()).setInRoster(true);
        flushAndClear();
        // then
        assertThat(findings(Category.LINEUPS, driver.getPsnId())).as("back in the roster").isEmpty();
    }

    @Test
    void givenFormerDriverInLineupOfAFinishedRace_whenAuditing_thenReportNothing() {
        // given
        var driver = testHelper.createDriver("Test_Former_Done_" + id, "Former");
        testHelper.createSeasonDriver(season, driver, alpha).setInRoster(false);
        var race = fieldIn(matchday, alpha, driver);
        flushAndClear();
        assertThat(findings(Category.LINEUPS, driver.getPsnId())).as("open race").hasSize(1);
        // when
        var finished = raceRepository.findById(race.getId()).orElseThrow();
        finished.getResults().add(new org.ctc.domain.model.RaceResult(finished, driver, 1, 1, false));
        flushAndClear();
        // then
        assertThat(findings(Category.LINEUPS, driver.getPsnId())).as("finished race").isEmpty();
    }

    @Test
    void givenFormerDriverAsGuestOfASubTeamOfHisOrganisation_whenAuditing_thenReportNothing() {
        // given
        var driver = testHelper.createDriver("Test_Former_Guest_" + id, "Former");
        testHelper.createSeasonDriver(season, driver, alpha).setInRoster(false);
        var sub = testHelper.createSubTeam("Test Audit Sub " + id, "Test_AUS_" + id, alpha);
        var race = fieldIn(matchday, sub, driver);
        raceLineupRepository.findByRaceId(race.getId()).getFirst().setGuest(true);
        flushAndClear();
        // when
        var findings = findings(Category.LINEUPS, driver.getPsnId());
        // then
        assertThat(findings).isEmpty();
    }

    @Test
    void givenFormerDriverInLineupsOfHisTeamAndASubTeam_whenAuditing_thenNameTheTeamOfEachMatchday() {
        // given
        var driver = testHelper.createDriver("Test_Former_Sub_" + id, "Former");
        testHelper.createSeasonDriver(season, driver, alpha).setInRoster(false);
        var sub = testHelper.createSubTeam("Test Audit Sub " + id, "Test_AUS_" + id, alpha);
        var nextDay = testHelper.createMatchdayInRegularPhase(season, "Test_Audit MD2 " + id, 2);
        fieldIn(matchday, alpha, driver);
        fieldIn(nextDay, sub, driver);
        flushAndClear();
        // when
        var findings = findings(Category.LINEUPS, driver.getPsnId());
        // then
        assertThat(findings).singleElement().satisfies(finding -> assertThat(finding.evidence())
                .isEqualTo("Driver " + driver.getPsnId() + " left the roster of " + alpha.getShortName()
                        + " but is in the lineup of " + alpha.getShortName() + " for " + matchday.getLabelWithGroup()
                        + " and of " + sub.getShortName() + " for " + nextDay.getLabelWithGroup() + "."));
    }

    private Race fieldIn(Matchday day, Team team, Driver driver) {
        var race = testHelper.createRace(day, testHelper.createMatch(day, team, charlie));
        raceLineupRepository.save(new RaceLineup(race, driver, team));
        return race;
    }

    private void raceFor(Matchday day, Team team, Driver driver) {
        var race = testHelper.createRace(day, testHelper.createMatch(day, team, charlie));
        raceLineupRepository.save(new RaceLineup(race, driver, team));
        race.getResults().add(new org.ctc.domain.model.RaceResult(race, driver, 1, 1, false));
    }

    @Test
    void givenDriverFieldedForTwoSubTeamsOnOneMatchday_whenAuditing_thenReportOverlapWithoutChangingLineups() {
        // given
        var season = testHelper.createSeason("Test_Lineup_Audit_" + id);
        var org = testHelper.createTeam("Test audit org " + id, "TAO" + id);
        var first = testHelper.createSubTeam("Test audit one " + id, "TA1" + id, org);
        var second = testHelper.createSubTeam("Test audit two " + id, "TA2" + id, org);
        var other = testHelper.createTeam("Test audit other " + id, "TAX" + id);
        var day = testHelper.createMatchday(season, "Test audit MD " + id, 1);
        var firstRace = testHelper.createRace(day, testHelper.createMatch(day, first, other));
        var secondRace = testHelper.createRace(day, testHelper.createMatch(day, other, second));
        var driver = testHelper.createDriver("Test_Audit_Shared_" + id, "Shared");
        raceLineupRepository.save(new RaceLineup(firstRace, driver, first));
        raceLineupRepository.save(new RaceLineup(secondRace, driver, second));
        entityManager.flush(); entityManager.clear();
        // when
        var findings = dataAuditService.audit().findings(Category.LINEUPS);
        // then
        assertThat(findings).anySatisfy(finding -> {
            assertThat(finding.subject()).contains("Test_Audit_Shared_" + id);
            assertThat(finding.evidence()).contains("TA1" + id, "TA2" + id);
        });
        assertThat(raceLineupRepository.findByRaceMatchdayId(day.getId())).as("the audit changes nothing").hasSize(2);
    }

    @Test void givenSwissTeamUsedTwiceInRound_whenAuditing_thenReportRoundRuleWithoutChangingPairings() {
        var fixture=testHelper.createFullSeasonFixture("Test_Swiss_Audit_"+id);
        fixture.race().getMatchday().getPhase().setFormat(SeasonFormat.SWISS);
        var retainedGroup=seasonPhaseGroupRepository.save(new SeasonPhaseGroup(fixture.matchday().getPhase(),"Test retained group",0));
        var homePlace=new PhaseTeam(fixture.matchday().getPhase(),fixture.homeTeam()); homePlace.setGroup(retainedGroup); entityManager.persist(homePlace);
        var awayPlace=new PhaseTeam(fixture.matchday().getPhase(),fixture.awayTeam()); awayPlace.setGroup(retainedGroup); entityManager.persist(awayPlace);
        var duplicate=new Match(fixture.matchday(),fixture.homeTeam(),fixture.awayTeam()); entityManager.persist(duplicate);
        entityManager.flush(); entityManager.clear();
        assertThat(dataAuditService.audit().findings(PAIRING)).anySatisfy(f -> {
            assertThat(f.subject()).contains("Swiss round "+fixture.matchday().getId());
            assertThat(f.evidence()).contains("only once");
        });
        assertThat(entityManager.find(Match.class,duplicate.getId()).getHomeTeam().getId()).isEqualTo(fixture.homeTeam().getId());
        assertThat(matchRepository.findByMatchdayId(fixture.matchday().getId())).hasSize(2);
    }

    @Test void givenTieBreakPhaseWithUnresolvedTie_whenAuditing_thenReportWithoutRepair() {
        // given
        var fixture = testHelper.createFullSeasonFixture("TTbOpen" + id);
        fixture.matchday().getPhase().setTieBreakRaceWinner(true);
        fixture.match().setHomeScore(40); fixture.match().setAwayScore(40);
        entityManager.flush(); entityManager.clear();
        // when / then
        assertThat(dataAuditService.audit().findings(PAIRING)).anySatisfy(f -> {
            assertThat(f.subject()).contains(fixture.match().getId().toString());
            assertThat(f.evidence()).contains("tied match without a tie-break winner");
        });
        assertThat(entityManager.find(Match.class, fixture.match().getId()).getTieBreakWinner()).as("audit does not repair").isNull();
    }

    @Test void givenPlayoffDecidedByTieBreakWithoutReason_whenAuditing_thenNoMissingReasonFinding() {
        // given
        var fixture = testHelper.createFullSeasonFixture("TTbPo" + id);
        var playoff = testHelper.createPlayoffInPhase(fixture.season(), "Test tie-break final " + id, 2);
        var matchup = playoff.getRounds().getFirst().getMatchups().getFirst();
        matchup.setTeam1(fixture.homeTeam()); matchup.setTeam2(fixture.awayTeam());
        matchup.setHomeScore(30); matchup.setAwayScore(30); matchup.setWinner(fixture.awayTeam());
        matchup.setDecidedByTieBreak(true); matchup.setDecisionHistory("2026-11-21T20:00:00Z DECIDED " + fixture.awayTeam().getShortName());
        entityManager.flush(); entityManager.clear();
        // when / then
        assertThat(dataAuditService.audit().findings(PLAYOFF))
                .as("a tie-break decision needs no reason")
                .noneSatisfy(f -> assertThat(f.evidence()).contains("does not lead"));
    }

    @Test void givenPlayoffTieBreakInPhaseWithoutRule_whenAuditing_thenReport() {
        // given
        var fixture = testHelper.createFullSeasonFixture("TTbPoBad" + id);
        var playoff = testHelper.createPlayoffInPhase(fixture.season(), "Test tie-break bad " + id, 2);
        var matchup = playoff.getRounds().getFirst().getMatchups().getFirst();
        matchup.setTeam1(fixture.homeTeam()); matchup.setTeam2(fixture.awayTeam());
        matchup.setHomeScore(30); matchup.setAwayScore(30); matchup.setWinner(fixture.awayTeam());
        matchup.setDecidedByTieBreak(true); matchup.setDecisionHistory("2026-11-21T20:00:00Z DECIDED " + fixture.awayTeam().getShortName());
        entityManager.flush(); entityManager.clear();
        // when / then
        assertThat(dataAuditService.audit().findings(PLAYOFF)).anySatisfy(f -> {
            assertThat(f.subject()).contains(matchup.getId().toString());
            assertThat(f.evidence()).contains("tie-break decision breaks the rule");
        });
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"undated,true,false", "equal,true,false", "ordered,true,true", "undated,false,true"})
    void givenAPlayoffTieBreakWinner_whenAuditing_thenOnlyADifferenceInEveryPossibleLegOrderIsReported(
            String starts, boolean awayWinsLegTwo, boolean reported) {
        // given
        var fixture = testHelper.createFullSeasonFixture("TTbPoOrd" + id);
        var playoff = testHelper.createPlayoffInPhase(fixture.season(), "Test tie-break order " + id, 2);
        playoff.getPhase().setTieBreakRaceWinner(true);
        var matchup = playoff.getRounds().getFirst().getMatchups().getFirst();
        matchup.setTeam1(fixture.homeTeam()); matchup.setTeam2(fixture.awayTeam());
        matchup.setHomeScore(30); matchup.setAwayScore(30); matchup.setWinner(fixture.awayTeam());
        matchup.setDecidedByTieBreak(true); matchup.setDecisionHistory("2026-11-21T20:00:00Z DECIDED " + fixture.awayTeam().getShortName());
        var homeDriver = testHelper.createDriver("Test_TBO_home_" + id, "TBO home");
        var awayDriver = testHelper.createDriver("Test_TBO_away_" + id, "TBO away");
        for (int leg = 1; leg <= 2; leg++) {
            var day = testHelper.createMatchday(fixture.season(), "Test TBO leg " + leg + id, 50 + leg);
            var race = testHelper.createRace(day, null);
            race.setPlayoffMatchup(matchup);
            if (!starts.equals("undated")) race.setDateTime(Instant.parse("2026-11-20T20:00:00Z").plusSeconds(starts.equals("ordered") ? leg * 3600L : 0));
            entityManager.persist(new RaceLineup(race, homeDriver, fixture.homeTeam()));
            entityManager.persist(new RaceLineup(race, awayDriver, fixture.awayTeam()));
            boolean awayWins = leg == 2 && awayWinsLegTwo;
            race.getResults().add(new org.ctc.domain.model.RaceResult(race, homeDriver, awayWins ? 2 : 1, 1, false));
            race.getResults().add(new org.ctc.domain.model.RaceResult(race, awayDriver, awayWins ? 1 : 2, 2, false));
        }
        entityManager.flush(); entityManager.clear();
        // when
        var findings = dataAuditService.audit().findings(PLAYOFF).stream()
                .filter(finding -> finding.evidence().contains("differs from the winner")).toList();
        // then
        assertThat(findings).as("advice to reopen the matchup").hasSize(reported ? 1 : 0);
    }

    @Test void givenTieBreakWinnerBreakingInvariant_whenAuditing_thenReport() {
        // given
        var fixture = testHelper.createFullSeasonFixture("TTbBad" + id);
        entityManager.flush();
        entityManager.createNativeQuery("UPDATE matches SET home_score = 41, away_score = 40, tie_break_winner_id = ? WHERE id = ?")
                .setParameter(1, fixture.awayTeam().getId()).setParameter(2, fixture.match().getId()).executeUpdate();
        entityManager.clear();
        // when / then
        assertThat(dataAuditService.audit().findings(PAIRING)).anySatisfy(f -> {
            assertThat(f.subject()).contains(fixture.match().getId().toString());
            assertThat(f.evidence()).contains("tie-break winner breaks the rule");
        });
    }

    @Test void givenStoredTieBreakWinnerDifferingFromRaceWinner_whenAuditing_thenReport() {
        // given
        var fixture = testHelper.createFullSeasonFixture("TTbDiff" + id);
        fixture.matchday().getPhase().setTieBreakRaceWinner(true);
        var homeDriver = testHelper.createDriver("Test_TB_home_" + id, "TB home");
        var awayDriver = testHelper.createDriver("Test_TB_away_" + id, "TB away");
        entityManager.persist(new org.ctc.domain.model.RaceLineup(fixture.race(), homeDriver, fixture.homeTeam()));
        entityManager.persist(new org.ctc.domain.model.RaceLineup(fixture.race(), awayDriver, fixture.awayTeam()));
        var winner = new org.ctc.domain.model.RaceResult(fixture.race(), homeDriver, 1, 1, false); winner.setPointsTotal(20);
        var second = new org.ctc.domain.model.RaceResult(fixture.race(), awayDriver, 2, 2, false); second.setPointsTotal(20);
        entityManager.persist(winner); entityManager.persist(second);
        fixture.race().getResults().add(winner); fixture.race().getResults().add(second);
        fixture.match().setHomeScore(20); fixture.match().setAwayScore(20); fixture.match().setTieBreakWinner(fixture.awayTeam());
        entityManager.flush(); entityManager.clear();
        // when / then
        assertThat(dataAuditService.audit().findings(PAIRING)).anySatisfy(f -> {
            assertThat(f.subject()).contains(fixture.match().getId().toString());
            assertThat(f.evidence()).contains("differs from the winner");
        });
    }

    @Test void givenPlayoffRaceWithWalkoverOnRegularAnchor_whenAuditing_thenReportWithoutRewritingEitherMarker() {
        var fixture = testHelper.createFullSeasonFixture("Test_PO_WO_Audit_" + id);
        var playoff = testHelper.createPlayoffInPhase(fixture.season(), "Test audit final " + id, 2);
        var matchup = playoff.getRounds().getFirst().getMatchups().getFirst();
        matchup.setTeam1(fixture.homeTeam()); matchup.setTeam2(fixture.awayTeam());
        fixture.race().setPlayoffMatchup(matchup); fixture.match().setWalkoverTeam(fixture.homeTeam());
        entityManager.flush(); entityManager.clear();
        assertThat(dataAuditService.audit().findings(PAIRING)).anySatisfy(f ->
                assertThat(f.evidence()).contains("walkover on its regular pairing anchor"));
        assertThat(entityManager.find(Match.class, fixture.match().getId()).getWalkoverTeam().getId()).isEqualTo(fixture.homeTeam().getId());
        assertThat(entityManager.find(PlayoffMatchup.class, matchup.getId()).getWalkoverTeam()).isNull();
    }

    @Test
    void givenWalkoverWithRetainedDriverResultsAndScores_whenAuditing_thenDiagnoseWithoutChangingEvidence() {
        var fixture = testHelper.createFullSeasonFixture("TWoa" + id);
        var driver = testHelper.createDriver("Test_WO_audit_" + id, "Test walkover audit");
        var result = new org.ctc.domain.model.RaceResult(fixture.race(), driver, 1, 1, true);
        result.setPointsTotal(25); entityManager.persist(result); fixture.race().getResults().add(result);
        fixture.match().setWalkoverTeam(fixture.awayTeam()); fixture.match().setHomeScore(25); fixture.match().setAwayScore(0);
        entityManager.flush(); entityManager.clear();
        var report = dataAuditService.audit();
        assertThat(report.findings(Category.RESULT_POINTS)).anySatisfy(f -> assertThat(f.evidence()).contains("Walkover retains driver results"));
        assertThat(report.findings(STALE_AGGREGATE)).anySatisfy(f -> assertThat(f.evidence()).contains("Walkover has saved numeric scores"));
        assertThat(entityManager.find(org.ctc.domain.model.RaceResult.class, result.getId()).getPointsTotal()).isEqualTo(25);
        assertThat(entityManager.find(Match.class, fixture.match().getId()).getHomeScore()).isEqualTo(25);
    }

    @Test
    void givenHistoricalWetMandatoryTyre_whenAuditing_thenReportSafeLobbyFindingWithoutChangingTheSavedText() {
        // given
        var fixture = testHelper.createFullSeasonFixture("TTYA" + id);
        var settings = new org.ctc.domain.model.RaceSettings(fixture.race());
        settings.setAvailableTyres("RS, I"); settings.setMandatoryTyres("I"); fixture.race().setSettings(settings);
        entityManager.flush(); entityManager.clear();
        // when
        var report = dataAuditService.audit();
        // then
        assertThat(report.findings(Category.LOBBY_RULES)).anySatisfy(finding ->
                assertThat(finding.evidence()).isEqualTo("Invalid tyre choices for race " + fixture.race().getId()));
        assertThat(entityManager.find(org.ctc.domain.model.RaceSettings.class, settings.getId()).getAvailableTyres()).isEqualTo("RS, I");
        assertThat(entityManager.find(org.ctc.domain.model.RaceSettings.class, settings.getId()).getMandatoryTyres()).isEqualTo("I");
    }

    @Test
    void givenLegacyRaceWithHistoricalRollingStart_whenAuditing_thenReportInLobbyCategoryWithoutRepairing() {
        // given
        var fixture = testHelper.createFullSeasonFixture("TLA" + id);
        var settings = new org.ctc.domain.model.RaceSettings(fixture.race());
        settings.setStartType(org.ctc.domain.model.RaceStartType.ROLLING);
        fixture.race().setSettings(settings);
        entityManager.flush();
        entityManager.clear();
        // when
        var report = dataAuditService.audit();
        // then
        assertThat(report.findings(Category.LOBBY_RULES)).anySatisfy(finding -> {
            assertThat(finding.evidence()).contains(fixture.race().getId().toString());
            assertThat(finding.evidence()).doesNotContain("Rolling", "Test_");
        });
        assertThat(report.findings(Category.PRIVATE_PICKS)).isEmpty();
        assertThat(entityManager.find(org.ctc.domain.model.RaceSettings.class, settings.getId()).getStartType())
                .isEqualTo(org.ctc.domain.model.RaceStartType.ROLLING);
    }
    @Test
    void givenInconsistentOneMakeSnapshot_whenAudited_thenReportWithoutRepair() {
        // given
        var selected = new org.ctc.domain.model.Car("Test One-Make audit", "Selected " + UUID.randomUUID());
        var wrong = new org.ctc.domain.model.Car("Test One-Make audit", "Wrong " + UUID.randomUUID());
        entityManager.persist(selected);
        entityManager.persist(wrong);
        season.setCarPoolMode(org.ctc.domain.model.CarPoolMode.CATEGORY_POOL);
        season.setCarPoolState(org.ctc.domain.model.CarPoolState.FROZEN);
        var entry = new org.ctc.domain.model.SeasonCarPoolEntry();
        entry.setSeason(season);
        entry.setLabel("Historical one-make");
        entry.setOneMakeCar(selected);
        season.getCarPoolEntries().add(entry);
        entityManager.persist(entry);
        var member = new org.ctc.domain.model.SeasonCarPoolMember();
        member.setEntry(entry);
        member.setCar(wrong);
        entry.getMembers().add(member);
        entityManager.persist(member);
        entityManager.flush();
        entityManager.clear();

        // when
        var findings = dataAuditService.audit().sections().stream().filter(section -> section.category() == Category.CAR_POOL)
                .flatMap(section -> section.findings().stream()).toList();

        // then
        assertThat(findings).anySatisfy(finding -> {
            assertThat(finding.subject()).contains(season.getId().toString());
            assertThat(finding.evidence()).contains("exactly its selected car");
        });
        assertThat(entityManager.find(org.ctc.domain.model.SeasonCarPoolMember.class, member.getId()).getCar().getId()).isEqualTo(wrong.getId());
    }


	@Autowired private DataAuditService dataAuditService;
	@Autowired private TestHelper testHelper;
	@Autowired private RaceService raceService;
	@Autowired private DriverOrganisationRule organisations;
	@Autowired private PlayoffService playoffService;
	@Autowired private SeasonPhaseService seasonPhaseService;
	@Autowired private SeasonRepository seasonRepository;
	@Autowired private MatchRepository matchRepository;
	@Autowired private MatchdayRepository matchdayRepository;
	@Autowired private RaceRepository raceRepository;
	@Autowired private RaceLineupRepository raceLineupRepository;
	@Autowired private RaceResultRepository raceResultRepository;
	@Autowired private PhaseTeamRepository phaseTeamRepository;
	@Autowired private SeasonPhaseGroupRepository seasonPhaseGroupRepository;
	@Autowired private PlayoffMatchupRepository playoffMatchupRepository;
	@Autowired private EntityManager entityManager;
	@Autowired private JdbcTemplate jdbcTemplate;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private Season season;
	private SeasonPhase regular;
	private Matchday matchday;
	private Team alpha;
	private Team bravo;
	private Team charlie;

    @Test
    void givenHistoricalPointsThatDisagreeWithTheScheme_whenAudited_thenReportWithoutRepairing() {
        // given
        var graph = testHelper.createFullSeasonFixture("TSP" + id);
        var driver = testHelper.createDriver("TSP_D_" + id, "Test scoring audit driver");
        raceService.saveResults(graph.race().getId(), List.of(new RaceService.RaceResultData(driver.getId(), null, null, 1, 1, false)));
        var result = raceRepository.findById(graph.race().getId()).orElseThrow().getResults().getFirst();
        result.setPointsTotal(999);
        entityManager.flush();
        // when
        var findings = dataAuditService.audit().findings(Category.RESULT_POINTS);
        // then
        assertThat(findings).anySatisfy(finding -> assertThat(finding.subject()).contains(result.getId().toString()));
        assertThat(result.getPointsTotal()).isEqualTo(999);
    }

    @Test
    void givenHistoricalSharedQualifyingPositionAndFastestLap_whenAudited_thenReportWithoutRepairing() {
        // given
        var graph = testHelper.createFullSeasonFixture("TSQ" + id);
        var race = graph.race();
        for (int position = 1; position <= 2; position++) {
            var driver = testHelper.createDriver("TSQ_D" + position + "_" + id, "Test shared bonus driver");
            race.getResults().add(new org.ctc.domain.model.RaceResult(race, driver, position, 1, true));
        }
        raceRepository.saveAndFlush(race);
        // when
        var findings = dataAuditService.audit().findings(Category.RESULT_POINTS);
        // then
        assertThat(findings).as("shared bonuses of the race").anySatisfy(finding -> {
            assertThat(finding.subject()).isEqualTo("Race " + race.getId());
            assertThat(finding.evidence()).isEqualTo("2 drivers share qualifying position 1; 2 drivers hold the fastest lap.");
        });
        assertThat(race.getResults()).as("stored rows").allSatisfy(result -> assertThat(result.isFastestLap()).isTrue());
    }

	@BeforeEach
	void createSeasonWithRoster() {
		season = testHelper.createSeason("Test_Audit_" + id);
		alpha = testHelper.createTeam("Test Audit Alpha " + id, "Test_AUA_" + id);
		bravo = testHelper.createTeam("Test Audit Bravo " + id, "Test_AUB_" + id);
		charlie = testHelper.createTeam("Test Audit Charlie " + id, "Test_AUC_" + id);
		List.of(alpha, bravo, charlie).forEach(season::addTeam);
		season = seasonRepository.save(season);
		regular = seasonPhaseService.findRegularPhase(season.getId());
		List.of(alpha, bravo, charlie).forEach(team -> phaseTeamRepository.save(new PhaseTeam(regular, team)));
		matchday = testHelper.createMatchdayInRegularPhase(season, "Test_Audit MD " + id, 1);
	}

    @Test
    void givenAcceptedYearWithoutEvidence_whenAuditing_thenReportsCarAndLeavesItUntouched() {
        // given
        var car = new org.ctc.domain.model.Car("Test_Audit_Metadata_" + id, "Unreviewed");
        car.setModelYear(2020);
        entityManager.persist(car);
        entityManager.flush();
        var before = jdbcTemplate.queryForMap("SELECT * FROM cars WHERE id = ?", car.getId());
        // when
        var findings = dataAuditService.audit().sections().stream()
                .filter(section -> section.category().name().equals("CAR_METADATA"))
                .flatMap(section -> section.findings().stream()).toList();
        // then
        assertThat(findings).anySatisfy(finding -> {
            assertThat(finding.subject()).contains(car.getId().toString());
            assertThat(finding.evidence()).contains("2020", "provenance");
            assertThat(finding.resolution()).isEqualTo(AMBIGUOUS);
        });
        assertThat(jdbcTemplate.queryForMap("SELECT * FROM cars WHERE id = ?", car.getId())).isEqualTo(before);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"category", "drivetrain", "model year", "explicit unknown year"})
    void givenUnknownCarMetadata_whenAuditing_thenReportsNothing(String missing) {
        // given
        var car = new org.ctc.domain.model.Car("Test_Audit_Eligibility_" + id, missing);
        car.setCategory(org.ctc.domain.model.CarCategory.GR_3);
        car.setDrivetrain(org.ctc.domain.model.Drivetrain.MR);
        car.setModelYear(2016);
        car.setModelYearSource("Test accepted source");
        car.setModelYearEvidence("Test source review");
        switch (missing) {
            case "category" -> car.setCategory(null);
            case "drivetrain" -> car.setDrivetrain(null);
            default -> car.setModelYear(null);
        }
        if (missing.equals("explicit unknown year")) {
            car.setModelYearOverride(true);
            car.setModelYearSource("MANUAL");
            car.setModelYearEvidence("Deliberately cleared year");
        }
        entityManager.persist(car);
        entityManager.flush();
        var before = jdbcTemplate.queryForMap("SELECT * FROM cars WHERE id = ?", car.getId());
        // when
        var report = dataAuditService.audit();
        // then
        assertThat(report.sections().stream().flatMap(section -> section.findings().stream()))
                .as("unknown values are valid").noneMatch(finding -> finding.subject().contains(car.getId().toString()));
        entityManager.flush();
        assertThat(jdbcTemplate.queryForMap("SELECT * FROM cars WHERE id = ?", car.getId())).isEqualTo(before);
    }

    @Test
    void givenContradictoryTimeMode_whenAuditing_thenReportsWithoutRepairing() {
        // given
        var fixture = testHelper.createFullSeasonFixture("Test_TimeAudit_" + id);
        fixture.race().setSettings(testHelper.completeRaceSettings(fixture.race()));
        fixture.race().getSettings().setTimeProgressionMode(org.ctc.domain.model.TimeProgressionMode.EQUAL_CONDITIONS);
        fixture.race().getSettings().setTimeProgressionMultiplier(0);
        entityManager.flush();
        // when
        var findings = dataAuditService.audit().findings(Category.RACE_SETTINGS);
        // then
        assertThat(findings).anySatisfy(finding -> {
            assertThat(finding.subject()).contains(fixture.race().getId().toString());
            assertThat(finding.evidence()).contains("EQUAL_CONDITIONS", "0");
        });
        assertThat(fixture.race().getSettings().getTimeProgressionMultiplier()).isZero();
    }

	@Test
	void givenMatchWhoseStoredTotalsDifferFromItsScoredLeg_whenAudited_thenReconstructibleWithBothValues() {
		// given
		Match match = scoredMatch(alpha, bravo);
		Match scored = matchRepository.findById(match.getId()).orElseThrow();
		String legs = scored.getHomeScore() + ":" + scored.getAwayScore();
		scored.setHomeScore(99);
		scored.setAwayScore(0);
		flushAndClear();

		// when
		var findings = findings(STALE_AGGREGATE, match.getId());

		// then
		assertThat(findings).as("stale match aggregate").singleElement().satisfies(finding -> {
			assertThat(finding.resolution()).as("resolution").isEqualTo(RECONSTRUCTIBLE);
			assertThat(finding.evidence()).as("evidence").isEqualTo("Stored 99:0, the scored races give " + legs);
		});
	}

	@Test
	void givenMatchWithStoredTotalsButNoScoredLeg_whenAudited_thenAmbiguous() {
		// given
		Match match = testHelper.createMatch(matchday, alpha, bravo);
		testHelper.createRace(matchday, match);
		match.setHomeScore(30);
		match.setAwayScore(10);
		flushAndClear();

		// when
		var findings = findings(STALE_AGGREGATE, match.getId());

		// then
		assertThat(findings).as("quick-scored match").singleElement().satisfies(finding -> {
			assertThat(finding.resolution()).as("resolution").isEqualTo(AMBIGUOUS);
			assertThat(finding.evidence()).as("evidence").startsWith("Stored 30:10 without any scored race");
		});
	}

	@Test
	void givenConsistentScoredMatch_whenAudited_thenNoAggregateFinding() {
		// given
		Match match = scoredMatch(alpha, bravo);

		// when
		var findings = findings(STALE_AGGREGATE, match.getId());

		// then
		assertThat(findings).as("findings for a consistent match").isEmpty();
	}

	@Test
	void givenReversedPairingOnOneMatchday_whenAudited_thenAmbiguousNamingBothMatches() {
		// given
		Match first = testHelper.createMatch(matchday, alpha, bravo);
		Match reversed = testHelper.createMatch(matchday, bravo, alpha);
		flushAndClear();

		// when
		var findings = findings(PAIRING, first.getId());

		// then
		assertThat(findings).as("reversed pairing").singleElement().satisfies(finding -> {
			assertThat(finding.resolution()).as("resolution").isEqualTo(AMBIGUOUS);
			assertThat(finding.evidence()).as("evidence").contains("2 matches for one pairing on this matchday, in both orientations")
					.contains(reversed.getId().toString());
		});
	}

	@Test
	void givenMatchOfATeamAgainstItself_whenAudited_thenAmbiguousWithoutRepair() {
		// given
		Match self = testHelper.createMatch(matchday, alpha, alpha);
		flushAndClear();

		// when
		var findings = findings(PAIRING, self.getId());

		// then
		assertThat(findings).as("self pairing").anySatisfy(finding -> {
			assertThat(finding.resolution()).as("resolution").isEqualTo(AMBIGUOUS);
			assertThat(finding.evidence()).as("evidence").isEqualTo("The match pairs " + alpha.getShortName() + " with itself");
		});
	}

	@Test
	void givenLegOverridesThatDoNotSwapTheMatchTeams_whenAudited_thenAmbiguous() {
		// given
		Match match = testHelper.createMatch(matchday, alpha, bravo);
		Race leg = testHelper.createRace(matchday, match);
		leg.setHomeTeamOverride(charlie);
		leg.setAwayTeamOverride(alpha);
		flushAndClear();

		// when
		var findings = findings(PAIRING, leg.getId());

		// then
		assertThat(findings).as("leg orientation").singleElement().satisfies(finding -> {
			assertThat(finding.resolution()).as("resolution").isEqualTo(AMBIGUOUS);
			assertThat(finding.evidence()).as("evidence").isEqualTo("Race orientation %s vs %s, the match is %s vs %s"
					.formatted(charlie.getShortName(), alpha.getShortName(), alpha.getShortName(), bravo.getShortName()));
		});
	}

	@Test
	void givenSwappedLegOverrides_whenAudited_thenNoPairingFinding() {
		// given
		Match match = testHelper.createMatch(matchday, alpha, bravo);
		Race leg = testHelper.createRace(matchday, match);
		leg.setHomeTeamOverride(bravo);
		leg.setAwayTeamOverride(alpha);
		flushAndClear();

		// when
		var findings = findings(PAIRING, leg.getId());

		// then
		assertThat(findings).as("findings for a correctly swapped leg").isEmpty();
	}

	@Test
	void givenPlayoffOverridesThatDoNotSwapTheMatchupTeams_whenAudited_thenAmbiguous() {
		// given
		PlayoffMatchup semi = bracket().get(0);
		Race leg = matchupRace(semi, 1);
		leg.setHomeTeamOverride(charlie);
		leg.setAwayTeamOverride(alpha);
		PlayoffMatchup open = bracketFinal(semi);
		Race early = matchupRace(open, 2);
		early.setHomeTeamOverride(alpha);
		flushAndClear();

		// when / then
		assertThat(findings(PAIRING, leg.getId())).as("race orientation").singleElement().satisfies(finding -> {
			assertThat(finding.resolution()).as("resolution").isEqualTo(AMBIGUOUS);
			assertThat(finding.evidence()).as("evidence").isEqualTo("Race orientation %s vs %s, the playoff matchup is %s vs %s"
					.formatted(charlie.getShortName(), alpha.getShortName(), alpha.getShortName(), bravo.getShortName()));
		});
		assertThat(findings(PAIRING, early.getId())).as("half-set override without both teams").hasSize(1);
	}

	@Test
	void givenOneTeamAtHomeInBothPlayoffRaces_whenAudited_thenTheRaceToAddAgainIsNamedUntilItIsReversed() {
		// given
		PlayoffMatchup semi = twoRaceSemi();
		matchupRace(semi, 1);
		Race second = matchupRace(semi, 2);
		flushAndClear();

		// when / then
		assertThat(findings(PAIRING, second.getId())).as("both races at home").singleElement().satisfies(finding -> {
			assertThat(finding.resolution()).as("resolution").isEqualTo(RECONSTRUCTIBLE);
			assertThat(finding.evidence()).as("evidence").isEqualTo("%s is at home in 2 races and %s in 0. No record explains the side of Race 2"
					.formatted(alpha.getShortName(), bravo.getShortName()));
			assertThat(finding.correction()).as("advice").isEqualTo("Delete Race 2 and add it again, then %s is at home in it".formatted(bravo.getShortName()));
		});

		// when
		raceRepository.findById(second.getId()).orElseThrow().seatPlayoffTeams(true);
		flushAndClear();

		// then
		assertThat(findings(PAIRING, second.getId())).as("both teams at home once").isEmpty();
	}

	@Test
	void givenAWrongSideWithAPenalty_whenAudited_thenTheRecordIsNamedWithoutAdviceToChangeIt() {
		// given
		PlayoffMatchup semi = twoRaceSemi();
		matchupRace(semi, 1);
		Race second = matchupRace(semi, 2);
		entityManager.persist(new org.ctc.domain.model.RacePenaltyRevision(second, 1, 0, 5, 0, 0, "Test penalty", "Test manager", "0".repeat(64)));
		flushAndClear();

		// when / then
		assertUndecidable(second, "A pick, publication, incident report, penalty or DSQ of Race 2 names " + alpha.getShortName() + " as its home team");
	}

	@Test
	void givenAWrongSideAndAPendingPickOfTheOtherTeam_whenAudited_thenThePickIsNamedAndTheAdviceEndsWithTheDecision() {
		// given
		PlayoffMatchup semi = twoRaceSemi();
		matchupRace(semi, 1);
		Race second = matchupRace(semi, 2);
		Race regular = testHelper.createRace(matchday, testHelper.createMatch(matchday, bravo, charlie));
		entityManager.persist(new org.ctc.domain.model.MatchdayPick(regular, season, bravo));
		flushAndClear();
		String cause = "A pending pick of %s may reserve the track or car of Race 2".formatted(bravo.getShortName());

		// when / then
		assertThat(findings(PAIRING, second.getId())).singleElement().satisfies(finding -> {
			assertThat(finding.resolution()).isEqualTo(RECONSTRUCTIBLE);
			assertThat(finding.evidence()).endsWith(cause);
		});

		// when
		playoffMatchupRepository.findById(semi.getId()).orElseThrow().setWinner(alpha);
		flushAndClear();

		// then
		assertUndecidable(second, cause);
	}

	@Test
	void givenAWrongSideWithAPoolEntryTheOtherTeamUsed_whenAudited_thenTheEntryIsNamed() {
		// given
		var entry = new org.ctc.domain.model.SeasonCarPoolEntry();
		entry.setSeason(season);
		entry.setLabel("Test audit entry");
		entityManager.persist(entry);
		PlayoffMatchup semi = twoRaceSemi();
		matchupRace(semi, 1);
		Race second = matchupRace(semi, 2);
		second.setCarPoolEntry(entry);
		testHelper.createRace(matchday, testHelper.createMatch(matchday, bravo, charlie)).setCarPoolEntry(entry);
		flushAndClear();

		// when / then
		assertThat(findings(PAIRING, second.getId())).singleElement().satisfies(finding -> assertThat(finding.evidence())
				.endsWith("%s already used the pool entry Test audit entry of Race 2 at home".formatted(bravo.getShortName())));
	}

	private void assertUndecidable(Race race, String cause) {
		assertThat(findings(PAIRING, race.getId())).singleElement().satisfies(finding -> {
			assertThat(finding.resolution()).as("resolution").isEqualTo(UNDETERMINABLE);
			assertThat(finding.evidence()).as("evidence").endsWith(cause);
			assertThat(finding.correction()).as("advice").isEqualTo("Keep the race as it is; swapping home and away turns every race of the matchup");
		});
	}

	private PlayoffMatchup twoRaceSemi() {
		PlayoffMatchup semi = bracket().get(0);
		semi.getRound().setBestOfLegs(2);
		return semi;
	}

	@Test
	void givenMatchOfATeamOffThePhaseRoster_whenAudited_thenAmbiguous() {
		// given
		Team outsider = testHelper.createTeam("Test Audit Outsider " + id, "Test_AUO_" + id);
		season.addTeam(outsider);
		seasonRepository.save(season);
		Match match = testHelper.createMatch(matchday, alpha, outsider);
		flushAndClear();

		// when
		var findings = findings(PHASE_GROUP, match.getId());

		// then
		assertThat(findings).as("match of a team off the roster").singleElement().satisfies(finding -> {
			assertThat(finding.resolution()).as("resolution").isEqualTo(AMBIGUOUS);
			assertThat(finding.evidence()).as("evidence").startsWith(outsider.getShortName() + " is not on the roster")
					.endsWith("so the standings count the match only for " + alpha.getShortName());
		});
	}

	@Test
	void givenImportedPlayoffLegLinkedToItsMatchAndMatchup_whenAudited_thenNoPhaseFinding() {
		// given
		PlayoffMatchup semi = bracket().get(0);
		Race leg = playoffLeg(semi, bravo, alpha);
		flushAndClear();

		// when
		var findings = dataAuditService.audit().findings(PHASE_GROUP).stream()
				.filter(finding -> finding.subject().contains("Test_Audit_" + id))
				.toList();

		// then
		assertThat(findings).as("phase findings of a consistently imported playoff leg %s", leg.getId()).isEmpty();
	}

	@Test
	void givenLegLinkedToAMatchOfOtherTeamsThanItsMatchup_whenAudited_thenAmbiguous() {
		// given
		PlayoffMatchup semi = bracket().get(0);
		Race leg = playoffLeg(semi, alpha, charlie);
		flushAndClear();

		// when
		var findings = findings(PHASE_GROUP, leg.getId());

		// then
		assertThat(findings).as("leg with disagreeing links").singleElement().satisfies(finding -> {
			assertThat(finding.resolution()).as("resolution").isEqualTo(AMBIGUOUS);
			assertThat(finding.evidence()).as("evidence").endsWith("which differ in phase or teams");
		});
	}

	@Test
	void givenMatchdayInAGroupOfAnotherPhase_whenAudited_thenAmbiguous() {
		// given
		SeasonPhase placement = seasonPhaseService.create(season.getId(), PhaseType.PLACEMENT, PhaseLayout.LEAGUE, 5,
				"Test_Audit Placement", regular.getRaceScoring(), regular.getMatchScoring(), SeasonFormat.LEAGUE,
				null, null, null, 1, null);
		SeasonPhaseGroup foreign = seasonPhaseGroupRepository.save(new SeasonPhaseGroup(placement, "Test_Audit G " + id, 1));
		Matchday grouped = matchdayRepository.save(new Matchday(regular, "Test_Audit Grouped " + id, 2));
		grouped.setGroup(foreign);
		flushAndClear();

		// when
		var findings = findings(PHASE_GROUP, "Test_Audit Grouped " + id);

		// then
		assertThat(findings).as("matchday group of another phase").singleElement().satisfies(finding -> {
			assertThat(finding.resolution()).as("resolution").isEqualTo(AMBIGUOUS);
			assertThat(finding.evidence()).as("evidence").startsWith("Group 'Test_Audit G " + id + "' belongs to phase 'Test_Audit Placement'");
		});
	}

	@Test
	void givenTwoMatchdaysWithOneSortOrder_whenAudited_thenTheSecondIsReported() {
		// given
		matchdayRepository.save(new Matchday(regular, "Test_Audit Order A " + id, 7));
		matchdayRepository.save(new Matchday(regular, "Test_Audit Order B " + id, 7));
		matchdayRepository.save(new Matchday(regular, "Test_Audit Order C " + id, 8));
		flushAndClear();

		// when
		var findings = findings(PHASE_GROUP, "Test_Audit Order");

		// then
		assertThat(findings).as("one shared sort order").singleElement().satisfies(finding -> {
			assertThat(finding.resolution()).as("resolution").isEqualTo(AMBIGUOUS);
			assertThat(finding.evidence()).as("evidence").startsWith("The matchday has sort order 7 like 'Test_Audit Order");
		});
	}

	@Test
	void givenMatchdayNotLoadedYet_whenComparingSortOrders_thenItsStoredValuesDecide() {
		// given
		var first = matchdayRepository.save(new Matchday(regular, "Test_Audit Lazy A " + id, 7));
		var same = matchdayRepository.save(new Matchday(regular, "Test_Audit Lazy B " + id, 7));
		var later = matchdayRepository.save(new Matchday(regular, "Test_Audit Lazy C " + id, 8));
		flushAndClear();
		var loaded = matchdayRepository.findById(first.getId()).orElseThrow();

		// when / then
		assertThat(loaded.sharesSortOrderWith(matchdayRepository.getReferenceById(same.getId()))).as("same number").isTrue();
		assertThat(loaded.sharesSortOrderWith(matchdayRepository.getReferenceById(later.getId()))).as("later number").isFalse();
	}

	@Test
	void givenSwissRoundWithoutGroup_whenAudited_thenAmbiguous() {
		// given
		regular.setLayout(PhaseLayout.GROUPS);
		regular.setFormat(SeasonFormat.SWISS);
		seasonPhaseGroupRepository.save(new SeasonPhaseGroup(regular, "Test_Audit Own " + id, 1));
		matchdayRepository.save(new Matchday(regular, "Test_Audit Ungrouped " + id, 2));
		flushAndClear();

		// when
		var findings = findings(PHASE_GROUP, "Test_Audit Ungrouped " + id);

		// then
		assertThat(findings).as("matchday without a group").singleElement().satisfies(finding -> {
			assertThat(finding.resolution()).as("resolution").isEqualTo(AMBIGUOUS);
			assertThat(finding.evidence()).as("evidence").contains("has no group, so the round editor skips it");
		});
	}

	@Test
	void givenMatchdayOfOneGroupAndAMatchAcrossGroups_whenAudited_thenBothAreReported() {
		// given
		regular.setLayout(PhaseLayout.GROUPS);
		var first = seasonPhaseGroupRepository.save(new SeasonPhaseGroup(regular, "Test_Audit One " + id, 1));
		var second = seasonPhaseGroupRepository.save(new SeasonPhaseGroup(regular, "Test_Audit Two " + id, 2));
		var homeTeam = testHelper.createTeam("Test Audit Cross Home " + id, "Test_CH_" + id);
		var awayTeam = testHelper.createTeam("Test Audit Cross Away " + id, "Test_CA_" + id);
		List.of(homeTeam, awayTeam).forEach(season::addTeam);
		placeIn(homeTeam, first);
		placeIn(awayTeam, second);
		var own = matchdayRepository.save(new Matchday(regular, "Test_Audit Own Day " + id, 2));
		own.setGroup(first);
		testHelper.createMatch(matchdayRepository.save(new Matchday(regular, "Test_Audit Cross " + id, 3)), homeTeam, awayTeam);
		flushAndClear();

		// when / then
		assertThat(findings(PHASE_GROUP, "Test_Audit Own Day " + id)).as("matchday of one group").singleElement()
				.satisfies(finding -> assertThat(finding.evidence()).contains("belongs to group 'Test_Audit One " + id + "' only"));
		assertThat(findings(PHASE_GROUP, "Test_Audit Cross " + id)).as("match across groups").singleElement()
				.satisfies(finding -> assertThat(finding.evidence()).contains("Test_CH_" + id, "Test_CA_" + id, "play in different groups"));
	}

	private void placeIn(Team team, SeasonPhaseGroup group) {
		var place = new PhaseTeam(regular, team);
		place.setGroup(group);
		phaseTeamRepository.save(place);
	}

	@Test
	void givenAliasThatIsAnotherDriversPsnId_whenAudited_thenAmbiguous() {
		// given
		var owner = testHelper.createDriver("Test_Audit_Owner_" + id, "Test Audit Owner");
		testHelper.createDriver("Test_Audit_Shared_" + id, "Test Audit Shared");
		owner.addAlias("test_audit_shared_" + id);
		flushAndClear();

		// when
		var findings = findings(DataAuditFinding.Category.DRIVER_NAMES, "Test_Audit_Owner_" + id);

		// then
		assertThat(findings).as("alias of one driver, PSN ID of another").singleElement()
				.satisfies(finding -> assertThat(finding.resolution()).isEqualTo(AMBIGUOUS));
	}

	@Test
	void givenLineupWithAnIdItsDriverDoesNotHave_whenAudited_thenOnlyThatRowIsReported() {
		// given
		var fixture = testHelper.createFullSeasonFixture("Test_Audit_Psn_" + id);
		var known = testHelper.createDriver("Test_Audit_Known_" + id, "Test Audit Known");
		known.addAlias("Test_Audit_Former_" + id);
		var unknown = testHelper.createDriver("Test_Audit_Unknown_" + id, "Test Audit Unknown");
		for (var driver : List.of(known, unknown)) {
			var row = new RaceLineup(fixture.race(), driver, fixture.homeTeam());
			row.setPsnId("test_audit_former_" + id);
			raceLineupRepository.save(row);
		}
		flushAndClear();

		// when / then
		assertThat(findings(DataAuditFinding.Category.DRIVER_NAMES, "Test_Audit_Unknown_" + id)).singleElement()
				.satisfies(finding -> assertThat(finding.resolution()).isEqualTo(AMBIGUOUS));
		assertThat(findings(DataAuditFinding.Category.DRIVER_NAMES, "Test_Audit_Known_" + id)).isEmpty();
	}

	@Test
	void givenSuccessionCycle_whenAudited_thenAmbiguousNamingTheCycle() {
		// given
		SeasonTeam alphaEntry = seasonTeam(alpha);
		SeasonTeam bravoEntry = seasonTeam(bravo);
		alphaEntry.setSuccessor(bravoEntry);
		bravoEntry.setSuccessor(alphaEntry);
		flushAndClear();

		// when
		var findings = findings(SUCCESSION, "Test_Audit_" + id);

		// then
		assertThat(findings).as("succession cycle").filteredOn(finding -> finding.evidence().startsWith("Succession cycle"))
				.singleElement().satisfies(finding -> {
					assertThat(finding.resolution()).as("resolution").isEqualTo(AMBIGUOUS);
					assertThat(finding.evidence()).as("evidence").contains(alpha.getShortName(), bravo.getShortName());
				});
	}

	@Test
	void givenReplacedTeamWhoseChainRunsIntoACycle_whenAudited_thenOnlyTheCycleIsReported() {
		// given
		seasonTeam(alpha).setSuccessor(seasonTeam(bravo));
		seasonTeam(bravo).setSuccessor(seasonTeam(charlie));
		seasonTeam(charlie).setSuccessor(seasonTeam(bravo));
		flushAndClear();

		// when
		var findings = findings(SUCCESSION, "Test_Audit_" + id);

		// then
		assertThat(findings).as("cycle finding").filteredOn(finding -> finding.evidence().startsWith("Succession cycle"))
				.singleElement().extracting(DataAuditFinding::evidence).asString()
				.doesNotContain(alpha.getShortName());
		assertThat(findings).as("findings about the team whose chain runs into the cycle")
				.noneMatch(finding -> finding.subject().startsWith(alpha.getShortName() + " in season"));
	}

	@Test
	void givenReplacedTeamThatStillHoldsItsPlace_whenAudited_thenReconstructibleMoveToTheSuccessor() {
		// given
		Team successor = testHelper.createTeam("Test Audit Successor " + id, "Test_AUS_" + id);
		season.addTeam(successor);
		seasonRepository.save(season);
		seasonTeam(charlie).setSuccessor(seasonTeam(successor));
		Match earlier = testHelper.createMatch(matchday, alpha, charlie);
		flushAndClear();

		// when
		var findings = findings(SUCCESSION, charlie.getShortName() + " in season");
		var rosterFindings = findings(PHASE_GROUP, earlier.getId());

		// then
		assertThat(findings).as("place of a replaced team").singleElement().satisfies(finding -> {
			assertThat(finding.resolution()).as("resolution").isEqualTo(RECONSTRUCTIBLE);
			assertThat(finding.correction()).as("correction").isEqualTo("Move the place to the successor " + successor.getShortName());
		});
		assertThat(rosterFindings).as("roster findings already covered by the succession finding").isEmpty();
	}

	@Test
	void givenLegacyDecisionWithoutHistory_whenAudited_thenUndeterminableAndTheMissingAdvancementReconstructible() {
		// given
		List<PlayoffMatchup> bracket = bracket();
		PlayoffMatchup semi = bracket.get(0);
		semi.setWinner(alpha);
		semi.setHomeScore(30);
		semi.setAwayScore(20);
		flushAndClear();

		// when
		var findings = findings(PLAYOFF, semi.getId());

		// then
		assertThat(findings).as("legacy decision").extracting(DataAuditFinding::resolution)
				.containsExactlyInAnyOrder(UNDETERMINABLE, RECONSTRUCTIBLE);
		assertThat(findings).as("legacy decision evidence").filteredOn(finding -> finding.resolution() == UNDETERMINABLE)
				.singleElement().extracting(DataAuditFinding::evidence).asString()
				.contains("outcome type and reason are unknown");
	}

	@Test
	void givenRecordedWinnerThatTrailsWithoutReason_whenAudited_thenAmbiguous() {
		// given
		List<PlayoffMatchup> bracket = bracket();
		PlayoffMatchup semi = bracket.get(0);
		decide(semi, alpha, 10, 20);
		bracket.get(2).setTeam1(alpha);
		flushAndClear();

		// when
		var findings = findings(PLAYOFF, semi.getId());

		// then
		assertThat(findings).as("winner without a lead or reason").singleElement().satisfies(finding -> {
			assertThat(finding.resolution()).as("resolution").isEqualTo(AMBIGUOUS);
			assertThat(finding.evidence()).as("evidence")
					.isEqualTo("The winner %s does not lead 10:20 and no reason is recorded".formatted(alpha.getShortName()));
		});
	}

	@Test
	void givenNextSlotHoldingAnotherTeam_whenAudited_thenAmbiguous() {
		// given
		List<PlayoffMatchup> bracket = bracket();
		PlayoffMatchup semi = bracket.get(0);
		decide(semi, alpha, 30, 20);
		bracket.get(2).setTeam1(charlie);
		flushAndClear();

		// when
		var findings = findings(PLAYOFF, semi.getId());

		// then
		assertThat(findings).as("advancement of another team").singleElement().satisfies(finding -> {
			assertThat(finding.resolution()).as("resolution").isEqualTo(AMBIGUOUS);
			assertThat(finding.evidence()).as("evidence").startsWith(
					"The winner is %s, but %s holds the slot".formatted(alpha.getShortName(), charlie.getShortName()));
		});
	}

	@Test
	void givenSlotFilledBeforeItsFeederHasTeams_whenAudited_thenNoPlayoffFinding() {
		// given
		List<PlayoffMatchup> bracket = bracket();
		PlayoffMatchup otherSemi = bracket.get(1);
		otherSemi.setTeam1(null);
		otherSemi.setTeam2(null);
		bracket.get(2).setTeam2(charlie);
		flushAndClear();

		// when
		var findings = findings(PLAYOFF, otherSemi.getId());

		// then
		assertThat(findings).as("findings for a pre-seeded slot").isEmpty();
	}

	@Test
	void givenABeatenTeamOutsideItsPlacementMatch_whenAudited_thenTheMissingPlaceIsReconstructibleAndAWrongOneAmbiguous() {
		// given
		List<PlayoffMatchup> bracket = bracket();
		PlayoffMatchup semi = bracket.get(0);
		PlayoffMatchup otherSemi = bracket.get(1);
		playoffService.addPlacementMatches(semi.getRound().getPlayoff().getId(), org.ctc.domain.model.PlacementMatches.ALL);
		decide(semi, alpha, 30, 20);
		decide(otherSemi, charlie, 30, 20);
		bracket.get(2).setTeam1(alpha);
		bracket.get(2).setTeam2(charlie);
		semi.getLoserNextMatchup().setTeam2(bravo);
		flushAndClear();

		// when
		var missing = findings(PLAYOFF, semi.getId());
		var wrong = findings(PLAYOFF, otherSemi.getId());

		// then
		assertThat(missing).as("beaten team without its placement match").singleElement().satisfies(finding -> {
			assertThat(finding.resolution()).as("resolution").isEqualTo(RECONSTRUCTIBLE);
			assertThat(finding.evidence()).as("evidence").startsWith("The loser " + bravo.getShortName() + " has not advanced to");
		});
		assertThat(wrong).as("placement slot held by another team").singleElement().satisfies(finding -> {
			assertThat(finding.resolution()).as("resolution").isEqualTo(AMBIGUOUS);
			assertThat(finding.evidence()).as("evidence").startsWith("The loser is Test_AUD_" + id + ", but " + bravo.getShortName());
		});
	}

	@Test
	void givenSemifinalMarkedAsNotPlayed_whenAudited_thenAmbiguous() {
		// given
		PlayoffMatchup semi = bracket().get(0);
		semi.setNotPlayed(true);
		flushAndClear();

		// when
		var findings = findings(PLAYOFF, semi.getId());

		// then
		assertThat(findings).singleElement().satisfies(finding -> {
			assertThat(finding.resolution()).isEqualTo(AMBIGUOUS);
			assertThat(finding.evidence()).startsWith("Marked as not played");
		});
	}

	@Test
	void givenSeedNumbersOutOfRange_whenAudited_thenEachIsReportedWithoutRepair() {
		// given
		var playoff = bracket().getFirst().getRound().getPlayoff();
		var zero = new org.ctc.domain.model.PlayoffSeed(playoff, alpha, 0);
		var high = new org.ctc.domain.model.PlayoffSeed(playoff, bravo, 200);
		var highest = new org.ctc.domain.model.PlayoffSeed(playoff, charlie, 199);
		for (var seed : List.of(zero, high, highest)) entityManager.persist(seed);
		flushAndClear();

		// when / then
		assertThat(findings(PLAYOFF, zero.getId())).singleElement().satisfies(finding -> {
			assertThat(finding.resolution()).isEqualTo(AMBIGUOUS);
			assertThat(finding.evidence()).isEqualTo("The seed number is 0, not between 1 and 199");
		});
		assertThat(findings(PLAYOFF, high.getId())).hasSize(1);
		assertThat(findings(PLAYOFF, highest.getId())).isEmpty();
		assertThat(entityManager.find(org.ctc.domain.model.PlayoffSeed.class, zero.getId()).getSeed()).isZero();
	}

	@Test
	void givenOneTeamInTwoFirstRoundSlots_whenAudited_thenAmbiguousNamingTheOtherMatchup() {
		// given
		List<PlayoffMatchup> bracket = bracket();
		bracket.get(0).setTeam1(charlie);
		flushAndClear();

		// when
		var findings = dataAuditService.audit().findings(PLAYOFF).stream()
				.filter(finding -> finding.subject().contains("Test_Audit Playoff " + id)).toList();

		// then
		assertThat(findings).as("team seated twice").singleElement().satisfies(finding -> assertThat(finding.evidence())
				.startsWith(charlie.getShortName() + " holds more than one first-round slot"));
	}

	@Test
	void givenAPlacementPhaseWithBracketLayoutButNoBracket_whenAudited_thenAmbiguousWithoutRepair() {
		// given
		var phase = new SeasonPhase(season, org.ctc.domain.model.PhaseType.PLACEMENT, org.ctc.domain.model.PhaseLayout.BRACKET, 50);
		entityManager.persist(phase);
		flushAndClear();

		// when
		var findings = findings(PHASE_GROUP, phase.getId());

		// then
		assertThat(findings).as("bracket outside a playoff").singleElement().satisfies(finding ->
				assertThat(finding.evidence()).isEqualTo("The phase has the BRACKET layout but no bracket"));
		assertThat(entityManager.find(SeasonPhase.class, phase.getId()).getLayout()).as("stored layout")
				.isEqualTo(org.ctc.domain.model.PhaseLayout.BRACKET);
	}

	@Test
	void givenOneTrackUsedTwiceAtHome_whenAudited_thenAmbiguousNamingBothLegs() {
		// given
		var track = new org.ctc.domain.model.Track("Test Audit Track " + id);
		entityManager.persist(track);
		var first = testHelper.createRace(matchday, testHelper.createMatch(matchday, alpha, bravo));
		var second = testHelper.createRace(matchday, testHelper.createMatch(matchday, alpha, charlie));
		var away = testHelper.createRace(matchday, testHelper.createMatch(matchday, bravo, charlie));
		List.of(first, second, away).forEach(race -> race.setTrack(track));
		flushAndClear();

		// when
		var findings = dataAuditService.audit().findings(Category.RACE_SETTINGS).stream()
				.filter(finding -> finding.evidence().contains(track.getName())).toList();

		// then
		assertThat(findings).as("track used twice by one home team").singleElement().satisfies(finding -> assertThat(
				finding.subject() + finding.evidence()).contains(first.getId().toString(), second.getId().toString()));

		// when
		entityManager.find(org.ctc.domain.model.Season.class, season.getId()).setHomeSelectionsOnce(false);
		flushAndClear();

		// then
		assertThat(dataAuditService.audit().findings(Category.RACE_SETTINGS)).as("a season without the limit")
				.noneMatch(finding -> finding.evidence().contains(track.getName()));
	}

	@org.junit.jupiter.params.ParameterizedTest
	@org.junit.jupiter.params.provider.CsvSource({"true, bye", "false, match without an opponent"})
	void givenTwoByesOrOpenMatchesOfOneTeam_whenAudited_thenAmbiguous(boolean bye, String kind) {
		// given
		for (int count = 0; count < 2; count++) testHelper.createMatch(matchday, alpha, null).setBye(bye);
		flushAndClear();

		// when
		var findings = dataAuditService.audit().findings(PAIRING).stream()
				.filter(finding -> finding.evidence().startsWith(alpha.getShortName() + " has more than one " + kind)).toList();

		// then
		assertThat(findings).as("second " + kind).hasSize(1);
	}

	@Test
	void givenStreamLinksThatAreNoWebAddress_whenAudited_thenMatchAndMatchupAreReportedUnchanged() {
		// given
		var matchups = bracket();
		matchups.get(0).setStreamLink("see Discord");
		matchups.get(1).setStreamLink("https://example.test/recording");
		Match match = testHelper.createMatch(matchday, alpha, bravo);
		match.setStreamLink("twitch.tv/ctc");
		flushAndClear();

		// when
		var findings = dataAuditService.audit().findings(Category.BROADCASTS);

		// then
		assertThat(findings).filteredOn(finding -> finding.correction().contains("match edit page")).hasSize(1);
		assertThat(findings).filteredOn(finding -> finding.correction().contains("matchup page")).hasSize(1);
		assertThat(findings).allSatisfy(finding -> assertThat(finding.evidence()).contains("website", "Discord"));
		assertThat(playoffMatchupRepository.findById(matchups.get(0).getId()).orElseThrow().getStreamLink()).isEqualTo("see Discord");
	}

	@Test
	void givenALinkOnAMatchWhoseMatchupHasNone_whenAudited_thenItIsReportedUntilTheMatchupHasOne() {
		// given
		var matchup = bracket().getFirst();
		Match match = testHelper.createMatch(matchday, alpha, bravo);
		match.setStreamLink("https://example.test/forgotten");
		testHelper.createRace(matchday, match).setPlayoffMatchup(matchup);
		flushAndClear();

		// when
		var findings = dataAuditService.audit().findings(Category.BROADCASTS);

		// then
		assertThat(findings).singleElement().satisfies(finding -> {
			assertThat(finding.correction()).contains("matchup page");
			assertThat(finding.evidence()).doesNotContain("example.test");
		});

		// when
		playoffMatchupRepository.findById(matchup.getId()).orElseThrow().setStreamLink("https://example.test/final");
		flushAndClear();

		// then
		assertThat(dataAuditService.audit().findings(Category.BROADCASTS)).isEmpty();
	}

	@Test
	void givenConsistentDecidedMatchup_whenAudited_thenNoPlayoffFinding() {
		// given
		List<PlayoffMatchup> bracket = bracket();
		PlayoffMatchup semi = bracket.get(0);
		decide(semi, alpha, 30, 20);
		bracket.get(2).setTeam1(alpha);
		flushAndClear();

		// when
		var findings = findings(PLAYOFF, semi.getId());

		// then
		assertThat(findings).as("findings for a consistent decided matchup").isEmpty();
	}

	@Test
	void givenInconsistentRecords_whenAudited_thenNothingIsChangedOrWritten() {
		// given
		Match stale = scoredMatch(alpha, bravo);
		matchRepository.findById(stale.getId()).orElseThrow().setHomeScore(99);
		testHelper.createMatch(matchday, bravo, alpha);
		List<PlayoffMatchup> bracket = bracket();
		bracket.get(0).setWinner(alpha);
		testHelper.createTeam("Test Audit Slug Three " + id, "Test_Slug3_" + id);
		testHelper.createTeam("Test Audit Slug Four " + id, "Test-Slug3-" + id);
		flushAndClear();
		var before = snapshot();

		// when
		var report = dataAuditService.audit();

		// then
		assertThat(report.total()).as("findings of the inconsistent records").isPositive();
		assertThat(entityManager.unwrap(Session.class).isDirty()).as("pending changes after the audit").isFalse();
		entityManager.flush();
		assertThat(snapshot()).as("stored rows after the audit").isEqualTo(before);
	}

	private Map<String, List<Map<String, Object>>> snapshot() {
		return Map.of(
				"matches", jdbcTemplate.queryForList("SELECT id, home_team_id, away_team_id, home_score, away_score, matchday_id FROM matches ORDER BY id"),
				"races", jdbcTemplate.queryForList("SELECT id, matchday_id, match_id, home_team_id, away_team_id FROM races ORDER BY id"),
				"playoff_matchups", jdbcTemplate.queryForList("SELECT id, team1_id, team2_id, winner_id, home_score, away_score, decision_history FROM playoff_matchups ORDER BY id"),
				"season_teams", jdbcTemplate.queryForList("SELECT id, successor_season_team_id FROM season_teams ORDER BY id"),
				"phase_teams", jdbcTemplate.queryForList("SELECT id, phase_id, team_id, group_id FROM phase_teams ORDER BY id"),
				"site_slugs", jdbcTemplate.queryForList("SELECT id, kind, slug, entity_id FROM site_slugs ORDER BY id"));
	}

    @Test
    void givenSyntheticLegacyActiveSeasons_whenAudited_thenReportTheAmbiguityWithoutChangingFlags() {
        // given
        var first = new Season("Test first legacy active");
        first.setId(UUID.randomUUID());
        first.setActive(true);
        var second = new Season("Test second legacy active");
        second.setId(UUID.randomUUID());
        second.setActive(true);
        // when
        var findings = DataAuditService.auditActiveSeasons(List.of(first, second));
        // then
        assertThat(findings).singleElement().satisfies(finding -> {
            assertThat(finding.category()).isEqualTo(Category.SEASON_CONFIGURATION);
            assertThat(finding.subject()).contains(first.getId().toString(), second.getId().toString());
        });
        assertThat(first.isActive()).isTrue();
        assertThat(second.isActive()).isTrue();
    }

	private List<DataAuditFinding> findings(Category category, Object subjectPart) {
		return dataAuditService.audit().findings(category).stream()
				.filter(finding -> finding.subject().contains(subjectPart.toString()))
				.toList();
	}

	private Match scoredMatch(Team home, Team away) {
		Match match = testHelper.createMatch(matchday, home, away);
		Race leg = testHelper.createRace(matchday, match);
		Driver homeDriver = testHelper.createDriver("Test_Audit_" + id + "_" + home.getShortName(), "Test Audit Home Driver");
		Driver awayDriver = testHelper.createDriver("Test_Audit_" + id + "_" + away.getShortName(), "Test Audit Away Driver");
		testHelper.createSeasonDriver(season, homeDriver, home);
		testHelper.createSeasonDriver(season, awayDriver, away);
		raceLineupRepository.save(new RaceLineup(leg, homeDriver, home));
		raceLineupRepository.save(new RaceLineup(leg, awayDriver, away));
		flushAndClear();
		raceService.saveResults(leg.getId(), List.of(
				new RaceService.RaceResultData(homeDriver.getId(), homeDriver.getPsnId(), null, 1, 1, true),
				new RaceService.RaceResultData(awayDriver.getId(), awayDriver.getPsnId(), null, 2, 2, false)));
		flushAndClear();
		return match;
	}

	private Race matchupRace(PlayoffMatchup matchup, int number) {
		Race race = new Race();
		race.setMatchday(matchdayRepository.save(new Matchday(matchup.getRound().getPlayoff().getPhase(),
				"Test_Audit PO " + number + " " + id, 20 + number)));
		race.setPlayoffMatchup(matchup);
		return raceRepository.save(race);
	}

	private static PlayoffMatchup bracketFinal(PlayoffMatchup semi) {
		return semi.getNextMatchup();
	}

	private Race playoffLeg(PlayoffMatchup matchup, Team home, Team away) {
		Matchday playoffDay = matchdayRepository.save(new Matchday(matchup.getRound().getPlayoff().getPhase(),
				"Test_Audit PO " + id, 10));
		Match match = testHelper.createMatch(playoffDay, home, away);
		Race leg = testHelper.createRace(playoffDay, match);
		leg.setPlayoffMatchup(matchup);
		return leg;
	}

	private List<PlayoffMatchup> bracket() {
		Team delta = testHelper.createTeam("Test Audit Delta " + id, "Test_AUD_" + id);
		season.addTeam(delta);
		seasonRepository.save(season);
		var playoff = playoffService.createPlayoff(season.getId(), "Test_Audit Playoff " + id, 4);
		var matchups = playoffMatchupRepository.findByRoundPlayoffId(playoff.getId()).stream()
				.sorted(Comparator.comparing((PlayoffMatchup m) -> m.getRound().getRoundIndex())
						.thenComparing(PlayoffMatchup::getBracketPosition))
				.toList();
		matchups.get(0).setTeam1(alpha);
		matchups.get(0).setTeam2(bravo);
		matchups.get(1).setTeam1(charlie);
		matchups.get(1).setTeam2(delta);
		return matchups;
	}

	private static void decide(PlayoffMatchup matchup, Team winner, int team1Total, int team2Total) {
		matchup.setWinner(winner);
		matchup.setHomeScore(team1Total);
		matchup.setAwayScore(team2Total);
		matchup.setDecisionHistory("2026-09-01T00:00:00Z DECIDED " + winner.getShortName());
	}

	private SeasonTeam seasonTeam(Team team) {
		return seasonRepository.findById(season.getId()).orElseThrow().getSeasonTeams().stream()
				.filter(entry -> entry.getTeam().getId().equals(team.getId()))
				.findFirst().orElseThrow();
	}

	private void flushAndClear() {
		entityManager.flush();
		entityManager.clear();
	}
}
