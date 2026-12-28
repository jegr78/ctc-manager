package org.ctc.signup.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.ctc.publicweb.ClientRequestLimiter;

/** Allows each client 120 requests per minute that send no signup, such as reading the state. */
class SignupStateLimiter extends ClientRequestLimiter {

    SignupStateLimiter(Clock clock, List<String> trustedProxies) {
        super(clock, trustedProxies, 120, Duration.ofMinutes(1));
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return "POST".equals(request.getMethod());
    }

    @Override
    protected void refuse(HttpServletResponse response, Duration wait) throws IOException {
        SignupAnswer.tooMany(response, "Too many requests from your connection.", wait);
    }
}
