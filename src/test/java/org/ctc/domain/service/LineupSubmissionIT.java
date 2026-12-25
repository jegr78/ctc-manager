package org.ctc.domain.service;

import java.util.Set;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import java.time.temporal.ChronoUnit;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.*;
import org.ctc.domain.picks.ChannelPickActor;
import org.ctc.domain.picks.ManagementPickActor;
import org.ctc.domain.picks.PickChannelPermissionSource;
import org.ctc.domain.repository.*;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@Tag("integration")
class LineupSubmissionIT {
    static final String GUILD = "100000000000000011", CHANNEL = "200000000000000012", USER = "12345", TEAM_ROLE = "400000000000000004", SUB_ROLE = "400000000000000005";
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    @Autowired SeasonRepository seasons;
    @Autowired TeamRepository teams;
    @Autowired DriverRepository drivers;
    @Autowired SeasonDriverRepository seasonDrivers;
    @Autowired RaceRepository races;
    @Autowired RaceLineupRepository raceLineups;
    @Autowired LineupSubmissionRepository submissions;
    @Autowired LineupSubmissionRevisionRepository revisions;
    @Autowired TeamPickChannelBindingRepository bindings;
    @Autowired DiscordGlobalConfigRepository configs;
    @Autowired PickAccessService access;
    @Autowired LineupTargetService targets;
    @Autowired LineupSubmissionService lineupSubmissions;
    @Autowired LineupApplyService applies;
    @Autowired ScoringService scoring;
    @Autowired RaceLineupService editor;
    @Autowired PlayoffService playoffService;
    @Autowired PlayoffSeedingService seeding;
    @Autowired PlayoffRepository playoffs;
    @MockitoBean PickChannelPermissionSource permissions;

    final ManagementPickActor manager = new ManagementPickActor("lineup-manager");
    final List<UUID> driverIds = new ArrayList<>();
    final List<UUID> teamIds = new ArrayList<>();
    UUID seasonId, parent, first, second, opponent, otherOpponent, firstRace, secondRace;
    Long configId;
    String originalGuild;
    boolean createdConfig;

    @BeforeEach
    void setUp() {
        // given
        tx.executeWithoutResult(status -> {
            String suffix = UUID.randomUUID().toString().substring(0, 6);
            var season = helper.createSeason("Test_Lineups_" + suffix);
            var org = helper.createTeam("Test lineup org " + suffix, "TLO" + suffix);
            var sub1 = helper.createSubTeam("Test lineup one " + suffix, "TL1" + suffix, org);
            var sub2 = helper.createSubTeam("Test lineup two " + suffix, "TL2" + suffix, org);
            var x = helper.createTeam("Test lineup x " + suffix, "TLX" + suffix);
            var y = helper.createTeam("Test lineup y " + suffix, "TLY" + suffix);
            season.addTeam(sub1); season.addTeam(sub2); season.addTeam(x); season.addTeam(y);
            season = seasons.save(season);
            var day = helper.createMatchday(season, "Test lineup MD " + suffix, 1);
            var race1 = helper.createRace(day, helper.createMatch(day, sub1, x));
            race1.setDateTime(Instant.parse("2035-01-10T19:00:00Z"));
            var race2 = helper.createRace(day, helper.createMatch(day, y, sub2));
            race2.setDateTime(Instant.parse("2035-01-10T20:00:00Z"));
            for (int i = 1; i <= 7; i++) {
                var driver = helper.createDriver("TLD" + i + suffix, "TLD" + i + suffix);
                driverIds.add(driver.getId());
                helper.createSeasonDriver(season, driver, i <= 6 ? sub1 : sub2);
            }
            var foreign = helper.createDriver("TLF" + suffix, "TLF" + suffix);
            driverIds.add(foreign.getId());
            helper.createSeasonDriver(season, foreign, x);
            var config = configs.findFirstByOrderByIdAsc();
            createdConfig = config == null;
            if (config == null) config = new DiscordGlobalConfig();
            originalGuild = config.getGuildId();
            config.setGuildId(GUILD);
            configId = configs.saveAndFlush(config).getId();
            org.setDiscordRoleId(TEAM_ROLE);
            bindings.saveAndFlush(new TeamPickChannelBinding(season, org, GUILD, CHANNEL));
            seasonId = season.getId(); parent = org.getId(); first = sub1.getId(); second = sub2.getId();
            opponent = x.getId(); otherOpponent = y.getId(); firstRace = race1.getId(); secondRace = race2.getId();
            teamIds.addAll(List.of(sub1.getId(), sub2.getId(), x.getId(), y.getId(), org.getId()));
        });
        when(permissions.currentPrivateRoles(GUILD, CHANNEL, USER)).thenReturn(Set.of(TEAM_ROLE));
    }

