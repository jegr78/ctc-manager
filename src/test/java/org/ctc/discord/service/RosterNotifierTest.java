package org.ctc.discord.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.stream.IntStream;
import org.ctc.backup.lock.ImportLockService;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.exception.DiscordAuthException;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.RosterRequest;
import org.ctc.domain.model.RosterRequestKind;
import org.ctc.domain.model.RosterRequestStatus;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TeamPickChannelBinding;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.RosterRequestRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.repository.TeamPickChannelBindingRepository;
import org.ctc.domain.service.DriverOrganisationRule;
import org.ctc.domain.service.PickSessionEpoch;
import org.ctc.domain.service.RosterDecided;
import org.ctc.domain.service.RosterRequestsReceived;
import org.ctc.integration.OutboundPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;

@ExtendWith(OutputCaptureExtension.class)
class RosterNotifierTest {
    private static final String GUILD = "100000000000000041";
    private static final String MANAGEMENT = "200000000000000041";
    private static final String MAIN_CHANNEL = "200000000000000042";
    private static final String SUB_CHANNEL = "200000000000000043";

    private final DiscordGlobalConfigRepository configs = mock(DiscordGlobalConfigRepository.class);
    private final RosterRequestRepository requests = mock(RosterRequestRepository.class);
    private final TeamPickChannelBindingRepository bindings = mock(TeamPickChannelBindingRepository.class);
    private final SeasonDriverRepository registrations = mock(SeasonDriverRepository.class);
    private final DiscordRestClient discord = mock(DiscordRestClient.class);
    private final ImportLockService imports = new ImportLockService(Duration.ofSeconds(1));
    private final PickSessionEpoch epoch = new PickSessionEpoch();
    private final Queue<Runnable> background = new ArrayDeque<>();
    private final DiscordGlobalConfig config = new DiscordGlobalConfig();
    private final UUID batch = UUID.randomUUID();
    private final Season season = new Season();
    private final Team main = team("TMN");
    private final Team sub = team("TMN A");
    private final Team rival = team("TRV");

    @BeforeEach
    void bindTwoChannelsOfOneTeam() {
        config.setGuildId(GUILD);
        config.setSignupChannelId(MANAGEMENT);
        when(configs.findFirstByOrderByIdAsc()).thenReturn(config);
        season.setId(UUID.randomUUID());
        season.setName("Test Season");
        season.setYear(2091);
        season.setNumber(1);
        sub.setParentTeam(main);
        bind(MAIN_CHANNEL, main);
        bind(SUB_CHANNEL, sub);
    }

    @Test
    void givenChannel_whenATeamSendsChanges_thenManagementLearnsTheirNumberInTheBackground() throws Exception {
        // given
        sent(add("Test_Driver"), add("Test_Other"));
        when(requests.countByStatus(RosterRequestStatus.OPEN)).thenReturn(7L);

        // when
        notifier(true, background::add).onReceived(new RosterRequestsReceived(batch));

        // then
        verifyNoInteractions(discord);

        // when
        background.remove().run();

        // then
        assertThat(messages(MANAGEMENT, 1)).containsExactly("New roster requests: `TMN` for 2091 | #1 | Test Season, 2 changes. Open roster requests: 7");
    }

    @Test
    void givenOneChangeAndMarkupInTheTeamName_whenSent_thenSingularAndPlainText() throws Exception {
        // given
        main.setShortName("`@everyone");
        sent(add("Test_Driver"));
        when(requests.countByStatus(RosterRequestStatus.OPEN)).thenReturn(1L);

        // when
        notifier(true, Runnable::run).onReceived(new RosterRequestsReceived(batch));

        // then
        assertThat(messages(MANAGEMENT, 1)).containsExactly("New roster requests: `'@everyone` for 2091 | #1 | Test Season, 1 change. Open roster requests: 1");
    }

