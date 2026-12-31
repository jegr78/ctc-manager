package org.ctc.domain.service;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.*;
import org.ctc.domain.picks.*;
import org.ctc.domain.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PickAccessServiceTest {
    static final String GUILD = "100000000000000001", CHANNEL = "200000000000000002", USER = "300000000000000003", TEAM_ROLE = "400000000000000004";
    final TeamPickChannelBindingRepository bindings = mock(TeamPickChannelBindingRepository.class);
    final PickChannelPermissionSource permissions = mock(PickChannelPermissionSource.class);
    final DiscordGlobalConfigRepository configs = mock(DiscordGlobalConfigRepository.class);
    final MatchRepository matches = mock(MatchRepository.class);
    final RaceRepository races = mock(RaceRepository.class);
    final MatchdayPickRepository picks = mock(MatchdayPickRepository.class);
    final PickSessionEpoch epoch = new PickSessionEpoch();
    final PickAccessService service = new PickAccessService(bindings, permissions, configs, matches, races, picks, mock(SeasonRepository.class), epoch);
    final Season season = new Season("Test private channel access");
    final Team home = new Team();
    final Team away = new Team();
    final Race race = new Race();
    TeamPickChannelBinding binding;

    @BeforeEach
    void setUp() {
        // given
        season.setId(UUID.randomUUID()); home.setId(UUID.randomUUID()); away.setId(UUID.randomUUID());
        home.setDiscordRoleId(TEAM_ROLE);
        var phase = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.LEAGUE, 0);
        var day = new Matchday(phase, "Test authorization target", 1);
        day.setId(UUID.randomUUID());
        race.setId(UUID.randomUUID()); race.setMatchday(day); race.setMatch(new Match(day, home, away));
        race.setDateTime(Instant.parse("2035-01-01T20:00:00Z"));
        binding = new TeamPickChannelBinding(season, home, GUILD, CHANNEL);
        var config = new DiscordGlobalConfig(); config.setGuildId(GUILD);
        when(configs.findFirstByOrderByIdAsc()).thenReturn(config);
        when(bindings.findByGuildIdAndChannelId(GUILD, CHANNEL)).thenReturn(List.of(binding));
        when(permissions.currentPrivateRoles(GUILD, CHANNEL, USER)).thenReturn(Set.of(TEAM_ROLE));
        when(races.findById(race.getId())).thenReturn(Optional.of(race));
    }

    @Test
    void givenPrivateChannelMemberWithoutManagerRoleOrSelectedRace_whenAuthorizingChannel_thenReturnOnlyExplicitScope() {
        // when
        var result = new AtomicReference<ChannelPickActor>();
        assertThatCode(() -> result.set(service.authorizeChannel(GUILD, CHANNEL, USER))).doesNotThrowAnyException();
        // then
        assertThat(result.get()).isEqualTo(channel());
        verify(permissions).currentPrivateRoles(GUILD, CHANNEL, USER);
        verifyNoInteractions(races, picks);
        verify(configs, never()).save(any());
    }

    @Test
    void givenDiscordDoesNotAnswer_whenAuthorizingChannel_thenKeepTheReason() {
        // given
        when(permissions.currentPrivateRoles(GUILD, CHANNEL, USER)).thenThrow(new org.ctc.domain.exception.RetryLaterException("Discord did not answer"));
        // when / then
        assertThatThrownBy(() -> service.authorizeChannel(GUILD, CHANNEL, USER))
                .isInstanceOf(org.ctc.domain.exception.RetryLaterException.class).hasMessage("Discord did not answer");
    }

    @Test
    void givenChannelMemberWithoutTheTeamRole_whenAuthorizingChannel_thenDenyWithTheRoleRequirement() {
        // given
        when(permissions.currentPrivateRoles(GUILD, CHANNEL, USER)).thenReturn(Set.of("400000000000000099"));

        // when / then
        assertThatThrownBy(() -> service.authorizeChannel(GUILD, CHANNEL, USER))
                .hasMessage("Picks and lineups need your team's Discord role");
    }

    @Test
    void givenSubTeamBindingAndParentRole_whenAuthorizingChannel_thenTheParentRoleServes() {
        // given
        var organisation = new Team(); organisation.setId(UUID.randomUUID()); organisation.setDiscordRoleId("400000000000000006");
        var sub = new Team(); sub.setId(UUID.randomUUID()); sub.setParentTeam(organisation);
        when(bindings.findByGuildIdAndChannelId(GUILD, CHANNEL)).thenReturn(List.of(new TeamPickChannelBinding(season, sub, GUILD, CHANNEL)));
        when(permissions.currentPrivateRoles(GUILD, CHANNEL, USER)).thenReturn(Set.of("400000000000000006"));

        // when
        var actor = service.authorizeChannel(GUILD, CHANNEL, USER);

        // then
        assertThat(actor.bindings()).containsExactly(new ChannelPickActor.Binding(season.getId(), sub.getId()));
    }

    @Test
    void givenExactChannelBoundInTwoSeasons_whenAuthorizingBeforeChoosingTarget_thenRetainBothExplicitScopes() {
        // given
        var other = new Season("Test another explicit season"); other.setId(UUID.randomUUID());
        when(bindings.findByGuildIdAndChannelId(GUILD, CHANNEL)).thenReturn(List.of(binding,
                new TeamPickChannelBinding(other, home, GUILD, CHANNEL)));
        var result = new AtomicReference<ChannelPickActor>();
        // when
        assertThatCode(() -> result.set(service.authorizeChannel(GUILD, CHANNEL, USER))).doesNotThrowAnyException();
        // then
        assertThat(result.get().bindings()).containsExactlyInAnyOrder(new ChannelPickActor.Binding(season.getId(), home.getId()),
                new ChannelPickActor.Binding(other.getId(), home.getId()));
        verifyNoInteractions(races, picks);
    }

    @ParameterizedTest
    @ValueSource(strings = {"dm", "other-guild", "invalid-user", "unbound", "shared-match", "revoked", "lookup-failed", "ambiguous"})
    void givenUnauthorizedChannelContext_whenAuthorizing_thenDenyWithoutAnyPrivateTargetRead(String cause) {
        // given
        if (cause.equals("other-guild")) {
            when(bindings.findByGuildIdAndChannelId("999", CHANNEL)).thenReturn(List.of(new TeamPickChannelBinding(season, home, "999", CHANNEL)));
            when(permissions.currentPrivateRoles("999", CHANNEL, USER)).thenReturn(Set.of(TEAM_ROLE));
        }
        if (cause.equals("invalid-user")) when(permissions.currentPrivateRoles(GUILD, CHANNEL, "spoofed")).thenReturn(Set.of(TEAM_ROLE));
        if (cause.equals("unbound")) when(bindings.findByGuildIdAndChannelId(GUILD, CHANNEL)).thenReturn(List.of());
        if (cause.equals("shared-match")) when(matches.existsByDiscordChannelId(CHANNEL)).thenReturn(true);
        if (cause.equals("revoked")) when(permissions.currentPrivateRoles(GUILD, CHANNEL, USER)).thenReturn(null);
        if (cause.equals("lookup-failed")) when(permissions.currentPrivateRoles(GUILD, CHANNEL, USER)).thenThrow(new IllegalStateException("offline fixture"));
        if (cause.equals("ambiguous")) when(bindings.findByGuildIdAndChannelId(GUILD, CHANNEL)).thenReturn(List.of(binding,
                new TeamPickChannelBinding(season, away, GUILD, CHANNEL)));
        // when / then
        assertThatThrownBy(() -> service.authorizeChannel(cause.equals("dm") ? null : cause.equals("other-guild") ? "999" : GUILD,
                CHANNEL, cause.equals("invalid-user") ? "spoofed" : USER)).isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("unavailable");
        verifyNoInteractions(races, picks);
    }

    @Test
    void givenCurrentChannelScope_whenSelectingEffectiveHomeRace_thenAuthorizeItsExactStoredIdentity() {
        // given
        var result = new AtomicReference<AuthorizedPickActor>();
        // when
        assertThatCode(() -> result.set(service.authorizeTarget(channel(), race.getId()))).doesNotThrowAnyException();
        // then
        assertThat(result.get().raceId()).isEqualTo(race.getId());
        assertThat(result.get().seasonId()).isEqualTo(season.getId());
        assertThat(result.get().teamId()).isEqualTo(home.getId());
        assertThat(result.get().userId()).isEqualTo(USER);
        assertThat(result.get().channel()).isEqualTo(new AuthorizedPickActor.ChannelContext(GUILD, CHANNEL, epoch.getAsLong(), home.getId()));
    }

    @Test
    void givenChannelBoundToParentOrganisation_whenSelectingSubTeamHomeRace_thenAuthorizeConcreteHomeAndRecheckOrganisationBinding() {
        // given
        var organisation = new Team("Test organisation", "T-ORG"); organisation.setId(UUID.randomUUID()); organisation.setDiscordRoleId(TEAM_ROLE);
        home.setParentTeam(organisation);
        var parentBinding = new TeamPickChannelBinding(season, organisation, GUILD, CHANNEL);
        when(bindings.findByGuildIdAndChannelId(GUILD, CHANNEL)).thenReturn(List.of(parentBinding));
        when(bindings.findCurrentForUpdate(season.getId(), organisation.getId(), GUILD, CHANNEL)).thenReturn(Optional.of(parentBinding));
        // when
        var actor = service.authorizeTarget(new ChannelPickActor(GUILD, CHANNEL, USER,
                java.util.Set.of(new ChannelPickActor.Binding(season.getId(), organisation.getId()))), race.getId());
        // then
        assertThat(actor.teamId()).as("the pick belongs to the fielding sub-team").isEqualTo(home.getId());
        assertThat(actor.channel().bindingTeamId()).isEqualTo(organisation.getId());
        assertThatCode(() -> service.recheck(actor)).doesNotThrowAnyException();
    }

    @Test
    void givenChannelBoundToAnotherOrganisation_whenSelectingHomeRace_thenDenyAccess() {
        // given
        var foreign = new Team("Test foreign organisation", "T-FOREIGN"); foreign.setId(UUID.randomUUID()); foreign.setDiscordRoleId(TEAM_ROLE);
        when(bindings.findByGuildIdAndChannelId(GUILD, CHANNEL)).thenReturn(List.of(new TeamPickChannelBinding(season, foreign, GUILD, CHANNEL)));
        // when / then
        assertThatThrownBy(() -> service.authorizeTarget(new ChannelPickActor(GUILD, CHANNEL, USER,
                java.util.Set.of(new ChannelPickActor.Binding(season.getId(), foreign.getId()))), race.getId()))
                .isInstanceOf(BusinessRuleException.class).hasMessage("Private channel access is unavailable");
    }

    @ParameterizedTest
    @ValueSource(strings = {"wrong-home", "wrong-season", "missing-race", "binding-revoked", "permission-revoked", "changed-opponent"})
    void givenStaleOrForeignTarget_whenSelecting_thenDenyAccessToPrivatePick(String cause) {
        // given
        if (cause.equals("wrong-home")) { race.setHomeTeamOverride(away); race.setAwayTeamOverride(home); }
        if (cause.equals("wrong-season")) { var other = new Season("Test foreign season"); other.setId(UUID.randomUUID()); race.getMatchday().getPhase().setSeason(other); }
        if (cause.equals("missing-race")) when(races.findById(race.getId())).thenReturn(Optional.empty());
        if (cause.equals("binding-revoked")) when(bindings.findByGuildIdAndChannelId(GUILD, CHANNEL)).thenReturn(List.of());
        if (cause.equals("permission-revoked")) when(permissions.currentPrivateRoles(GUILD, CHANNEL, USER)).thenReturn(null);
        if (cause.equals("changed-opponent")) {
            var saved = new MatchdayPick(race, season, home);
            when(picks.findSnapshotByRaceId(race.getId())).thenReturn(Optional.of(saved));
            var opponent = new Team(); opponent.setId(UUID.randomUUID()); race.getMatch().setAwayTeam(opponent);
        }
        // when / then
        assertThatThrownBy(() -> service.authorizeTarget(channel(), race.getId())).isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("unavailable");
    }

    @Test
    void givenForgedTeamScopeInOldActor_whenSelectingForeignHome_thenRebuildAuthorityFromCurrentBinding() {
        // given
        race.setHomeTeamOverride(away); race.setAwayTeamOverride(home);
        var forged = new ChannelPickActor(GUILD, CHANNEL, USER, Set.of(new ChannelPickActor.Binding(season.getId(), away.getId())));
        // when / then
        assertThatThrownBy(() -> service.authorizeTarget(forged, race.getId())).isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("unavailable");
    }

    @Test
    void givenHistoricalOwnRaceAfterResults_whenRecoveringReceipt_thenKeepAccessSeparateFromNewSubmissionEligibility() {
        // given
        race.getResults().add(new RaceResult());
        // when / then
        assertThatCode(() -> service.authorizeTarget(channel(), race.getId())).doesNotThrowAnyException();
    }

    @Test
    void givenAuthorizedContext_whenRecheckingUnderWriteLock_thenReadCurrentBindingAndPermissionsAgain() {
        // given
        var actor = new AuthorizedPickActor(race.getId(), season.getId(), home.getId(), USER,
                new AuthorizedPickActor.ChannelContext(GUILD, CHANNEL, epoch.getAsLong(), home.getId()));
        when(bindings.findCurrentForUpdate(season.getId(), home.getId(), GUILD, CHANNEL)).thenReturn(Optional.of(binding));
        // when
        service.recheck(actor);
        // then
        verify(bindings).findCurrentForUpdate(season.getId(), home.getId(), GUILD, CHANNEL);
        verify(permissions).currentPrivateRoles(GUILD, CHANNEL, USER);
    }

    @ParameterizedTest
    @ValueSource(strings = {"removed-binding", "revoked-permission", "restore-generation"})
    void givenRevocationAfterTargetSelection_whenConfirming_thenRejectOldAuthority(String invalid) {
        // given
        var actor = new AuthorizedPickActor(race.getId(), season.getId(), home.getId(), USER,
                new AuthorizedPickActor.ChannelContext(GUILD, CHANNEL, epoch.getAsLong(), home.getId()));
        when(bindings.findCurrentForUpdate(season.getId(), home.getId(), GUILD, CHANNEL)).thenReturn(Optional.of(binding));
        if (invalid.equals("removed-binding")) when(bindings.findCurrentForUpdate(season.getId(), home.getId(), GUILD, CHANNEL)).thenReturn(Optional.empty());
        if (invalid.equals("revoked-permission")) when(permissions.currentPrivateRoles(GUILD, CHANNEL, USER)).thenReturn(null);
        if (invalid.equals("restore-generation")) epoch.afterRestore(null);
        // when / then
        assertThatThrownBy(() -> service.recheck(actor)).isInstanceOf(BusinessRuleException.class).hasMessageContaining("unavailable");
    }

    ChannelPickActor channel() {
        return new ChannelPickActor(GUILD, CHANNEL, USER, Set.of(new ChannelPickActor.Binding(season.getId(), home.getId())));
    }
}
