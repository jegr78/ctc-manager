package org.ctc.discord.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.DiscordRestClient.GuildMember;
import org.ctc.discord.DiscordRestClient.MemberUser;
import org.ctc.discord.exception.DiscordNotFoundException;
import org.ctc.discord.exception.DiscordTransientException;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GuildMemberNamesTest {

    private static final String GUILD = "123456789012345678";
    private static final String ONE = "300000000000000001";
    private static final String TWO = "300000000000000002";
    private static final Instant NOW = Instant.parse("2027-02-01T18:00:00Z");

    private final DiscordRestClient discord = mock(DiscordRestClient.class);
    private final DiscordGlobalConfigRepository configs = mock(DiscordGlobalConfigRepository.class);
    private final DiscordGlobalConfig config = new DiscordGlobalConfig();
    private final Clock clock = mock(Clock.class);
    private final GuildMemberNames names = new GuildMemberNames(discord, configs, clock);

    @BeforeEach
    void setUp() {
        config.setGuildId(GUILD);
        when(configs.findFirstByOrderByIdAsc()).thenReturn(config);
        when(clock.instant()).thenReturn(NOW);
    }

    @Test
    void givenMembers_whenNamed_thenTheServersNameCountsAndIsAskedOnceAnHour() throws Exception {
        // given
        when(discord.fetchGuildMember(GUILD, ONE)).thenReturn(member(ONE, "Test Nick"));
        when(discord.fetchGuildMember(GUILD, TWO)).thenReturn(member(TWO, null));

        // when / then
        assertThat(names.of(List.of(ONE, TWO, ONE))).isEqualTo(Map.of(ONE, "Test Nick", TWO, "Test Global"));
        names.of(List.of(ONE));
        verify(discord, times(1)).fetchGuildMember(GUILD, ONE);
        when(clock.instant()).thenReturn(NOW.plus(Duration.ofHours(1)));
        names.of(List.of(ONE));
        verify(discord, times(2)).fetchGuildMember(GUILD, ONE);
    }

    @Test
    void givenSomebodyWhoLeft_whenNamed_thenTheOthersStillHaveTheirNames() throws Exception {
        // given
        when(discord.fetchGuildMember(GUILD, ONE)).thenThrow(new DiscordNotFoundException("gone", null));
        when(discord.fetchGuildMember(GUILD, TWO)).thenReturn(member(TWO, "Test Nick"));

        // when / then
        assertThat(names.of(List.of(ONE, TWO))).isEqualTo(Map.of(TWO, "Test Nick"));
        names.of(List.of(ONE));
        verify(discord, times(1)).fetchGuildMember(GUILD, ONE);
    }

    @Test
    void givenDiscordDoesNotAnswer_whenNamed_thenNobodyIsAndThePageWaitsOnlyOnce() throws Exception {
        // given
        when(discord.fetchGuildMember(any(), any())).thenThrow(new DiscordTransientException("later", null));

        // when / then
        assertThat(names.of(List.of(ONE, TWO))).isEmpty();
        verify(discord, times(1)).fetchGuildMember(any(), any());
    }

    @Test
    void givenNoServer_whenNamed_thenDiscordIsNotAsked() {
        // given
        config.setGuildId(null);

        // when / then
        assertThat(names.of(List.of(ONE))).isEmpty();
        verifyNoInteractions(discord);
    }

    private static GuildMember member(String id, String nick) {
        return new GuildMember(nick, new MemberUser(id, "test.user", "Test Global", false));
    }
}
