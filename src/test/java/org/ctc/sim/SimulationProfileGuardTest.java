package org.ctc.sim;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class SimulationProfileGuardTest {

    private static final Map<String, String> ADDRESSES = Map.of(
            "localhost", "127.0.0.1", "discord-standin", "172.28.0.5", "discord.com", "162.159.135.232",
            "elsewhere", "172.28.0.9", "standin-v6", "fd12:3456:789a::5");

    private static final Function<String, InetAddress[]> RESOLVER = host -> {
        try {
            return new InetAddress[]{InetAddress.getByName(ADDRESSES.getOrDefault(host, "8.8.8.8"))};
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    };

    private static MockEnvironment simulation() {
        var env = new MockEnvironment();
        env.setActiveProfiles("docker", "sim");
        env.setProperty("app.sim.standin-host", "discord-standin");
        env.setProperty("app.discord.base-url", "http://discord-standin:8790/api/v10");
        env.setProperty("app.discord.allowed-hosts", "discord-standin,localhost");
        env.setProperty("app.discord.attachment-hosts", "discord-standin");
        return env;
    }

    @Test
    void givenLoopbackOrStandinHosts_whenChecking_thenNoProblems() {
        // when / then
        assertThat(SimulationProfileGuard.problems(simulation(), RESOLVER)).isEmpty();
    }

    @Test
    void givenPublicBaseUrl_whenChecking_thenNamesAppDiscordBaseUrl() {
        // given
        var env = simulation();
        env.setProperty("app.discord.base-url", "https://discord.com/api/v10");

        // when / then
        assertThat(SimulationProfileGuard.problems(env, RESOLVER)).singleElement().asString()
                .startsWith("app.discord.base-url");
    }

    @Test
    void givenDiscordComAllowed_whenChecking_thenNamesAllowedHosts() {
        // given
        var env = simulation();
        env.setProperty("app.discord.allowed-hosts", "discord-standin,discord.com");

        // when / then
        assertThat(SimulationProfileGuard.problems(env, RESOLVER)).singleElement().asString()
                .startsWith("app.discord.allowed-hosts");
    }

    @Test
    void givenPrivateHostOtherThanTheStandin_whenChecking_thenNamesAttachmentHosts() {
        // given
        var env = simulation();
        env.setProperty("app.discord.attachment-hosts", "elsewhere");

        // when / then
        assertThat(SimulationProfileGuard.problems(env, RESOLVER)).singleElement().asString()
                .startsWith("app.discord.attachment-hosts");
    }

    @Test
    void givenProdActive_whenChecking_thenRefusesProd() {
        // given
        var env = simulation();
        env.setActiveProfiles("prod", "sim");

        // when / then
        assertThat(SimulationProfileGuard.problems(env, RESOLVER)).contains("the sim profile cannot run together with prod");
    }

    @Test
    void givenStandinOnIpv6UniqueLocalNetwork_whenChecking_thenNoProblems() {
        // given
        var env = simulation();
        env.setProperty("app.sim.standin-host", "standin-v6");
        env.setProperty("app.discord.base-url", "http://standin-v6:8790/api/v10");
        env.setProperty("app.discord.allowed-hosts", "standin-v6");
        env.setProperty("app.discord.attachment-hosts", "standin-v6");

        // when / then
        assertThat(SimulationProfileGuard.problems(env, RESOLVER)).as("an IPv6 Compose network is private too").isEmpty();
    }

    @Test
    void givenLoopbackCaller_whenCheckingSimCaller_thenAllowed() {
        // when / then
        assertThat(SimulationNetwork.allowedCaller("127.0.0.1", "discord-standin", RESOLVER)).isTrue();
    }

    @Test
    void givenStandinCaller_whenCheckingSimCaller_thenAllowed() {
        // when / then
        assertThat(SimulationNetwork.allowedCaller("172.28.0.5", "discord-standin", RESOLVER)).isTrue();
    }

    @Test
    void givenOtherPrivateAddress_whenCheckingSimCaller_thenRefused() {
        // when / then
        assertThat(SimulationNetwork.allowedCaller("192.168.1.20", "discord-standin", RESOLVER))
                .as("a LAN peer cannot post interactions as any Discord user").isFalse();
    }

    @Test
    void givenUnresolvableStandin_whenCheckingSimCaller_thenOnlyLoopbackAllowed() {
        // given
        Function<String, InetAddress[]> failing = host -> { throw new IllegalStateException("no such host"); };

        // when / then
        assertThat(SimulationNetwork.allowedCaller("172.28.0.5", "discord-standin", failing)).isFalse();
        assertThat(SimulationNetwork.allowedCaller("::1", "discord-standin", failing)).isTrue();
    }
}
