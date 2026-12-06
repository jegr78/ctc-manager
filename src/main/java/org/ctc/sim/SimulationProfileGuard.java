package org.ctc.sim;

import jakarta.annotation.PostConstruct;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/** Stops a {@code sim} instance whose Discord traffic could leave the machine or the simulation's own network. */
@Component
@Profile("sim")
@RequiredArgsConstructor
public class SimulationProfileGuard {

    private static final Set<String> REAL_DISCORD = Set.of("discord.com", "discordapp.com", "cdn.discordapp.com");

    private final Environment environment;

    @PostConstruct
    void check() {
        var problems = problems(environment, SimulationProfileGuard::resolve);
        if (!problems.isEmpty()) {
            throw new IllegalStateException("The sim profile refuses to start: " + String.join("; ", problems));
        }
    }

    public static List<String> problems(Environment env, Function<String, InetAddress[]> resolver) {
        var problems = new ArrayList<String>();
        if (env.acceptsProfiles(Profiles.of("prod"))) problems.add("the sim profile cannot run together with prod");
        var standin = env.getProperty("app.sim.standin-host", "");
        checkHost(problems, "app.discord.base-url", hostOf(env.getProperty("app.discord.base-url", "")), standin, resolver);
        for (var property : List.of("app.discord.allowed-hosts", "app.discord.attachment-hosts")) {
            Arrays.stream(env.getProperty(property, "").split(",")).map(String::trim).filter(host -> !host.isEmpty())
                    .forEach(host -> checkHost(problems, property, host, standin, resolver));
        }
        return problems;
    }

    private static void checkHost(List<String> problems, String property, String host, String standin,
                                  Function<String, InetAddress[]> resolver) {
        if (host == null || host.isBlank()) {
            problems.add(property + ": no host");
            return;
        }
        if (REAL_DISCORD.contains(host.toLowerCase())) {
            problems.add(property + ": " + host + " is real Discord");
            return;
        }
        InetAddress[] addresses;
        try {
            addresses = resolver.apply(host);
        } catch (RuntimeException e) {
            problems.add(property + ": " + host + " cannot be resolved");
            return;
        }
        boolean loopback = addresses.length > 0 && Arrays.stream(addresses).allMatch(InetAddress::isLoopbackAddress);
        boolean standinNetwork = host.equalsIgnoreCase(standin) && addresses.length > 0
                && Arrays.stream(addresses).allMatch(InetAddress::isSiteLocalAddress);
        if (!loopback && !standinNetwork) {
            problems.add(property + ": " + host + " is neither loopback nor the stand-in in the simulation network");
        }
    }

    private static String hostOf(String url) {
        try {
            return URI.create(url).getHost();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static InetAddress[] resolve(String host) {
        try {
            return InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }
}