    @Test
    void givenDecisionsOfEveryKind_whenAnnounced_thenOneMessageListsEachDriverAndTheOutcome() throws Exception {
        // given
        var approvedRename = request(RosterRequestKind.RENAME, driver("Test_New"), "Test_New");
        var rejectedRename = rejected(request(RosterRequestKind.RENAME, driver("Test_Old"), "Test_Wish"), "Use *one*\n name @everyone");
        var event = decided(add("Test_Driver"), rejected(add("Test_Typed"), "Not yet"), request(RosterRequestKind.BRING_BACK, driver("Test_Back"), null),
                approvedRename, rejectedRename);

        // when
        notifier(true, Runnable::run).onDecided(event);

        // then
        assertThat(messages(MAIN_CHANNEL, 1)).containsExactly("""
                Roster of TMN for Test Season (2091)
                + add Test\\_Driver: approved
                + add Test\\_Typed: rejected: Not yet
                bring back Test\\_Back: approved
                PSN ID changed to Test\\_New: approved
                rename Test\\_Old to Test\\_Wish: rejected: Use \\*one\\* name @\u200beveryone""");
    }

    @Test
    void givenApprovedRemovals_whenAnnounced_thenTheEffectIsNamedOnlyIfTheRegistrationShowsIt() throws Exception {
        // given
        var left = driver("Left");
        var inactive = driver("Inactive");
        var elsewhere = driver("Elsewhere");
        register(inactive, main).setInRoster(false);
        register(elsewhere, rival);
        var event = decided(request(RosterRequestKind.REMOVE, left, null), request(RosterRequestKind.REMOVE, inactive, null),
                request(RosterRequestKind.REMOVE, elsewhere, null), rejected(request(RosterRequestKind.REMOVE, left, null), "Still needed"));

        // when
        notifier(true, Runnable::run).onDecided(event);

        // then
        assertThat(messages(MAIN_CHANNEL, 1)).containsExactly("""
                Roster of TMN for Test Season (2091)
                - remove Left: approved, left the roster
                - remove Inactive: approved, no longer active
                - remove Elsewhere: approved
                - remove Left: rejected: Still needed""");
    }

    @Test
    void givenRequestsFromTwoChannels_whenDecidedTogether_thenEachChannelGetsItsOwn() throws Exception {
        // given
        var fromSub = add("Second");
        fromSub.setChannelId(SUB_CHANNEL);

        // when
        notifier(true, Runnable::run).onDecided(decided(add("First"), fromSub, add("Third")));

        // then
        assertThat(messages(MAIN_CHANNEL, 2)).containsExactly("Roster of TMN for Test Season (2091)\n+ add First: approved\n+ add Third: approved");
        assertThat(messages(SUB_CHANNEL, 2)).containsExactly("Roster of TMN for Test Season (2091)\n+ add Second: approved");
    }

    @Test
    void givenAChannelThatIsUnboundOrBelongsToAnotherTeam_whenDecided_thenNothingIsSentThere() {
        // given
        var event = decided(add("Test_Driver"));

        // when
        bind(MAIN_CHANNEL, rival);
        notifier(true, Runnable::run).onDecided(event);
        when(bindings.findBySeasonIdAndGuildIdAndChannelId(season.getId(), GUILD, MAIN_CHANNEL)).thenReturn(Optional.empty());
        notifier(true, Runnable::run).onDecided(event);

        // then
        verifyNoInteractions(discord);
    }

    @Test
    void givenRequestsOfTwoTeamsFromOneChannel_whenDecidedTogether_thenOnlyThoseOfTheBoundTeamAreAnnounced() throws Exception {
        // given
        var foreign = add("Foreign");
        foreign.setTeam(rival);

        // when
        notifier(true, Runnable::run).onDecided(decided(foreign, add("First")));
        notifier(true, Runnable::run).onDecided(decided(add("Second"), foreign));

        // then
        assertThat(messages(MAIN_CHANNEL, 2)).containsExactly("Roster of TMN for Test Season (2091)\n+ add First: approved",
                "Roster of TMN for Test Season (2091)\n+ add Second: approved");
    }

