package org.ctc.discord.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.ctc.backup.lock.ImportLockService;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.exception.DiscordApiException;
import org.ctc.discord.exception.DiscordAuthException;
import org.ctc.discord.exception.DiscordMissingPermissionsException;
import org.ctc.discord.exception.DiscordNotFoundException;
import org.ctc.discord.exception.DiscordTransientException;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.SeasonTeamPerson;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonTeamPersonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.DriverOrganisationRule;
import org.ctc.domain.service.RosterMoved;
import org.ctc.integration.OutboundPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;

@ExtendWith(OutputCaptureExtension.class)
class TeamRoleServiceTest {
    private static final String GUILD = "100000000000000051";
    private static final String ACCOUNT = "300000000000000051";
    private static final String MAIN_ROLE = "400000000000000051";
    private static final String SUB_ROLE = "400000000000000052";
    private static final String RIVAL_ROLE = "400000000000000053";
    private static final String MANAGER_ROLE = "400000000000000054";
    private static final String STAFF_ROLE = "400000000000000055";

    private final DiscordRestClient discord = mock(DiscordRestClient.class);
    private final DiscordGlobalConfigRepository configs = mock(DiscordGlobalConfigRepository.class);
    private final DriverRepository drivers = mock(DriverRepository.class);
    private final SeasonRepository seasons = mock(SeasonRepository.class);
    private final TeamRepository teams = mock(TeamRepository.class);
    private final SeasonDriverRepository registrations = mock(SeasonDriverRepository.class);
    private final SeasonTeamPersonRepository people = mock(SeasonTeamPersonRepository.class);
    private final RosterMoves moves = mock(RosterMoves.class);
    private final ImportLockService imports = new ImportLockService(Duration.ofSeconds(1));
    private final DiscordGlobalConfig config = new DiscordGlobalConfig();
    private final Season season = new Season();
    private final Team main = team("TMN", MAIN_ROLE);
    private final Team sub = team("TMN A", SUB_ROLE);
    private final Team rival = team("TRV", RIVAL_ROLE);
    private final Driver driver = driver("Test_Falk", ACCOUNT);

    @BeforeEach
    void setUp() throws Exception {
        config.setGuildId(GUILD);
        config.setTeamManagerRoleId(MANAGER_ROLE);
        config.setIncidentStaffRoleIds(STAFF_ROLE + ",400000000000000056");
        when(configs.findFirstByOrderByIdAsc()).thenReturn(config);
        season.setId(UUID.randomUUID());
        season.setActive(true);
        when(seasons.findById(season.getId())).thenReturn(Optional.of(season));
        when(seasons.findByActiveTrue()).thenReturn(Optional.of(season));
        sub.setParentTeam(main);
        main.getSubTeams().add(sub);
        member(MAIN_ROLE, SUB_ROLE);
    }

    @Test
    void givenDriverInTheRoster_whenApplying_thenGivesTheRoleOfHisTeam() throws Exception {
        registered(main, true);

        var report = apply(joined(driver));

        verify(discord).addMemberRole(GUILD, ACCOUNT, MAIN_ROLE);
        verifyNoMoreInteractions(discord);
        assertThat(report).isEqualTo(new RoleReport(List.of("Test_Falk has the Discord role of TMN"), List.of()));
    }

