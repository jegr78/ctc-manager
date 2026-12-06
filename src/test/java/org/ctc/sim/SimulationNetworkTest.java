package org.ctc.sim;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class SimulationNetworkTest {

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