    @Test
    void givenANewDriverLinkedToAnExistingOne_whenAnnounced_thenTheLineNamesBothOnlyIfTheyDiffer() throws Exception {
        // given
        var event = decided(request(RosterRequestKind.ADD, driver("Known_One"), "Typed_One"), request(RosterRequestKind.ADD, driver("Same"), "Same"),
                request(RosterRequestKind.ADD, driver("Chosen"), null),
                rejected(request(RosterRequestKind.ADD, driver("Known_Two"), "Typed_Two"), "Not yet"));

        // when
        notifier(true, Runnable::run).onDecided(event);

        // then
        assertThat(messages(MAIN_CHANNEL, 1)).containsExactly("""
                Roster of TMN for Test Season (2091)
                + add Known\\_One (sent as Typed\\_One): approved
                + add Same: approved
                + add Chosen: approved
                + add Known\\_Two (sent as Typed\\_Two): rejected: Not yet""");
    }

    @Test
    void givenManyLongReasons_whenAnnounced_thenTheTextSplitsBetweenLinesAndEveryPartHasItsOwnNonce() throws Exception {
        // given
        var event = decided(IntStream.range(0, 9).mapToObj(number -> rejected(add("Driver_" + number), "x".repeat(300))).toArray(RosterRequest[]::new));

        // when
        notifier(true, Runnable::run).onDecided(event);

        // then
        var parts = messages(MAIN_CHANNEL, 2);
        assertThat(parts).hasSize(2).allSatisfy(part -> assertThat(part).hasSizeLessThan(2000));
        assertThat(String.join("\n", parts).lines()).hasSize(10).startsWith("Roster of TMN for Test Season (2091)")
                .endsWith("+ add Driver\\_8: rejected: " + "x".repeat(300));
        var nonces = ArgumentCaptor.forClass(String.class);
        verify(discord, atLeast(1)).createBotMessage(any(), nonces.capture(), any());
        assertThat(nonces.getAllValues()).doesNotHaveDuplicates().allSatisfy(nonce -> assertThat(nonce).hasSizeLessThanOrEqualTo(25));
    }

    @Test
    void givenNoConfigurationDisabledOutboundOrDeletedRequests_whenAnnounced_thenNothingIsSent() {
        // given
        sent(add("Test_Driver"));
        var decided = decided(add("Test_Driver"));

        // when
        announce(notifier(false, Runnable::run), decided);
        notifier(true, Runnable::run).onReceived(new RosterRequestsReceived(UUID.randomUUID()));
        notifier(true, Runnable::run).onDecided(new RosterDecided(List.of(UUID.randomUUID())));
        config.setSignupChannelId(null);
        notifier(true, Runnable::run).onReceived(new RosterRequestsReceived(batch));
        when(configs.findFirstByOrderByIdAsc()).thenReturn(null);
        announce(notifier(true, Runnable::run), decided);

        // then
        verifyNoInteractions(discord);
    }

    @Test
    void givenARestoreRunningOrSinceTheEvent_whenTheNoticeIsDue_thenItIsSkippedWithoutReading() {
        // given
        var decided = decided(add("Test_Driver"));
        var notifier = notifier(true, background::add);
        announce(notifier, decided);
        epoch.afterRestore(null);

        // when
        while (!background.isEmpty()) background.remove().run();
        announce(notifier, decided);
        assertThat(imports.tryLock()).isTrue();
        while (!background.isEmpty()) background.remove().run();

        // then
        verifyNoInteractions(discord, configs, requests, bindings);
    }

    @Test
    void givenFailures_whenAnnounced_thenTheyAreLoggedWithIdsOnlyAndTheOtherChannelStillGetsItsMessage(CapturedOutput output) throws Exception {
        // given
        sent(add("Test_Driver"));
        var first = rejected(add("Test_Driver"), "Secret reason");
        var second = add("Test_Other");
        second.setChannelId(SUB_CHANNEL);
        var decided = decided(first, second);
        when(discord.createBotMessage(eq(MANAGEMENT), any(), any())).thenThrow(new IllegalStateException("Test_Driver"));
        when(discord.createBotMessage(eq(MAIN_CHANNEL), any(), any())).thenThrow(new DiscordAuthException("Secret reason", null));
        Executor stopped = task -> { throw new RejectedExecutionException("stopped"); };

        // when / then
        assertThatCode(() -> announce(notifier(true, Runnable::run), decided)).doesNotThrowAnyException();
        assertThat(messages(SUB_CHANNEL, 3)).hasSize(1);
        assertThatCode(() -> announce(notifier(true, stopped), decided)).doesNotThrowAnyException();
        assertThat(output.getOut()).contains("The notice for roster batch " + batch + " was not sent: IllegalStateException",
                        "The notice for roster requests [" + first.getId() + "] was not sent: DiscordAuthException",
                        "The notice for roster batch " + batch + " was not sent: RejectedExecutionException",
                        "The notice for roster requests [" + first.getId() + ", " + second.getId() + "] was not sent: RejectedExecutionException")
                .doesNotContain("Test_Driver", "Test_Other", "Secret reason", "TMN", MANAGEMENT, MAIN_CHANNEL, first.getSubmittedBy());
    }