    @Test
    void givenSubTeamWithoutARole_whenApplying_thenGivesThatOfItsParent() throws Exception {
        sub.setDiscordRoleId(null);
        registered(sub, true);

        assertThat(apply(joined(driver)).notes()).containsExactly("Test_Falk has the Discord role of TMN");
        verify(discord).addMemberRole(GUILD, ACCOUNT, MAIN_ROLE);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void givenDriverLeftTheRoster_whenApplying_thenRemovesEveryRoleOfTheOrganisation(boolean stillRegistered) throws Exception {
        if (stillRegistered) registered(main, false);

        var report = apply(left(driver, main));

        verify(discord).removeMemberRole(GUILD, ACCOUNT, MAIN_ROLE);
        verify(discord).removeMemberRole(GUILD, ACCOUNT, SUB_ROLE);
        verify(discord, never()).addMemberRole(any(), any(), any());
        assertThat(report.notes()).containsExactly("Test_Falk no longer has the Discord role of TMN", "Test_Falk no longer has the Discord role of TMN A");
        assertThat(report.warnings()).isEmpty();
    }

    @Test
    void givenReplacedTeam_whenLeaving_thenRemovesTheRoleOfTheSuccessorToo() throws Exception {
        var successor = team("TSC", RIVAL_ROLE);
        var place = new SeasonTeam(season, successor);
        var old = new SeasonTeam(season, main);
        old.setSuccessor(place);
        season.getSeasonTeams().addAll(List.of(old, place));
        member(RIVAL_ROLE);

        assertThat(apply(left(driver, main)).notes()).containsExactly("Test_Falk no longer has the Discord role of TSC");
    }

    @Test
    void givenDriverWithoutTheRole_whenLeaving_thenNothingIsRemoved() throws Exception {
        member("400000000000000099");

        assertThat(apply(left(driver, main)).notes()).containsExactly("Test_Falk did not have the Discord role of TMN");
        verify(discord, never()).removeMemberRole(any(), any(), any());
    }

    @Test
    void givenDriverPutBackMeanwhile_whenApplyingTheRemoval_thenHeKeepsTheRole() throws Exception {
        registered(main, true);

        assertThat(apply(left(driver, main)).notes()).containsExactly("Test_Falk has the Discord role of TMN");
        verify(discord, never()).removeMemberRole(any(), any(), any());
    }

    @Test
    void givenMoveToAnotherOrganisation_whenApplying_thenSwapsTheRoles() throws Exception {
        registered(rival, true);
        member(MAIN_ROLE);

        var report = apply(left(driver, main));

        verify(discord).addMemberRole(GUILD, ACCOUNT, RIVAL_ROLE);
        verify(discord).removeMemberRole(GUILD, ACCOUNT, MAIN_ROLE);
        assertThat(report.notes()).containsExactly("Test_Falk has the Discord role of TRV", "Test_Falk no longer has the Discord role of TMN");
    }

    @Test
    void givenBothTeamsShareOneRole_whenMoving_thenTheRoleStays() throws Exception {
        rival.setDiscordRoleId(MAIN_ROLE);
        registered(rival, true);

        apply(left(driver, main));

        verify(discord, never()).removeMemberRole(GUILD, ACCOUNT, MAIN_ROLE);
        verify(discord).removeMemberRole(GUILD, ACCOUNT, SUB_ROLE);
    }

    @Test
    void givenTeamManager_whenLeavingTheRoster_thenKeepsTheRoleAndSaysSo() throws Exception {
        member(MAIN_ROLE, MANAGER_ROLE);

        var report = apply(left(driver, main));

        verify(discord, never()).removeMemberRole(any(), any(), any());
        assertThat(report.warnings()).containsExactly(
                "Test_Falk keeps the Discord role of TMN, because the account belongs to a team manager or contact");
    }

    @Test
    void givenContactOfTheOrganisation_whenLeavingTheRoster_thenKeepsTheRole() throws Exception {
        contact(sub);

        assertThat(apply(left(driver, main)).warnings()).containsExactly(
                "Test_Falk keeps the Discord role of TMN, because the account belongs to a team manager or contact",
                "Test_Falk keeps the Discord role of TMN A, because the account belongs to a team manager or contact");
        verify(discord, never()).removeMemberRole(any(), any(), any());
    }

    @Test
    void givenContactOfAnotherOrganisation_whenLeavingTheRoster_thenLosesTheRole() throws Exception {
        contact(rival);

        apply(left(driver, main));

        verify(discord).removeMemberRole(GUILD, ACCOUNT, MAIN_ROLE);
    }

    @Test
    void givenDriverWithoutAccount_whenApplying_thenSaysSoWithoutACall() {
        driver.setDiscordUserId(null);
        registered(main, true);

        assertThat(apply(joined(driver))).isEqualTo(new RoleReport(List.of("Test_Falk has no Discord account here. No role was changed"), List.of()));
        verifyNoInteractions(discord);
    }

    @Test
    void givenTeamWithoutRole_whenApplying_thenSaysWhereToChooseIt() {
        main.setDiscordRoleId(" ");
        registered(main, true);

        assertThat(apply(joined(driver)).warnings()).containsExactly("TMN has no Discord role. Choose it on the team page");
        verifyNoInteractions(discord);
    }

    @ParameterizedTest
    @ValueSource(strings = {MANAGER_ROLE, STAFF_ROLE, "400000000000000056", GUILD})
    void givenRoleOfManagementOnATeam_whenApplying_thenNeverTouched(String role) throws Exception {
        main.setDiscordRoleId(role);
        sub.setDiscordRoleId(null);
        member(role);
        registered(main, true);
        String text = "The Discord role of TMN is also a management or staff role. It was not changed";

        assertThat(apply(joined(driver)).warnings()).containsExactly(text);
        when(registrations.findBySeasonIdAndDriverId(season.getId(), driver.getId())).thenReturn(Optional.empty());
        assertThat(apply(left(driver, main)).warnings()).contains(text);

        verify(discord, never()).addMemberRole(any(), any(), any());
        verify(discord, never()).removeMemberRole(any(), any(), any());
    }

    @Test
    void givenAccountNotOnTheServer_whenJoiningOrLeaving_thenSaysSo() throws Exception {
        registered(main, true);
        var unknown = new DiscordNotFoundException("gone", null, 10007);
        doThrow(unknown).when(discord).addMemberRole(any(), any(), any());
        when(discord.fetchMemberRoleIds(GUILD, ACCOUNT)).thenThrow(unknown);
        String text = "The Discord account of Test_Falk is not on the server";

        assertThat(apply(joined(driver)).warnings()).containsExactly(text);
        when(registrations.findBySeasonIdAndDriverId(season.getId(), driver.getId())).thenReturn(Optional.empty());
        assertThat(apply(left(driver, main)).warnings()).containsExactly(text);
    }

    @Test
    void givenDeletedRole_whenJoining_thenSaysWhereToChooseAnother() throws Exception {
        registered(main, true);
        doThrow(new DiscordNotFoundException("gone", null, 10011)).when(discord).addMemberRole(any(), any(), any());

        assertThat(apply(joined(driver)).warnings()).containsExactly("The Discord role of TMN no longer exists. Choose another on the team page");
    }

    @Test
    void givenRoleAboveTheBot_whenJoining_thenNamesRightAndPosition() throws Exception {
        registered(main, true);
        String text = "The bot may not change the Discord role of TMN. Check \"Manage Roles\" and the position of its role";
        for (DiscordApiException refused : List.of(new DiscordMissingPermissionsException("no", null), new DiscordAuthException("no", null, true))) {
            doThrow(refused).when(discord).addMemberRole(any(), any(), any());

            assertThat(apply(joined(driver)).warnings()).containsExactly(text);
        }
    }

    @Test
    void givenDiscordStopsAnswering_whenApplyingSeveral_thenTheRestIsNamedWithoutAnotherCall(CapturedOutput output) throws Exception {
        var second = driver("Test_Kolb", "300000000000000052");
        registered(main, true);
        registered(second, main, true);
        doThrow(new DiscordTransientException("slow", null)).when(discord).addMemberRole(any(), any(), any());

        var report = apply(joined(driver), joined(second));

        verify(discord).addMemberRole(any(), any(), any());
        assertThat(report.notes()).isEmpty();
        assertThat(report.warnings()).containsExactly("The Discord role of Test_Falk was not changed. Change it in Discord",
                "The Discord role of Test_Kolb was not changed. Change it in Discord");
        assertThat(output).contains(driver.getId().toString(), "TRANSIENT").doesNotContain(ACCOUNT, "Test_Falk");
    }

    @Test
    void givenIntegrationsOffOrRestoreOrNoServer_whenApplying_thenNothingIsCalled() {
        registered(main, true);
        String text = "The Discord role of Test_Falk was not changed. Change it in Discord";
        when(moves.drain()).thenReturn(List.of(joined(driver)));

        assertThat(service(false).applyMoves().warnings()).containsExactly(text);
        imports.tryLock();
        assertThat(service(true).applyMoves().warnings()).containsExactly(text);
        imports.unlock();
        config.setGuildId(" ");
        assertThat(service(true).applyMoves().warnings()).containsExactly(text);

        verifyNoInteractions(discord);
    }

    @Test
    void givenSeasonThatIsNotActive_whenApplying_thenNothingHappens() {
        season.setActive(false);
        registered(main, true);

        assertThat(apply(joined(driver), left(driver, main))).isEqualTo(new RoleReport(List.of(), List.of()));
        verifyNoInteractions(discord);
    }

    @Test
    void givenCorrectedAccount_whenRelinking_thenTheWrongOneLosesTheRole() throws Exception {
        registered(main, true);
        String wrong = "300000000000000059";
        when(discord.fetchMemberRoleIds(GUILD, wrong)).thenReturn(Set.of(MAIN_ROLE));

        var report = service(true).relink(driver.getId(), wrong);

        verify(discord).removeMemberRole(GUILD, wrong, MAIN_ROLE);
        verify(discord).addMemberRole(GUILD, ACCOUNT, MAIN_ROLE);
        assertThat(report.notes()).containsExactly("The earlier Discord account of Test_Falk no longer has the Discord role of TMN",
                "Test_Falk has the Discord role of TMN");
    }

    @Test
    void givenNoAnswer_whenCorrectingAnAccount_thenTheEarlierOneIsNamedOnThePageOnly(CapturedOutput output) throws Exception {
        registered(main, true);
        String wrong = "300000000000000059";
        when(discord.fetchMemberRoleIds(GUILD, wrong)).thenThrow(new DiscordTransientException("slow", null));

        assertThat(service(true).relink(driver.getId(), wrong).warnings()).containsExactly(
                "The earlier Discord account of Test_Falk, ID " + wrong + ", may still have the Discord role of TMN. Remove it in Discord",
                "The Discord role of Test_Falk was not changed. Change it in Discord");
        assertThat(output).doesNotContain(wrong);
    }

    @Test
    void givenEarlierAccountNotOnTheServer_whenCorrectingIt_thenThePresentOneIsNotBlamed() throws Exception {
        registered(main, true);
        String wrong = "300000000000000059";
        when(discord.fetchMemberRoleIds(GUILD, wrong)).thenThrow(new DiscordNotFoundException("gone", null, 10013));

        var report = service(true).relink(driver.getId(), wrong);

        assertThat(report.warnings()).containsExactly("The earlier Discord account of Test_Falk is not on the server");
        assertThat(report.notes()).containsExactly("Test_Falk has the Discord role of TMN");
    }

    @Test
    void givenDriverRemovedDuringTheRun_whenHisTurnComes_thenHeGetsNoRole() throws Exception {
        var second = driver("Test_Kolb", "300000000000000052");
        registered(main, true);
        registered(second, main, true);
        doAnswer(call -> {
            when(registrations.findBySeasonIdAndDriverId(season.getId(), second.getId())).thenReturn(Optional.empty());
            return null;
        }).when(discord).addMemberRole(GUILD, ACCOUNT, MAIN_ROLE);

        apply(joined(driver), joined(second));

        verify(discord, never()).addMemberRole(GUILD, "300000000000000052", MAIN_ROLE);
    }

    @Test
    void givenTwoRuns_whenTheFirstIsStillCalling_thenTheSecondWaits() throws Exception {
        registered(main, true);
        var service = service(true);
        var calling = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            calling.countDown();
            release.await(10, TimeUnit.SECONDS);
            return null;
        }).when(discord).addMemberRole(any(), any(), any());
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            workers.submit(() -> service.give(driver.getId()));
            assertThat(calling.await(10, TimeUnit.SECONDS)).isTrue();
            var second = workers.submit(() -> service.give(driver.getId()));
            assertThatThrownBy(() -> second.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            verify(discord).addMemberRole(any(), any(), any());
            release.countDown();
            assertThat(second.get(10, TimeUnit.SECONDS).notes()).hasSize(1);
        } finally {
            release.countDown();
        }
    }

    @Test
    void givenClearedAccount_whenRelinking_thenOnlyTheRemovalIsReported() throws Exception {
        driver.setDiscordUserId(null);
        registered(main, true);
        member(MAIN_ROLE);

        assertThat(service(true).relink(driver.getId(), ACCOUNT)).isEqualTo(new RoleReport(
                List.of("The earlier Discord account of Test_Falk no longer has the Discord role of TMN"), List.of()));
    }

    @Test
    void givenDriverOutsideARoster_whenRelinking_thenNoRoleChanges() {
        registered(main, false);

        assertThat(service(true).relink(driver.getId(), "300000000000000059")).isEqualTo(new RoleReport(List.of(), List.of()));
        assertThat(service(true).give(driver.getId())).isEqualTo(new RoleReport(List.of(), List.of()));
        verifyNoInteractions(discord);
    }

    private RoleReport apply(RosterMoved... events) {
        when(moves.drain()).thenReturn(Arrays.asList(events));
        return service(true).applyMoves();
    }

    private TeamRoleService service(boolean outbound) {
        return new TeamRoleService(moves, drivers, seasons, teams, registrations, people,
                new DriverOrganisationRule(mock(RaceResultRepository.class), mock(RaceLineupRepository.class), registrations), configs, discord,
                new OutboundPolicy(outbound, new MockEnvironment()), imports, mock(EntityManager.class), mock(PlatformTransactionManager.class));
    }

    private RosterMoved joined(Driver who) {
        return new RosterMoved(season.getId(), who.getId(), null);
    }

    private RosterMoved left(Driver who, Team team) {
        return new RosterMoved(season.getId(), who.getId(), team.getId());
    }

    private void registered(Team team, boolean inRoster) {
        registered(driver, team, inRoster);
    }

    private void registered(Driver who, Team team, boolean inRoster) {
        var registration = new SeasonDriver(season, who, team);
        registration.setInRoster(inRoster);
        when(registrations.findBySeasonIdAndDriverId(season.getId(), who.getId())).thenReturn(Optional.of(registration));
    }

    private void contact(Team team) {
        var person = new SeasonTeamPerson(new SeasonTeam(season, team));
        person.setDiscordUserId(ACCOUNT);
        when(people.findBySeasonTeamSeasonIdOrderBySortIndexAsc(season.getId())).thenReturn(List.of(person));
    }

    private void member(String... roles) throws DiscordApiException {
        when(discord.fetchMemberRoleIds(GUILD, ACCOUNT)).thenReturn(Set.of(roles));
    }

    private Driver driver(String psnId, String account) {
        var created = new Driver(psnId, psnId);
        created.setId(UUID.randomUUID());
        created.setDiscordUserId(account);
        when(drivers.findById(created.getId())).thenReturn(Optional.of(created));
        return created;
    }

    private Team team(String shortName, String role) {
        var created = new Team("Test " + shortName, shortName);
        created.setId(UUID.randomUUID());
        created.setDiscordRoleId(role);
        when(teams.findById(created.getId())).thenReturn(Optional.of(created));
        return created;
    }
}
