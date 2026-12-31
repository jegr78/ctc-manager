package org.ctc.domain.service;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.RetryLaterException;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TeamPickChannelBinding;
import org.ctc.domain.picks.PickChannelPermissionSource;
import org.ctc.domain.picks.RosterAccessException;
import org.ctc.domain.picks.RosterActor;
import org.ctc.domain.picks.TeamRoleRequiredException;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.MatchdayPickRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamPickChannelBindingRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RosterAccessTest {
    static final String GUILD = "100000000000000001", CHANNEL = "200000000000000002", USER = "300000000000000003";
    static final String TEAM_ROLE = "400000000000000004", MANAGER_ROLE = "400000000000000005";
    static final String UNAVAILABLE = "Private channel access is unavailable";
    static final String NO_SEASON = "There is no active season";
    static final String NOT_LINKED = "This channel is not linked to a team of the active season";
    static final String ROLE_NOT_SET_UP = "The Team Manager role is not set up yet. Ask management to enter it in CTC Manager";
    static final String MANAGERS_ONLY = "Only team managers can manage the roster. You need the Team Manager role";

    final TeamPickChannelBindingRepository bindings = mock(TeamPickChannelBindingRepository.class);
    final PickChannelPermissionSource permissions = mock(PickChannelPermissionSource.class);
    final DiscordGlobalConfigRepository configs = mock(DiscordGlobalConfigRepository.class);
    final MatchRepository matches = mock(MatchRepository.class);
    final SeasonRepository seasons = mock(SeasonRepository.class);
    final PickSessionEpoch epoch = new PickSessionEpoch();
    final PickAccessService service = new PickAccessService(bindings, permissions, configs, matches,
            mock(RaceRepository.class), mock(MatchdayPickRepository.class), seasons, epoch);
    final DiscordGlobalConfig config = new DiscordGlobalConfig();
    final Season season = season("Test active season");
    final Season otherSeason = season("Test other season");
    final Team team = team("T-ROS");

    @BeforeEach
    void setUp() {
        // given
        team.setDiscordRoleId(TEAM_ROLE);
        config.setGuildId(GUILD);
        config.setTeamManagerRoleId(MANAGER_ROLE);
        when(configs.findFirstByOrderByIdAsc()).thenReturn(config);
        when(seasons.findByActiveTrue()).thenReturn(Optional.of(season));
        bind(season, team);
        roles(TEAM_ROLE, MANAGER_ROLE);
    }

    @Test
    void givenManagerInTheTeamChannel_whenAuthorizing_thenNameSeasonTeamAndGenerationFromOneRoleRead() {
        // given
        epoch.afterRestore(null);

        // when
        var actor = authorize();

        // then
        assertThat(actor).isEqualTo(new RosterActor(GUILD, CHANNEL, USER, season.getId(), team.getId(), team.getId(), 1));
        verify(permissions).currentPrivateRoles(GUILD, CHANNEL, USER);
    }

    @Test
    void givenChannelOfASubTeam_whenAuthorizing_thenResolveTheMainTeam() {
        // given
        var sub = team("T-SUB");
        sub.setParentTeam(team);
        bind(season, sub);

        // when
        var actor = authorize();

        // then
        assertThat(actor.teamId()).isEqualTo(team.getId());
        assertThat(actor.bindingTeamId()).isEqualTo(sub.getId());
    }

    @Test
    void givenChannelOfATeamReplacedWithinItsCommunity_whenAuthorizing_thenResolveTheMainTeam() {
        // given
        var sub = team("T-SUB");
        sub.setParentTeam(team);
        bind(season, sub);
        var successor = team("T-SUB B");
        successor.setParentTeam(team);
        replace(sub, successor);

        // when
        var actor = authorize();

        // then
        assertThat(actor.teamId()).isEqualTo(team.getId());
        assertThat(actor.bindingTeamId()).isEqualTo(sub.getId());
    }

    @Test
    void givenChannelOfATeamReplacedByAnotherCommunity_whenAuthorizing_thenRefuse() {
        // given
        replace(team, team("T-NEW"));

        // when / then
        assertRefused("Another community replaced your team this season. Its roster needs a channel of its own");
    }

    private void replace(Team former, Team successor) {
        var replaced = new SeasonTeam(season, former);
        var active = new SeasonTeam(season, successor);
        replaced.setSuccessor(active);
        season.getSeasonTeams().addAll(List.of(replaced, active));
    }

    @Test
    void givenBindingsOfTwoSeasons_whenAuthorizing_thenOnlyTheActiveSeasonCounts() {
        // given
        var formerTeam = team("T-OLD");
        formerTeam.setDiscordRoleId("400000000000000009");
        when(bindings.findByGuildIdAndChannelId(GUILD, CHANNEL)).thenReturn(List.of(
                new TeamPickChannelBinding(otherSeason, formerTeam, GUILD, CHANNEL), new TeamPickChannelBinding(season, team, GUILD, CHANNEL)));

        // when
        var actor = authorize();

        // then
        assertThat(actor.seasonId()).isEqualTo(season.getId());
        assertThat(actor.teamId()).isEqualTo(team.getId());
    }

    @Test
    void givenOnlyTheRoleOfAnotherSeasonsTeam_whenAuthorizing_thenRequireTheRoleOfTheActiveOne() {
        // given
        var formerTeam = team("T-OLD");
        formerTeam.setDiscordRoleId("400000000000000009");
        when(bindings.findByGuildIdAndChannelId(GUILD, CHANNEL)).thenReturn(List.of(
                new TeamPickChannelBinding(otherSeason, formerTeam, GUILD, CHANNEL), new TeamPickChannelBinding(season, team, GUILD, CHANNEL)));
        roles("400000000000000009", MANAGER_ROLE);

        // when / then
        assertThatThrownBy(this::authorize).isInstanceOf(TeamRoleRequiredException.class);
    }

    @Test
    void givenARestoreWhileTheRolesAreRead_whenAuthorizing_thenRefuse() {
        // given
        when(permissions.currentPrivateRoles(GUILD, CHANNEL, USER)).thenAnswer(read -> {
            epoch.afterRestore(null);
            return Set.of(TEAM_ROLE, MANAGER_ROLE);
        });

        // when / then
        assertThatThrownBy(this::authorize).isExactlyInstanceOf(BusinessRuleException.class).hasMessage(UNAVAILABLE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"foreign-guild", "public-channel", "match-channel", "unbound", "lookup-failed"})
    void givenUnavailableChannel_whenAuthorizing_thenRefuseWithoutNamingAnythingElse(String cause) {
        // given
        when(seasons.findByActiveTrue()).thenReturn(Optional.empty());
        config.setTeamManagerRoleId(null);
        switch (cause) {
            case "foreign-guild" -> config.setGuildId("999");
            case "public-channel" -> when(permissions.currentPrivateRoles(GUILD, CHANNEL, USER)).thenReturn(null);
            case "match-channel" -> when(matches.existsByDiscordChannelId(CHANNEL)).thenReturn(true);
            case "unbound" -> when(bindings.findByGuildIdAndChannelId(GUILD, CHANNEL)).thenReturn(List.of());
            default -> when(permissions.currentPrivateRoles(GUILD, CHANNEL, USER)).thenThrow(new IllegalStateException("offline fixture"));
        }

        // when / then
        assertThatThrownBy(this::authorize).isExactlyInstanceOf(BusinessRuleException.class).hasMessage(UNAVAILABLE);
    }

    @Test
    void givenNoActiveSeason_whenAuthorizing_thenSaySoBeforeAnyRole() {
        // given
        when(seasons.findByActiveTrue()).thenReturn(Optional.empty());
        roles();

        // when / then
        assertRefused(NO_SEASON);
    }

    @Test
    void givenChannelBoundOnlyForAnotherSeason_whenAuthorizing_thenRefuseEvenWithThatTeamsRole() {
        // given
        bind(otherSeason, team);

        // when / then
        assertRefused(NOT_LINKED);
    }

    @Test
    void givenMemberWithoutTheTeamRole_whenAuthorizing_thenRequireItBeforeTheManagerRole() {
        // given
        config.setTeamManagerRoleId(null);
        roles(MANAGER_ROLE);

        // when / then
        assertThatThrownBy(this::authorize).isInstanceOf(TeamRoleRequiredException.class);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "")
    void givenNoManagerRoleConfigured_whenAuthorizing_thenAskForItsSetup(String roleId) {
        // given
        config.setTeamManagerRoleId(roleId);

        // when / then
        assertRefused(ROLE_NOT_SET_UP);
    }

    @Test
    void givenMalformedManagerRoleThatTheMemberHas_whenAuthorizing_thenAskForItsSetup() {
        // given
        config.setTeamManagerRoleId("manager");
        roles(TEAM_ROLE, "manager");

        // when / then
        assertRefused(ROLE_NOT_SET_UP);
    }

    @Test
    void givenMemberWithoutTheManagerRole_whenAuthorizing_thenRefuse() {
        // given
        roles(TEAM_ROLE);

        // when / then
        assertRefused(MANAGERS_ONLY);
    }

    @Test
    void givenDiscordDoesNotAnswer_whenAuthorizing_thenKeepTheReason() {
        // given
        when(permissions.currentPrivateRoles(GUILD, CHANNEL, USER)).thenThrow(new RetryLaterException("Discord did not answer"));

        // when / then
        assertThatThrownBy(this::authorize).isInstanceOf(RetryLaterException.class).hasMessage("Discord did not answer");
    }

    @Test
    void givenUnchangedAccess_whenRechecking_thenLockTheBindingAndReadTheRolesOnce() {
        // given
        var actor = actor();

        // when / then
        assertThatCode(() -> service.recheckRoster(actor)).doesNotThrowAnyException();
        verify(bindings).findCurrentForUpdate(season.getId(), team.getId(), GUILD, CHANNEL);
        verify(permissions).currentPrivateRoles(GUILD, CHANNEL, USER);
    }

    @ParameterizedTest
    @ValueSource(strings = {"restored", "binding-removed", "other-season-active"})
    void givenChangedScope_whenRechecking_thenRefuse(String cause) {
        // given
        var actor = actor();
        switch (cause) {
            case "restored" -> epoch.afterRestore(null);
            case "binding-removed" -> when(bindings.findCurrentForUpdate(season.getId(), team.getId(), GUILD, CHANNEL)).thenReturn(Optional.empty());
            default -> {
                when(seasons.findByActiveTrue()).thenReturn(Optional.of(otherSeason));
                when(bindings.findByGuildIdAndChannelId(GUILD, CHANNEL)).thenReturn(List.of(
                        new TeamPickChannelBinding(season, team, GUILD, CHANNEL), new TeamPickChannelBinding(otherSeason, team, GUILD, CHANNEL)));
            }
        }

        // when / then
        assertThatThrownBy(() -> service.recheckRoster(actor)).isExactlyInstanceOf(BusinessRuleException.class).hasMessage(UNAVAILABLE);
    }

    @Test
    void givenTeamReplacedByAnotherCommunity_whenRechecking_thenRefuseWithItsReason() {
        // given
        var actor = actor();
        replace(team, team("T-NEW"));

        // when / then
        assertThatThrownBy(() -> service.recheckRoster(actor)).isInstanceOf(RosterAccessException.class)
                .hasMessage("Another community replaced your team this season. Its roster needs a channel of its own");
    }

    @Test
    void givenLostManagerRole_whenRechecking_thenRefuseWithItsReason() {
        // given
        var actor = actor();
        roles(TEAM_ROLE);

        // when / then
        assertThatThrownBy(() -> service.recheckRoster(actor)).isInstanceOf(RosterAccessException.class).hasMessage(MANAGERS_ONLY);
    }

    @Test
    void givenLostTeamRole_whenRechecking_thenRequireItAgain() {
        // given
        var actor = actor();
        roles(MANAGER_ROLE);

        // when / then
        assertThatThrownBy(() -> service.recheckRoster(actor)).isInstanceOf(TeamRoleRequiredException.class);
    }

    @Test
    void givenSeasonNoLongerActive_whenRechecking_thenSaySo() {
        // given
        var actor = actor();
        when(seasons.findByActiveTrue()).thenReturn(Optional.empty());

        // when / then
        assertThatThrownBy(() -> service.recheckRoster(actor)).isInstanceOf(RosterAccessException.class).hasMessage(NO_SEASON);
    }

    private RosterActor authorize() {
        return service.authorizeRoster(GUILD, CHANNEL, USER);
    }

    private RosterActor actor() {
        return new RosterActor(GUILD, CHANNEL, USER, season.getId(), team.getId(), team.getId(), epoch.getAsLong());
    }

    private void assertRefused(String message) {
        assertThatThrownBy(this::authorize).isInstanceOf(RosterAccessException.class).hasMessage(message);
    }

    private void bind(Season boundSeason, Team boundTeam) {
        var binding = new TeamPickChannelBinding(boundSeason, boundTeam, GUILD, CHANNEL);
        when(bindings.findByGuildIdAndChannelId(GUILD, CHANNEL)).thenReturn(List.of(binding));
        when(bindings.findCurrentForUpdate(boundSeason.getId(), boundTeam.getId(), GUILD, CHANNEL)).thenReturn(Optional.of(binding));
    }

    private void roles(String... roles) {
        when(permissions.currentPrivateRoles(GUILD, CHANNEL, USER)).thenReturn(Set.of(roles));
    }

    private static Season season(String name) {
        var season = new Season(name);
        season.setId(UUID.randomUUID());
        return season;
    }

    private static Team team(String shortName) {
        var team = new Team("Test " + shortName, shortName);
        team.setId(UUID.randomUUID());
        return team;
    }
}