    @AfterEach
    void cleanUp() {
        tx.executeWithoutResult(status -> {
            raceLineups.deleteAll(raceLineups.findByRaceMatchdaySeasonId(seasonId));
            raceLineups.flush();
            var created = seasonDrivers.findBySeasonId(seasonId).stream().map(row -> row.getDriver().getId()).toList();
            helper.deleteSeasonCascade(seasons.findById(seasonId).orElseThrow());
            seasons.flush();
            drivers.deleteAllById(created);
            drivers.deleteAllById(driverIds.stream().filter(id -> !created.contains(id)).toList());
            teams.deleteAllById(teamIds);
            if (createdConfig) configs.deleteById(configId);
            else configs.findById(configId).orElseThrow().setGuildId(originalGuild);
        });
    }

    @Test
    void givenOrganisationChannel_whenListingTargets_thenOfferEverySubTeamLegWithTeamOpponentAndLeg() {
        // given
        open(firstRace); open(secondRace);
        // when
        var rows = targets.list(channel());
        // then
        assertThat(rows).extracting(row -> row.teamId()).containsExactly(first, second);
        assertThat(rows.getFirst().label()).as("the shared channel names the fielding team and opponent")
                .contains(shortName(first) + " vs " + shortName(opponent) + " (home)").contains("2035-01-10 20:00 Berlin");
        assertThat(rows.get(1).label()).contains(shortName(second) + " vs " + shortName(otherOpponent) + " (away)");
    }

    @Test
    void givenPlayoffLegWaitingForItsFirstTeam_whenListingTargets_thenOfferTheOtherOpenLegs() {
        // given
        open(firstRace);
        var playoff = playoffService.createPlayoff(seasonId, "Test lineup playoff", 4).getId();
        UUID matchup = tx.execute(status -> playoffs.findById(playoff).orElseThrow().getRounds().getFirst().getMatchups().getFirst().getId());
        seeding.seedTeam(matchup, opponent, 1);
        seeding.seedTeam(matchup, first, 2);
        playoffService.addRaceToMatchup(matchup, null, null, Instant.parse("2035-02-10T20:00:00Z"));
        seeding.seedTeam(matchup, null, 1);
        // when
        var rows = targets.list(channel());
        // then
        assertThat(rows).as("the incomplete playoff leg is skipped and the open leg stays available")
                .extracting(row -> row.raceId()).containsExactly(firstRace);
    }

    @Test
    void givenUnpublishedSettings_whenTeamSubmits_thenReject() {
        // when / then
        assertThatThrownBy(() -> submit(firstRace, first, 0, UUID.randomUUID(), sixDrivers(), false))
                .isInstanceOf(BusinessRuleException.class).hasMessage("Opens when the settings for this race are published");
        assertThat(submissions.findByRaceIdAndTeamId(firstRace, first)).isEmpty();
    }

