package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import java.time.temporal.ChronoUnit;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Set;
import org.ctc.domain.picks.ChannelPickActor;
import org.ctc.domain.picks.HomeRaceTarget;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.*;
import org.ctc.domain.picks.AuthorizedPickActor;
import org.ctc.domain.picks.ManagementPickActor;
import org.ctc.domain.repository.MatchdayPickRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PickTargetServiceTest {
    final SeasonRepository seasons = mock(SeasonRepository.class);
    final RaceRepository races = mock(RaceRepository.class);
    final MatchdayPickRepository picks = mock(MatchdayPickRepository.class);
    final EntityManager entityManager = mock(EntityManager.class);
    final PickAccessService access = mock(PickAccessService.class);
    final PickSessionEpoch epoch = new PickSessionEpoch();
    final PickTargetService service = new PickTargetService(seasons, races, picks, entityManager,
            new PickDeadlinePolicy(Clock.fixed(PickSubmissionServiceTest.NOW, ZoneOffset.UTC)), access, epoch, new MatchGroupService(mock(org.ctc.domain.repository.PhaseTeamRepository.class)));
    final Season season = new Season("Test_PickTarget");
    final Team home = new Team();
    final Team away = new Team();
    final Race race = new Race();
    AuthorizedPickActor actor;

    @BeforeEach
    void setUp() {
        season.setId(UUID.randomUUID());
        home.setId(UUID.randomUUID());
        home.setShortName("T-HOME");
        away.setId(UUID.randomUUID());
        away.setShortName("T-AWAY");
        var phase = new SeasonPhase();
        phase.setId(UUID.randomUUID());
        phase.setSeason(season);
        phase.setPhaseType(PhaseType.REGULAR);
        phase.setLabel("Test phase");
        var day = new Matchday(phase, "Test Target", 1);
        day.setId(UUID.randomUUID());
        day.setGroup(new SeasonPhaseGroup(phase, "Test group", 0));
        day.setPickDeadline(LocalDateTime.of(2035, 1, 1, 12, 0));
        day.setPicksOpen(true);
        var match = new Match(day, home, away);
        match.setId(UUID.randomUUID());
        race.setId(UUID.randomUUID());
        race.setMatchday(day);
        race.setMatch(match);
        race.setDateTime(Instant.parse("2026-11-10T20:00:00Z"));
        actor = new AuthorizedPickActor(race.getId(), season.getId(), home.getId(), "12345");
        when(seasons.findByIdForUpdate(season.getId())).thenReturn(Optional.of(season));
        when(races.findById(race.getId())).thenReturn(Optional.of(race));
        when(races.findBySeasonForSelectionUpdate(season.getId())).thenReturn(List.of(race));
        when(picks.findByRaceId(race.getId())).thenReturn(Optional.empty());
        when(access.authorizeChannel("123", "456", "12345")).thenAnswer(invocation -> channel());
    }

    @Test
    void givenScheduledExactHomeTargetInInactiveSeason_whenLocking_thenAllowOwnershipWithoutAnActiveSeasonRestriction() {
        // given / when / then
        assertThat(season.isActive()).isFalse();
        var target = service.lockForTeam(race.getId(), actor);
        assertThat(target).isNotNull();
        assertThat(target.race()).isSameAs(race);
        assertThat(service.isEligible(race)).isTrue();
        verify(seasons).findByIdForUpdate(season.getId());
        verify(races).findBySeasonForSelectionUpdate(season.getId());
    }

    @Test
    void givenReversedLeg_whenCheckingHomeOwnership_thenUseEffectiveHome() {
        // given / when / then
        race.setHomeTeamOverride(away);
        race.setAwayTeamOverride(home);
        var reversed = new AuthorizedPickActor(race.getId(), season.getId(), away.getId(), "12345");
        assertThat(service.lockForTeam(race.getId(), reversed)).isNotNull();
        assertThatThrownBy(() -> service.lockForTeam(race.getId(), actor)).isInstanceOf(BusinessRuleException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"team", "season", "race", "user"})
    void givenForeignOrInvalidActor_whenLocking_thenDenyWithoutReturningPrivatePick(String invalid) {
        // given / when / then
        var foreign = new AuthorizedPickActor(invalid.equals("race") ? UUID.randomUUID() : race.getId(),
                invalid.equals("season") ? UUID.randomUUID() : season.getId(),
                invalid.equals("team") ? away.getId() : home.getId(), invalid.equals("user") ? "" : "12345");
        assertThatThrownBy(() -> service.lockForTeam(race.getId(), foreign))
                .isInstanceOf(BusinessRuleException.class).hasMessageContaining("target");
    }

    @ParameterizedTest
    @ValueSource(strings = {"bye", "no-away", "results", "score", "walkover", "detached"})
    void givenIneligibleTarget_whenAssessing_thenDenyTeamEditing(String invalid) {
        // given / when / then
        switch (invalid) {
            case "bye" -> race.getMatch().setBye(true);
            case "no-away" -> race.getMatch().setAwayTeam(null);
            case "results" -> race.getResults().add(new RaceResult());
            case "score" -> race.getMatch().setHomeScore(0);
            case "walkover" -> race.getMatch().setWalkoverTeam(home);
            case "detached" -> race.setMatch(null);
            default -> throw new AssertionError(invalid);
        }
        assertThat(service.isEligible(race)).isFalse();
    }

    @Test
    void givenFirstLegWithResultsAndAggregatedScore_whenAssessing_thenKeepOnlyTheSecondLegOpen() {
        // given
        var second = secondLeg();
        race.getResults().add(new RaceResult());
        race.getMatch().setHomeScore(30);
        race.getMatch().setAwayScore(20);
        // when / then
        assertThat(service.isEligible(second)).as("an aggregated score does not close the second leg").isTrue();
        assertThat(service.isEligible(race)).as("the raced leg is closed").isFalse();
    }

    @Test
    void givenWholeMatchQuickScoreOverTwoLegs_whenAssessing_thenCloseBothLegs() {
        // given
        var second = secondLeg();
        race.getMatch().setHomeScore(30);
        race.getMatch().setAwayScore(20);
        // when / then
        assertThat(service.isEligible(race)).as("a score without any result decides the match").isFalse();
        assertThat(service.isEligible(second)).as("a score without any result decides every leg").isFalse();
    }

    @Test
    void givenPlayoffLegAnchoredToAScoredMatch_whenAssessing_thenStayOpenUntilThePairingIsDecided() {
        // given
        var matchup = new PlayoffMatchup();
        matchup.setTeam1(home);
        matchup.setTeam2(away);
        race.setPlayoffMatchup(matchup);
        race.getMatch().setHomeScore(30);
        race.getMatch().setAwayScore(20);
        // when / then
        assertThat(service.isEligible(race)).as("the pairing is still undecided").isTrue();
        matchup.setWinner(home);
        assertThat(service.isEligible(race)).as("a decided pairing closes its legs").isFalse();
    }

    private Race secondLeg() {
        var second = new Race();
        second.setId(UUID.randomUUID());
        second.setMatchday(race.getMatchday());
        second.setMatch(race.getMatch());
        second.setHomeTeamOverride(away);
        second.setAwayTeamOverride(home);
        race.getMatch().getRaces().addAll(List.of(race, second));
        return second;
    }

    @Test
    void givenHomeRaceWithoutADate_whenAssessing_thenAllowPicksBeforeTeamsAgreeASchedule() {
        race.setDateTime(null);
        assertThat(service.isEligible(race)).isTrue();
        assertThat(race.getDateTime()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"round", "opponent"})
    void givenPersistedPickTargetIdentity_whenScheduleWasReassigned_thenDenyCurrentTargetAccess(String change) {
        // given
        var pick = new MatchdayPick(race, season, home);
        when(picks.findByRaceId(race.getId())).thenReturn(Optional.of(pick));
        if (change.equals("round")) {
            var other = new Matchday(race.getMatchday().getPhase(), "Another target round", 2);
            other.setId(UUID.randomUUID());
            race.setMatchday(other);
        } else {
            var opponent = new Team();
            opponent.setId(UUID.randomUUID());
            race.getMatch().setAwayTeam(opponent);
        }
        // when / then
        assertThatThrownBy(() -> service.lockForTeam(race.getId(), actor))
                .isInstanceOf(BusinessRuleException.class).hasMessageContaining("target");
    }

    @Test
    void givenManagementActor_whenLocking_thenUseSameSeasonProtocolAndRejectMissingIdentity() {
        // given / when / then
        assertThat(service.lockForManagement(race.getId(), new ManagementPickActor("test-admin"))).isNotNull();
        assertThatThrownBy(() -> service.lockForManagement(race.getId(), new ManagementPickActor(" ")))
                .isInstanceOf(BusinessRuleException.class).hasMessageContaining("actor");
    }
    @Test
    void givenBoundChannel_whenListingTargets_thenShowOnlyEligibleExactHomeWithFullContext() {
        // given
        var foreign = new Race();
        foreign.setId(UUID.randomUUID());
        foreign.setMatchday(race.getMatchday());
        foreign.setMatch(race.getMatch());
        foreign.setHomeTeamOverride(away);
        foreign.setAwayTeamOverride(home);
        foreign.setDateTime(race.getDateTime().plus(1, ChronoUnit.HOURS));
        race.getMatch().getRaces().addAll(List.of(foreign, race));
        when(seasons.findById(season.getId())).thenReturn(Optional.of(season));
        when(races.findByMatchdaySeasonId(season.getId())).thenReturn(List.of(foreign, race));
        // when
        var targets = service.listHomeRaces(channel());
        // then
        assertThat(targets).hasSize(1);
        assertThat(targets.getFirst().raceId()).isEqualTo(race.getId());
        assertThat(targets.getFirst().label()).isEqualTo("Test group | Test Target | T-HOME vs T-AWAY | Race 1");
        assertThat(targets.getFirst().state()).isEqualTo(PickState.MISSING);
        assertThat(targets.getFirst().version()).isZero();
        assertThat(targets.getFirst().editable()).isTrue();
    }

    @Test
    void givenRaceWithoutAwayTeam_whenLabelling_thenOnlyAByeSaysBye() {
        // given
        race.getMatch().setAwayTeam(null);
        // when / then
        assertThat(PickTargetService.label(season, race, List.of(race), null)).contains("T-HOME vs TBD");
        race.getMatch().setBye(true);
        assertThat(PickTargetService.label(season, race, List.of(race), null)).contains("T-HOME vs Bye");
    }

    @Test
    void givenChannelBoundToParentOrganisation_whenListing_thenOfferSubTeamHomeLegNamingBothTeams() {
        // given
        var organisation = new Team("Test organisation", "T-ORG"); organisation.setId(UUID.randomUUID());
        home.setParentTeam(organisation);
        var parentChannel = new ChannelPickActor("123", "456", "12345", Set.of(new ChannelPickActor.Binding(season.getId(), organisation.getId())));
        when(access.authorizeChannel("123", "456", "12345")).thenReturn(parentChannel);
        when(seasons.findById(season.getId())).thenReturn(Optional.of(season));
        when(races.findByMatchdaySeasonId(season.getId())).thenReturn(List.of(race));
        // when
        var targets = service.listHomeRaces(parentChannel);
        // then
        assertThat(targets).extracting(HomeRaceTarget::raceId).containsExactly(race.getId());
        assertThat(targets.getFirst().label()).contains("T-HOME vs T-AWAY").doesNotContain("Race");
    }

    @Test
    void givenOpenTargetWithoutDeadline_whenListing_thenTheTeamMayEditUntilItsPicksAreApproved() {
        // given
        when(seasons.findById(season.getId())).thenReturn(Optional.of(season));
        when(races.findByMatchdaySeasonId(season.getId())).thenReturn(List.of(race));
        race.getMatchday().setPickDeadline(null);
        // when / then
        var missing = service.listHomeRaces(channel());
        assertThat(missing).hasSize(1);
        assertThat(missing.getFirst().editable()).isTrue();
        assertThat(missing.getFirst().reason()).contains("without a pick deadline");
        var pick = new MatchdayPick(race, season, home);
        pick.submit();
        pick.approve(1);
        when(picks.findSnapshotByRaceId(race.getId())).thenReturn(Optional.of(pick));
        var approved = service.listHomeRaces(channel());
        assertThat(approved).hasSize(1);
        assertThat(approved.getFirst().editable()).as("approval locks the team").isFalse();
        assertThat(approved.getFirst().state()).isEqualTo(PickState.APPROVED);
        assertThat(approved.getFirst().version()).isEqualTo(2);
    }

    @Test
    void givenAPickOfTheTeamThatIsAwaySinceASwap_whenTheNewHomeTeamLists_thenTheRaceIsLeftOutAndTheListStillWorks() {
        // given
        when(seasons.findById(season.getId())).thenReturn(Optional.of(season));
        when(races.findByMatchdaySeasonId(season.getId())).thenReturn(List.of(race));
        when(picks.findSnapshotByRaceId(race.getId())).thenReturn(Optional.of(new MatchdayPick(race, season, home)));
        race.getMatch().setHomeTeam(away);
        race.getMatch().setAwayTeam(home);
        var ofNewHomeTeam = new ChannelPickActor("123", "456", "12345", Set.of(new ChannelPickActor.Binding(season.getId(), away.getId())));
        when(access.authorizeChannel("123", "456", "12345")).thenReturn(ofNewHomeTeam);

        // when / then
        assertThat(service.listHomeRaces(ofNewHomeTeam)).isEmpty();
    }

    @Test
    void givenPreparedClosedRound_whenListing_thenHideItWhileKeepingKnownOwnDetailsReadOnly() {
        // given
        race.getMatchday().setPicksOpen(false);
        when(seasons.findById(season.getId())).thenReturn(Optional.of(season));
        when(races.findByMatchdaySeasonId(season.getId())).thenReturn(List.of(race));
        // when / then
        assertThat(service.listHomeRaces(channel())).isEmpty();
        var detail = service.homeRace(channel(), race.getId());
        assertThat(detail.editable()).isFalse(); assertThat(detail.reason()).contains("Matchday", "closed");
        race.getMatchday().setPicksOpen(true);
        assertThat(service.listHomeRaces(channel())).extracting(org.ctc.domain.picks.HomeRaceTarget::raceId).containsExactly(race.getId());
    }

    @Test
    void givenUnauthenticatedChannelActor_whenListing_thenDenyBeforeAnyPrivateRead() {
        // given / when / then
        assertThatThrownBy(() -> service.listHomeRaces(null)).isInstanceOf(BusinessRuleException.class).hasMessageContaining("channel");
    }

    @Test
    void givenRevokedChannelActor_whenListingTargets_thenRecheckBeforeAnyPrivateRaceRead() {
        // given
        when(access.authorizeChannel("123", "456", "12345")).thenThrow(new BusinessRuleException("Channel access unavailable"));
        // when / then
        assertThatThrownBy(() -> service.listHomeRaces(channel())).isInstanceOf(BusinessRuleException.class);
        verify(races, never()).findByMatchdaySeasonId(any());
    }

    @Test
    void givenChannelBoundActor_whenLockingTarget_thenRecheckOnlyAfterAcquiringSeasonAndRaceLocks() {
        // given
        var channelActor = new AuthorizedPickActor(race.getId(), season.getId(), home.getId(), "12345",
                new AuthorizedPickActor.ChannelContext("123", "456", 0, home.getId()));
        // when
        service.lockForTeam(race.getId(), channelActor);
        // then
        var order = inOrder(seasons, races, access);
        order.verify(seasons).findByIdForUpdate(season.getId());
        order.verify(races).findBySeasonForSelectionUpdate(season.getId());
        order.verify(access).recheck(channelActor);
    }

    @Test
    void givenSubTeamMovedToAnotherOrganisationAfterSelection_whenLockingTarget_thenRejectTheOldOrganisationBinding() {
        // given
        var former = new Team("Test former organisation", "T-OLD"); former.setId(UUID.randomUUID());
        var channelActor = new AuthorizedPickActor(race.getId(), season.getId(), home.getId(), "12345",
                new AuthorizedPickActor.ChannelContext("123", "456", 0, former.getId()));
        home.setParentTeam(new Team("Test new organisation", "T-NEW"));
        // when / then
        assertThatThrownBy(() -> service.lockForTeam(race.getId(), channelActor)).isInstanceOf(BusinessRuleException.class)
                .hasMessage("Pick target is unavailable");
        verify(access).recheck(channelActor);
    }

    @Test
    void givenPlayoffRace_whenListing_thenLabelKeepsThePhase() {
        // given
        race.getMatchday().getPhase().setPhaseType(PhaseType.PLAYOFF);
        race.getMatchday().getPhase().setLabel(null);
        when(seasons.findById(season.getId())).thenReturn(Optional.of(season));
        when(races.findByMatchdaySeasonId(season.getId())).thenReturn(List.of(race));

        // when
        String label = service.listHomeRaces(channel()).getFirst().label();

        // then
        assertThat(label).startsWith("Playoff | ").doesNotContain(season.getDisplayLabel());
    }

    @Test
    void givenBindingOfAPastSeason_whenListingAndLoading_thenLabelLeavesTheSeasonOut() {
        // given
        var past = new Season("Test past season"); past.setId(UUID.randomUUID());
        var phase = new SeasonPhase(); phase.setId(UUID.randomUUID()); phase.setSeason(past); phase.setPhaseType(PhaseType.REGULAR);
        var day = new Matchday(phase, "Past matchday", 1); day.setId(UUID.randomUUID()); day.setPicksOpen(false);
        var match = new Match(day, home, away); match.setId(UUID.randomUUID());
        var old = new Race(); old.setId(UUID.randomUUID()); old.setMatchday(day); old.setMatch(match);
        old.setDateTime(race.getDateTime().minus(300, ChronoUnit.DAYS)); match.getRaces().add(old);
        var both = new ChannelPickActor("123", "456", "12345", Set.of(new ChannelPickActor.Binding(season.getId(), home.getId()),
                new ChannelPickActor.Binding(past.getId(), home.getId())));
        when(access.authorizeChannel("123", "456", "12345")).thenReturn(both);
        when(seasons.findById(season.getId())).thenReturn(Optional.of(season)); when(seasons.findById(past.getId())).thenReturn(Optional.of(past));
        when(races.findByMatchdaySeasonId(season.getId())).thenReturn(List.of(race));
        when(races.findByMatchdaySeasonId(past.getId())).thenReturn(List.of(old));

        // when
        String listed = service.listHomeRaces(both).getFirst().label();
        String loaded = service.homeRace(both, race.getId()).label();

        // then
        assertThat(listed).doesNotContain(season.getDisplayLabel()).isEqualTo(loaded);
    }

    private ChannelPickActor channel() {
        return new ChannelPickActor("123", "456", "12345", Set.of(new ChannelPickActor.Binding(season.getId(), home.getId())));
    }

    @Test
    void givenTwoSeasonBindingsAndReturnLeg_whenListing_thenRetainBothSeasonContextsAndExactLegOwnership() {
        // given
        var second = new Season("Test second season"); second.setId(UUID.randomUUID());
        var phase = new SeasonPhase(); phase.setId(UUID.randomUUID()); phase.setSeason(second); phase.setPhaseType(PhaseType.REGULAR); phase.setLabel("Second league");
        var day = new Matchday(phase, "Second matchday", 2); day.setId(UUID.randomUUID()); day.setPickDeadline(race.getMatchday().getPickDeadline()); day.setPicksOpen(true);
        var match = new Match(day, away, home); match.setId(UUID.randomUUID());
        var outbound = new Race(); outbound.setId(UUID.randomUUID()); outbound.setMatchday(day); outbound.setMatch(match);
        outbound.setDateTime(race.getDateTime());
        var returning = new Race(); returning.setId(UUID.randomUUID()); returning.setMatchday(day); returning.setMatch(match);
        returning.setDateTime(race.getDateTime().plus(1, ChronoUnit.DAYS)); returning.setHomeTeamOverride(home); returning.setAwayTeamOverride(away);
        match.getRaces().addAll(List.of(outbound, returning));
        var both = new ChannelPickActor("123", "456", "12345", Set.of(new ChannelPickActor.Binding(season.getId(), home.getId()),
                new ChannelPickActor.Binding(second.getId(), home.getId())));
        when(access.authorizeChannel("123", "456", "12345")).thenReturn(both);
        when(seasons.findById(season.getId())).thenReturn(Optional.of(season)); when(seasons.findById(second.getId())).thenReturn(Optional.of(second));
        when(races.findByMatchdaySeasonId(season.getId())).thenReturn(List.of(race));
        when(races.findByMatchdaySeasonId(second.getId())).thenReturn(List.of(outbound, returning));
        // when
        var listed = service.listHomeRaces(both);
        // then
        assertThat(listed).extracting(org.ctc.domain.picks.HomeRaceTarget::raceId).containsExactlyInAnyOrder(race.getId(), returning.getId());
        assertThat(listed.stream().filter(row -> row.raceId().equals(returning.getId())).findFirst().orElseThrow().label())
                .contains(second.getDisplayLabel(), "Second matchday", "T-AWAY", "Race 2");
    }

    @Test
    void givenOwnConfirmedPickAfterRaceDecision_whenListing_thenKeepReadOnlyRecoveryTarget() {
        // given
        var pick = new MatchdayPick(race, season, home); pick.submit();
        race.getMatch().setHomeScore(0);
        when(picks.findSnapshotByRaceId(race.getId())).thenReturn(Optional.of(pick));
        when(seasons.findById(season.getId())).thenReturn(Optional.of(season));
        when(races.findByMatchdaySeasonId(season.getId())).thenReturn(List.of(race));
        // when
        var listed = service.listHomeRaces(channel());
        // then
        assertThat(listed).hasSize(1);
        assertThat(listed.getFirst().editable()).isFalse();
        assertThat(listed.getFirst().state()).isEqualTo(PickState.SUBMITTED);
    }

    @Test
    void givenManagementActorFromOldRestoreGeneration_whenLocking_thenRejectInsideAdmittedTransactionAfterTargetLocks() {
        // given
        var manager = new ManagementPickActor("test-manager", epoch.managementGeneration()); epoch.afterRestore(null);
        // when / then
        assertThatThrownBy(() -> service.lockForManagement(race.getId(), manager)).isInstanceOf(BusinessRuleException.class).hasMessageContaining("reset");
        var order = inOrder(seasons, races);
        order.verify(races).findById(race.getId()); order.verify(seasons).findByIdForUpdate(season.getId());
        order.verify(races).findBySeasonForSelectionUpdate(season.getId());
    }

    @Test
    void givenManagementFormFromPreviousProcess_whenLockingAfterRestoreAndRestart_thenRejectOldContextAndAcceptFreshForm() {
        // given
        var previousProcess = new PickSessionEpoch();
        var oldForm = new ManagementPickActor("test-manager", previousProcess.managementGeneration());
        previousProcess.afterRestore(null);
        // when / then: the service uses a fresh process epoch whose numeric counter is zero again
        assertThatThrownBy(() -> service.lockForManagement(race.getId(), oldForm))
                .isInstanceOf(BusinessRuleException.class).hasMessageContaining("reset");
        assertThat(service.lockForManagement(race.getId(), new ManagementPickActor("test-manager", epoch.managementGeneration()))).isNotNull();
    }

}
