package org.ctc.signup.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import org.ctc.publicweb.ClientRequestLimiter;
import org.ctc.publicweb.ClientWindows;

/**
 * Allows each client a number of accepted signups per hour and six times as many posts. A post takes one of the places before it goes on,
 * so parallel ones cannot pass the limit, and gives it back when it is refused. While a post is under way, further ones
 * are asked to come back soon instead of in the next hour.
 */
class SignupPostLimiter extends ClientRequestLimiter {

    private static final Duration HOUR = Duration.ofHours(1);
    private static final String ACCEPTED = SignupPostLimiter.class.getName() + ".accepted";

    /** A post is decided within 10 seconds of waiting for the converter, 16 of converting and at most 3 of closing a dead browser. */
    private static final Duration DECISION = Duration.ofSeconds(30);

    private final ClientWindows accepted;
    private final ConcurrentHashMap<String, Integer> underWay = new ConcurrentHashMap<>();

    SignupPostLimiter(Clock clock, List<String> trustedProxies, int maxPerHour) {
        super(clock, trustedProxies, 6 * maxPerHour, HOUR);
        this.accepted = new ClientWindows(clock, maxPerHour, HOUR);
    }

    /** Lets the request keep its place, whatever happens to the answer. */
    static void accept(HttpServletRequest request) {
        request.setAttribute(ACCEPTED, true);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod());
    }

    @Override
    protected void admitted(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        String client = client(request);
        var place = accepted.enter(client);
        if (!place.admitted()) {
            boolean decidedSoon = underWay.containsKey(client) && DECISION.compareTo(place.remaining()) < 0;
            SignupAnswer.tooMany(response, "Too many signups were sent from your connection.", decidedSoon ? DECISION : place.remaining());
            return;
        }
        underWay.merge(client, 1, Integer::sum);
        try {
            chain.doFilter(request, response);
        } finally {
            underWay.computeIfPresent(client, (key, posts) -> posts == 1 ? null : posts - 1);
            if (request.getAttribute(ACCEPTED) == null) accepted.giveBack(client, place);
        }
    }

    @Override
    protected void refuse(HttpServletResponse response, Duration wait) throws IOException {
        SignupAnswer.tooMany(response, "Too many attempts from your connection.", wait);
    }
}