    @Test
    void givenOneRequestDeliveredTwiceAtOnce_whenSubmitting_thenBothReturnTheSameRevision() throws Exception {
        // given
        open(firstRace);
        var request = UUID.randomUUID();
        var start = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<Integer> delivery = () -> {
                start.await();
                return submit(firstRace, first, 0, request, sixDrivers(), false).revisionNumber();
            };
            var one = pool.submit(delivery);
            var two = pool.submit(delivery);
            // when
            start.countDown();
            // then
            assertThat(List.of(one.get(30, java.util.concurrent.TimeUnit.SECONDS), two.get(30, java.util.concurrent.TimeUnit.SECONDS)))
                    .as("the second delivery replays the first instead of failing").containsExactly(1, 1);
            assertThat(revisions.findAll().stream().filter(row -> row.getRequestId().equals(request))).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void givenOpenLeg_whenSubmittingAndReplaying_thenStoreOneRevision() {
        // given
        open(firstRace);
        var request = UUID.randomUUID();
        // when
        var receipt = submit(firstRace, first, 0, request, sixDrivers(), false);
        var replay = submit(firstRace, first, 0, request, sixDrivers(), false);
        // then
        assertThat(receipt.revisionNumber()).isEqualTo(1);
        assertThat(replay.revisionNumber()).as("a replayed request returns the original receipt").isEqualTo(1);
        assertThat(revisions.findAll().stream().filter(row -> row.getRequestId().equals(request))).hasSize(1);
        assertThat(targets.load(channel(), firstRace, first).target().status()).isEqualTo(LineupStatus.SUBMITTED);
    }

    @Test
    void givenFewerDrivers_whenSubmittingWithoutConfirmation_thenRejectAndAcceptConfirmedShortfall() {
        // given
        open(firstRace);
        var five = sixDrivers().subList(0, 5);
        // when / then
        assertThatThrownBy(() -> submit(firstRace, first, 0, UUID.randomUUID(), five, false))
                .hasMessage("Confirm explicitly that this lineup has fewer than 6 drivers");
        assertThat(submit(firstRace, first, 0, UUID.randomUUID(), five, true).revisionNumber()).isEqualTo(1);
    }

    @Test
    void givenDeadlinePassed_whenTeamSubmits_thenRejectWhileManagementCorrectsWithReason() {
        // given
        open(firstRace);
        tx.executeWithoutResult(status -> races.findById(firstRace).orElseThrow()
                .setDateTime(Instant.now().plus(30, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS)));
        // when / then
        assertThatThrownBy(() -> submit(firstRace, first, 0, UUID.randomUUID(), sixDrivers(), false))
                .hasMessage("The lineup deadline has passed");
        var correction = lineupSubmissions.correct(firstRace, first, 0, UUID.randomUUID(), manager, payload(sixDrivers()), "Sent by e-mail after the deadline");
        assertThat(correction.revisionNumber()).isEqualTo(1);
        var stored = tx.execute(status -> revisions.findByRequestId(correction.requestId()).orElseThrow());
        assertThat(stored.getActorKind()).isEqualTo(LineupActorKind.MANAGEMENT);
        assertThat(stored.getReason()).isEqualTo("Sent by e-mail after the deadline");
        assertThat(stored.lineup().driverIds()).containsExactlyElementsOf(sixDrivers().stream().map(LineupPayload.Entry::driverId).toList());
    }

    @Test
    void givenOpponentAndGuestRows_whenApplying_thenReplaceOnlyFieldingTeamRowsAndCreateProposedDriver() {
        // given
        open(firstRace);
        UUID foreign = driverIds.get(7), guest = driverIds.get(6), stale = driverIds.get(5);
        tx.executeWithoutResult(status -> {
            var race = races.findById(firstRace).orElseThrow();
            raceLineups.save(new RaceLineup(race, drivers.findById(foreign).orElseThrow(), teams.findById(opponent).orElseThrow()));
            raceLineups.save(new RaceLineup(race, drivers.findById(stale).orElseThrow(), teams.findById(first).orElseThrow()));
            raceLineups.save(new RaceLineup(race, drivers.findById(guest).orElseThrow(), teams.findById(first).orElseThrow(), true));
        });
        var entries = new ArrayList<>(sixDrivers().subList(0, 5));
        entries.add(LineupPayload.Entry.proposal("Test_Newbie" + driverIds.size(), "Newbie"));
        var receipt = submit(firstRace, first, 0, UUID.randomUUID(), entries, false);
        // when
        applies.apply(submission(firstRace, first).getId(), receipt.version(), 1, Map.of(), false, manager);
        // then
        tx.executeWithoutResult(status -> {
            var rows = raceLineups.findByRaceId(firstRace);
            assertThat(rows).filteredOn(row -> row.getTeam().getId().equals(opponent)).extracting(row -> row.getDriver().getId())
                    .as("the opponent's rows stay").containsExactly(foreign);
            assertThat(rows).filteredOn(RaceLineup::isGuest).extracting(row -> row.getDriver().getId()).as("guests stay").containsExactly(guest);
            var roster = rows.stream().filter(row -> !row.isGuest() && row.getTeam().getId().equals(first)).map(row -> row.getDriver().getPsnId()).toList();
            assertThat(roster).hasSize(6).doesNotContain(drivers.findById(stale).orElseThrow().getPsnId()).contains("Test_Newbie" + driverIds.size());
            var created = drivers.findByPsnIdIgnoreCase("Test_Newbie" + driverIds.size()).orElseThrow();
            assertThat(created.getNickname()).isEqualTo("Newbie");
            assertThat(seasonDrivers.findBySeasonIdAndDriverId(seasonId, created.getId()).orElseThrow().getTeam().getId())
                    .as("a new driver is registered for the fielding team").isEqualTo(first);
            assertThat(submission(firstRace, first).status()).isEqualTo(LineupStatus.APPLIED);
        });
    }

    @Test
    void givenAProposalLinkedToADriverOfTheSameLineup_whenApplying_thenRejectAndWriteNothing() {
        // given
        open(firstRace);
        String suffix = seasonId.toString().substring(0, 6), proposed = "Test_Ren" + suffix, second = "Test_Sec" + suffix;
        var entries = new ArrayList<>(sixDrivers().subList(0, 4));
        entries.addFirst(LineupPayload.Entry.proposal(second, "Second"));
        entries.add(LineupPayload.Entry.proposal(proposed, "Renamed"));
        var receipt = submit(firstRace, first, 0, UUID.randomUUID(), entries, false);
        var links = Map.of(proposed.toLowerCase(java.util.Locale.ROOT), driverIds.getFirst());
        // when / then
        assertThatThrownBy(() -> applies.apply(submission(firstRace, first).getId(), receipt.version(), 1, links, false, manager))
                .as("one person fills two seats").isInstanceOf(BusinessRuleException.class)
                .hasMessage(psnId(driverIds.getFirst()) + " and " + proposed + " are the same driver; link each proposal to a driver outside this lineup");
        assertThat(raceLineups.findByRaceId(firstRace)).as("lineup rows").isEmpty();
        assertThat(drivers.findByPsnIdIgnoreCase(second)).as("driver of the other proposal").isEmpty();
        assertThat(submission(firstRace, first).status()).as("submission").isNotEqualTo(LineupStatus.APPLIED);
    }

    @ParameterizedTest
    @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void givenAStoredSisterTeamRow_whenEitherSideAppliesItsLineup_thenItStaysOnlyWithAResult(boolean ownSide, boolean scored) {
        // given
        UUID sisterDriver = driverIds.get(6);
        open(firstRace);
        UUID team = ownSide ? first : opponent;
        UUID fielded = ownSide ? driverIds.getFirst() : driverIds.get(7);
        var receipt = lineupSubmissions.correct(firstRace, team, 0, UUID.randomUUID(), manager, payload(List.of(entry(fielded))), "Test sister row");
        storeSisterRow(sisterDriver, false, scored);
        // when
        applies.apply(submission(firstRace, team).getId(), receipt.version(), 1, Map.of(), scored, manager);
        // then
        assertThat(raceLineups.findByRaceId(firstRace)).as("drivers after the apply").extracting(row -> row.getDriver().getId())
                .containsExactlyInAnyOrderElementsOf(scored ? List.of(sisterDriver, fielded) : List.of(fielded));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void givenAScoredSisterTeamRow_whenItsDriverIsApplied_thenTheRacingTeamReplacesIt(boolean guest) {
        // given
        UUID sisterDriver = driverIds.get(6);
        open(firstRace);
        var receipt = lineupSubmissions.correct(firstRace, first, 0, UUID.randomUUID(), manager, payload(List.of(entry(sisterDriver))), "Test sister row");
        storeSisterRow(sisterDriver, guest, true);
        // when
        applies.apply(submission(firstRace, first).getId(), receipt.version(), 1, Map.of(), true, manager);
        // then
        assertThat(raceLineups.findByRaceId(firstRace)).as("team of the applied driver").extracting(row -> row.getTeam().getId())
                .containsExactly(first);
        assertThat(tx.<Integer>execute(status -> races.findById(firstRace).orElseThrow().getResults().size())).as("his result").isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"opponent", "sister", "same", "unscored"})
    void givenAScoredDriverWhoChangedTeams_whenALineupWithoutHimIsApplied_thenHisResultStaysWithItsTeam(String kind) {
        // given
        UUID scorer = driverIds.getFirst();
        open(firstRace);
        var receipt = lineupSubmissions.correct(firstRace, first, 0, UUID.randomUUID(), manager, payload(List.of(entry(driverIds.get(1)))), "Test transfer");
        tx.executeWithoutResult(status -> {
            var race = races.findById(firstRace).orElseThrow();
            var driver = drivers.findById(scorer).orElseThrow();
            raceLineups.save(new RaceLineup(race, driver, teams.findById(first).orElseThrow()));
            if (!kind.equals("unscored")) {
                var result = new org.ctc.domain.model.RaceResult(race, driver, 1, 1, false);
                result.setPointsTotal(23);
                race.getResults().add(result);
            }
            if (!kind.equals("same")) seasonDrivers.findBySeasonIdAndDriverId(seasonId, scorer).orElseThrow()
                    .setTeam(teams.findById(kind.equals("sister") ? second : opponent).orElseThrow());
        });
        boolean kept = kind.equals("opponent") || kind.equals("sister");
        // when
        var messages = applies.apply(submission(firstRace, first).getId(), receipt.version(), 1, Map.of(), !kind.equals("unscored"), manager);
        // then
        assertThat(raceLineups.findByRaceIdAndDriverId(firstRace, scorer).map(row -> row.getTeam().getId()))
                .as("row that names the team of his result").isEqualTo(kept ? java.util.Optional.of(first) : java.util.Optional.empty());
        assertThat(messages).as("the manager learns about the kept row").hasSize(kept ? 1 : 0);
        if (!kind.equals("unscored")) assertThat(tx.<Integer>execute(status -> scoring.calculateRaceTotals(races.findById(firstRace).orElseThrow(), first).home().official()))
                .as("official home total").isEqualTo(23);
    }

    @ParameterizedTest
    @CsvSource({"opponent,true", "own,false", "none,false"})
    void givenAScorerWithoutRowInASisterTeamLeg_whenASideAppliesHim_thenHisPointsNeverChangeSides(String registration, boolean rejected) {
        // given
        UUID derby = tx.execute(status -> {
            var day = races.findById(firstRace).orElseThrow().getMatchday();
            return helper.createRace(day, helper.createMatch(day, teams.findById(first).orElseThrow(), teams.findById(second).orElseThrow())).getId();
        });
        UUID scorer = driverIds.get(registration.equals("own") ? 0 : 6);
        open(derby);
        var receipt = lineupSubmissions.correct(derby, first, 0, UUID.randomUUID(), manager, payload(List.of(entry(scorer))), "Test derby");
        tx.executeWithoutResult(status -> {
            var race = races.findById(derby).orElseThrow();
            race.getResults().add(new org.ctc.domain.model.RaceResult(race, drivers.findById(scorer).orElseThrow(), 1, 1, false));
            if (registration.equals("none")) seasonDrivers.delete(seasonDrivers.findBySeasonIdAndDriverId(seasonId, scorer).orElseThrow());
        });
        // when
        var failure = org.assertj.core.api.Assertions.catchThrowable(() ->
                applies.apply(submission(derby, first).getId(), receipt.version(), 1, Map.of(), true, manager));
        // then
        if (rejected) assertThat(failure).as("his result counts for the sister team").isInstanceOf(BusinessRuleException.class)
                .hasMessage(psnId(scorer) + " already scored for the opponent in this race; correct his team in the race lineup first");
        else assertThat(failure).as("own or unassigned scorer").isNull();
        assertThat(raceLineups.findByRaceId(derby)).as("lineup rows").hasSize(rejected ? 0 : 1);
    }

    private void storeSisterRow(UUID driver, boolean guest, boolean scored) {
        tx.executeWithoutResult(status -> {
            var race = races.findById(firstRace).orElseThrow();
            raceLineups.save(new RaceLineup(race, drivers.findById(driver).orElseThrow(), teams.findById(second).orElseThrow(), guest));
            if (scored) race.getResults().add(new org.ctc.domain.model.RaceResult(race, drivers.findById(driver).orElseThrow(), 1, 1, false));
        });
    }

    @Test
    void givenAppliedLineup_whenTeamResubmitsBeforeDeadline_thenKeepRaceLineupUntilAppliedAgain() {
        // given
        open(firstRace);
        var receipt = submit(firstRace, first, 0, UUID.randomUUID(), sixDrivers(), false);
        applies.apply(submission(firstRace, first).getId(), receipt.version(), 1, Map.of(), false, manager);
        var changed = new ArrayList<>(sixDrivers().subList(0, 5));
        // when
        var resubmitted = submit(firstRace, first, receipt.version() + 1, UUID.randomUUID(), changed, true);
        // then
        assertThat(resubmitted.revisionNumber()).isEqualTo(2);
        tx.executeWithoutResult(status -> {
            assertThat(submission(firstRace, first).status()).isEqualTo(LineupStatus.SUBMITTED_AFTER_APPLY);
            assertThat(raceLineups.findByRaceId(firstRace)).as("the race keeps the applied revision").hasSize(6);
        });
    }

    @Test
    void givenSisterTeamFieldsDriver_whenSubmittingOrEditing_thenRejectOverlapWithVisibleError() {
        // given
        open(firstRace);
        UUID shared = driverIds.get(6);
        tx.executeWithoutResult(status -> raceLineups.save(new RaceLineup(races.findById(secondRace).orElseThrow(),
                drivers.findById(shared).orElseThrow(), teams.findById(second).orElseThrow())));
        var entries = new ArrayList<>(sixDrivers().subList(0, 5));
        entries.add(entry(shared));
        // when / then
        assertThatThrownBy(() -> submit(firstRace, first, 0, UUID.randomUUID(), entries, false))
                .isInstanceOf(BusinessRuleException.class).hasMessageContaining("is already in the lineup of " + shortName(second));
        assertThatThrownBy(() -> editor.saveLineup(firstRace, Map.of(shared, first)))
                .isInstanceOf(BusinessRuleException.class).hasMessageContaining("is already in the lineup of " + shortName(second));
        assertThat(editor.saveLineup(firstRace, Map.of(driverIds.getFirst(), first))).as("other drivers still save").isEqualTo(1);
    }

    @Test
    void givenSisterTeamSubmission_whenSubmittingSameDriver_thenRejectOverlap() {
        // given
        open(firstRace); open(secondRace);
        UUID shared = driverIds.get(6);
        submit(secondRace, second, 0, UUID.randomUUID(), List.of(entry(shared)), true);
        // when / then
        assertThatThrownBy(() -> submit(firstRace, first, 0, UUID.randomUUID(), List.of(entry(shared)), true))
                .hasMessageContaining("is already in the lineup of " + shortName(second));
    }

    @Test
    void givenSisterTeamsMeeting_whenOpponentSubmittedSameDriver_thenRejectWithoutNamingTheOpponent() {
        // given
        UUID derby = tx.execute(status -> {
            var day = races.findById(firstRace).orElseThrow().getMatchday();
            var race = helper.createRace(day, helper.createMatch(day, teams.findById(first).orElseThrow(), teams.findById(second).orElseThrow()));
            race.setDateTime(Instant.parse("2035-01-10T21:00:00Z"));
            return race.getId();
        });
        open(derby);
        UUID shared = driverIds.get(6);
        submit(derby, second, 0, UUID.randomUUID(), List.of(entry(shared)), true);
        // when / then
        assertThatThrownBy(() -> submit(derby, first, 0, UUID.randomUUID(), List.of(entry(shared)), true))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessage("A selected driver already fields for another team of your organisation on this matchday");
    }

    @Test
    void givenSubTeamBoundChannel_whenAccessingSisterTarget_thenDeny() {
        // given
        String ownChannel = "200000000000000013";
        tx.executeWithoutResult(status -> {
            var sub = teams.findById(first).orElseThrow();
            sub.setDiscordRoleId(SUB_ROLE);
            bindings.saveAndFlush(new TeamPickChannelBinding(seasons.findById(seasonId).orElseThrow(), sub, GUILD, ownChannel));
        });
        when(permissions.currentPrivateRoles(GUILD, ownChannel, USER)).thenReturn(Set.of(SUB_ROLE));
        var subTeamChannel = access.authorizeChannel(GUILD, ownChannel, USER);
        open(secondRace);
        // when / then
        assertThatThrownBy(() -> access.authorizeLineupTarget(subTeamChannel, secondRace, second))
                .as("a channel bound to one sub-team never serves its sister").isInstanceOf(BusinessRuleException.class);
        assertThat(targets.list(subTeamChannel)).extracting(row -> row.teamId()).doesNotContain(second);
    }

    @Test
    void givenManagementClosedLeg_whenTeamSubmits_thenReject() {
        // given
        open(firstRace);
        lineupSubmissions.decideWindow(firstRace, LineupWindowKind.CLOSE, 1, manager, "Lineups agreed in the match channel");
        // when / then
        assertThatThrownBy(() -> submit(firstRace, first, 0, UUID.randomUUID(), sixDrivers(), false))
                .hasMessage("Management closed lineups for this race");
        assertThatThrownBy(() -> lineupSubmissions.decideWindow(firstRace, LineupWindowKind.OPEN, 1, manager, "Stale"))
                .as("a stale window version is rejected").hasMessage("The lineup window changed; reload before deciding");
    }

    private org.ctc.domain.lineups.LineupReceipt submit(UUID race, UUID team, long version, UUID request, List<LineupPayload.Entry> entries, boolean shortfall) {
        var actor = access.authorizeLineupTarget(channel(), race, team);
        return lineupSubmissions.submit(race, team, version, request, actor, payload(entries), shortfall);
    }

    private void open(UUID race) {
        lineupSubmissions.decideWindow(race, LineupWindowKind.OPEN, 0, manager, "Settings were posted outside the bot");
    }

    private LineupSubmission submission(UUID race, UUID team) { return submissions.findByRaceIdAndTeamId(race, team).orElseThrow(); }
    private ChannelPickActor channel() { return access.authorizeChannel(GUILD, CHANNEL, USER); }
    private String psnId(UUID driver) { return drivers.findById(driver).orElseThrow().getPsnId(); }
    private String shortName(UUID team) { return tx.execute(status -> teams.findById(team).orElseThrow().getShortName()); }
    private static LineupPayload payload(List<LineupPayload.Entry> entries) { return new LineupPayload(6, entries); }
    private LineupPayload.Entry entry(UUID driver) { return new LineupPayload.Entry(driver, driver.toString(), null); }
    private List<LineupPayload.Entry> sixDrivers() { return driverIds.subList(0, 6).stream().map(this::entry).toList(); }
}
