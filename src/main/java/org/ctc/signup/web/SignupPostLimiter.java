package org.ctc.signup.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.ctc.publicweb.ClientRequestLimiter;
import org.ctc.publicweb.ClientWindows;

/**
 * Allows each client 30 posts per hour, of which 5 may be accepted. A post takes one of the 5 places before it goes on,
 * so parallel ones cannot pass the limit, and gives it back when it is refused.
 */
class SignupPostLimiter extends ClientRequestLimiter {

    private static final Duration HOUR = Duration.ofHours(1);
    private static final String ACCEPTED = SignupPostLimiter.class.getName() + ".accepted";

    private final ClientWindows accepted;

    SignupPostLimiter(Clock clock, List<String> trustedProxies) {
        super(clock, trustedProxies, 30, HOUR);
        this.accepted = new ClientWindows(clock, 5, HOUR);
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
            SignupAnswer.tooMany(response, "Too many signups were sent from your connection.", place.remaining());
            return;
        }
        try {
            chain.doFilter(request, response);
        } finally {
            if (request.getAttribute(ACCEPTED) == null) accepted.giveBack(client, place);
        }
    }

    @Override
    protected void refuse(HttpServletResponse response, Duration wait) throws IOException {
        SignupAnswer.tooMany(response, "Too many attempts from your connection.", wait);
    }
}
