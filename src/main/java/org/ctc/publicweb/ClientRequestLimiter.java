package org.ctc.publicweb;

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
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Allows each client a fixed number of requests per window and answers 429 beyond it. The client is the rightmost
 * {@code X-Forwarded-For} entry when the socket peer is a trusted proxy, else the peer; IPv6 clients count per /64.
 */
@Slf4j
public class ClientRequestLimiter extends OncePerRequestFilter {

    private static final int MAX_CLIENT_LENGTH = 64;
    private static final int MAX_REPORTED_PEERS = 100;

    private final List<IpAddressMatcher> trustedProxies;
    private final Duration window;
    private final ClientWindows windows;
    private final Set<String> reportedPeers = ConcurrentHashMap.newKeySet();

    public ClientRequestLimiter(Clock clock, List<String> trustedProxies, int requests, Duration window) {
        this(trustedProxies, window, new ClientWindows(clock, requests, window));
    }

    ClientRequestLimiter(List<String> trustedProxies, Duration window, ClientWindows windows) {
        this.trustedProxies = trustedProxies.stream().map(String::strip).filter(cidr -> !cidr.isEmpty())
                .map(IpAddressMatcher::new).toList();
        this.window = window;
        this.windows = windows;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var entry = windows.enter(client(request));
        if (entry.admitted()) admitted(request, response, chain);
        else refuse(response, entry.remaining());
    }

    /** Goes on with a request within the limit. */
    protected void admitted(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        chain.doFilter(request, response);
    }

    /** Answers 429; the wait is the rest of the client's window. */
    protected void refuse(HttpServletResponse response, Duration wait) throws IOException {
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader("Retry-After", String.valueOf(window.toSeconds()));
        response.setContentType(MediaType.TEXT_PLAIN_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("Too many requests");
    }

    /** Reads the socket peer and header from the unwrapped request, because a forwarded-header filter rewrites both. */
    protected final String client(HttpServletRequest request) {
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

    int trackedClients() {
        return windows.trackedClients();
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
}
