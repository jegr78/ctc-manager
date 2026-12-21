package org.ctc.live.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestWrapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Allows each client a fixed number of requests per minute and answers 429 beyond it. The client is the rightmost
 * {@code X-Forwarded-For} entry when the socket peer is a trusted proxy, else the peer; IPv6 clients count per /64.
 * A full table evicts the client whose window started first, so a flood of addresses never locks others out.
 */
@Slf4j
public class LiveRequestLimiter extends OncePerRequestFilter {

    static final int PER_MINUTE = 120;
    static final int MAX_CLIENTS = 10_000;
    private static final Duration WINDOW = Duration.ofMinutes(1);
    private static final int MAX_CLIENT_LENGTH = 64;
    private static final int MAX_REPORTED_PEERS = 100;

    private final Clock clock;
    private final List<IpAddressMatcher> trustedProxies;
    private final int perMinute;
    private final int maxClients;
    /** Ordered by window start, oldest first: a reset window moves to the end. */
    private final LinkedHashMap<String, Window> windows = new LinkedHashMap<>();
    private final Set<String> reportedPeers = ConcurrentHashMap.newKeySet();

    private record Window(Instant start, int count) { }

    public LiveRequestLimiter(Clock clock, List<String> trustedProxies) {
        this(clock, trustedProxies, PER_MINUTE, MAX_CLIENTS);
    }

    LiveRequestLimiter(Clock clock, List<String> trustedProxies, int perMinute, int maxClients) {
        this.clock = clock;
        this.trustedProxies = trustedProxies.stream().map(String::strip).filter(cidr -> !cidr.isEmpty())
                .map(IpAddressMatcher::new).toList();
        this.perMinute = perMinute;
        this.maxClients = maxClients;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (admit(client(request))) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader("Retry-After", String.valueOf(WINDOW.toSeconds()));
        response.setContentType(MediaType.TEXT_PLAIN_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("Too many requests");
    }

    /** Reads the socket peer and header from the unwrapped request, because a forwarded-header filter rewrites both. */
    String client(HttpServletRequest request) {
        var raw = unwrap(request);
        var remote = raw.getRemoteAddr();
        var forwarded = raw instanceof HttpServletRequest http ? lastLine(http) : null;
        if (!trusted(remote)) {
            if (forwarded != null) reportUntrusted(remote);
            return key(remote);
        }
        if (forwarded == null) return key(remote);
        var entries = forwarded.split(",");
        var last = entries[entries.length - 1].strip();
        if (last.isEmpty()) return key(remote);
        return key(last.length() > MAX_CLIENT_LENGTH ? last.substring(0, MAX_CLIENT_LENGTH) : last);
    }

    /** The proxy appends to the last header line; earlier lines come from the client. */
    private static String lastLine(HttpServletRequest request) {
        var lines = request.getHeaders("X-Forwarded-For");
        String last = null;
        while (lines != null && lines.hasMoreElements()) last = lines.nextElement();
        return last;
    }

    /** Names each untrusted peer once, so the operator learns the proxy address to trust. */
    private void reportUntrusted(String peer) {
        if (reportedPeers.size() >= MAX_REPORTED_PEERS || !reportedPeers.add(String.valueOf(peer))) return;
        log.info("Ignoring X-Forwarded-For from untrusted peer {}", peer);
    }

    synchronized int trackedClients() {
        return windows.size();
    }

    private static ServletRequest unwrap(ServletRequest request) {
        var current = request;
        while (current instanceof ServletRequestWrapper wrapper) current = wrapper.getRequest();
        return current;
    }

    /** IPv6 addresses count per /64, the block one subscriber usually holds. */
    private static String key(String address) {
        if (address == null) return "";
        if (address.indexOf(':') < 0) return address;
        try {
            var parsed = InetAddress.ofLiteral(address.startsWith("[") && address.endsWith("]")
                    ? address.substring(1, address.length() - 1) : address);
            if (!(parsed instanceof Inet6Address)) return parsed.getHostAddress();
            return HexFormat.of().formatHex(parsed.getAddress(), 0, 8) + "::/64";
        } catch (IllegalArgumentException notALiteral) {
            return address;
        }
    }

    private boolean trusted(String remote) {
        return remote != null && trustedProxies.stream().anyMatch(matcher -> matcher.matches(remote));
    }

    private synchronized boolean admit(String client) {
        var now = clock.instant();
        dropExpired(now);
        var current = windows.get(client);
        if (current != null && !expired(current, now)) {
            var next = new Window(current.start(), current.count() + 1);
            windows.put(client, next);
            return next.count() <= perMinute;
        }
        windows.remove(client);
        while (windows.size() >= maxClients) windows.pollFirstEntry();
        windows.put(client, new Window(now, 1));
        return true;
    }

    private void dropExpired(Instant now) {
        var oldest = windows.firstEntry();
        while (oldest != null && expired(oldest.getValue(), now)) {
            windows.pollFirstEntry();
            oldest = windows.firstEntry();
        }
    }

    private static boolean expired(Window window, Instant now) {
        return !now.isBefore(window.start().plus(WINDOW));
    }
}