    private void announce(RosterNotifier notifier, RosterDecided decided) {
        notifier.onReceived(new RosterRequestsReceived(batch));
        notifier.onDecided(decided);
    }

    private RosterNotifier notifier(boolean outbound, Executor executor) {
        return new RosterNotifier(configs, requests, bindings, registrations,
                new DriverOrganisationRule(mock(RaceResultRepository.class), mock(RaceLineupRepository.class), registrations),
                new BackgroundNotices("roster", new OutboundPolicy(outbound, new MockEnvironment()), discord, mock(PlatformTransactionManager.class),
                        imports, epoch, executor));
    }

    /** The texts for one channel, of {@code total} messages for all channels. */
    private List<String> messages(String channel, int total) throws Exception {
        var channels = ArgumentCaptor.forClass(String.class);
        var contents = ArgumentCaptor.forClass(String.class);
        verify(discord, times(total)).createBotMessage(channels.capture(), any(), contents.capture());
        return IntStream.range(0, total).filter(index -> channels.getAllValues().get(index).equals(channel)).mapToObj(contents.getAllValues()::get).toList();
    }

    private void sent(RosterRequest... rows) {
        when(requests.findByBatchIdOrderByPosition(batch)).thenReturn(List.of(rows));
    }

    private RosterDecided decided(RosterRequest... rows) {
        var ids = List.of(rows).stream().map(RosterRequest::getId).toList();
        when(requests.findByIdInOrderBySubmittedAtAscPositionAsc(ids)).thenReturn(List.of(rows));
        return new RosterDecided(ids);
    }

    private RosterRequest add(String psnId) {
        return request(RosterRequestKind.ADD, null, psnId);
    }

    private RosterRequest request(RosterRequestKind kind, Driver driver, String psnId) {
        var request = new RosterRequest();
        request.setId(UUID.randomUUID());
        request.setSeason(season);
        request.setTeam(main);
        request.setKind(kind);
        request.setDriver(driver);
        request.setPsnId(psnId);
        request.setChannelId(MAIN_CHANNEL);
        request.setSubmittedBy("300000000000000041");
        request.setStatus(RosterRequestStatus.APPROVED);
        return request;
    }

    private static RosterRequest rejected(RosterRequest request, String reason) {
        request.setStatus(RosterRequestStatus.REJECTED);
        request.setReason(reason);
        return request;
    }

    private SeasonDriver register(Driver driver, Team team) {
        var registration = new SeasonDriver(season, driver, team);
        when(registrations.findBySeasonIdAndDriverId(season.getId(), driver.getId())).thenReturn(Optional.of(registration));
        return registration;
    }

    private void bind(String channel, Team team) {
        when(bindings.findBySeasonIdAndGuildIdAndChannelId(season.getId(), GUILD, channel))
                .thenReturn(Optional.of(new TeamPickChannelBinding(season, team, GUILD, channel)));
    }

    private static Driver driver(String psnId) {
        var driver = new Driver();
        driver.setId(UUID.randomUUID());
        driver.setPsnId(psnId);
        return driver;
    }

    private static Team team(String shortName) {
        var team = new Team();
        team.setId(UUID.randomUUID());
        team.setName("Test " + shortName);
        team.setShortName(shortName);
        return team;
    }
}
