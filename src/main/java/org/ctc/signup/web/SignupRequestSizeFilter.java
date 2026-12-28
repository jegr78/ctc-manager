package org.ctc.signup.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

/** Refuses a signup of unknown or excessive length by its headers, before anything reads the body. */
class SignupRequestSizeFilter extends OncePerRequestFilter {

    static final long MAX_BYTES = 3L * 1024 * 1024;
    static final String TOO_LARGE = "The signup is larger than 3 MB.";

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long length = request.getContentLengthLong();
        if (length < 0) {
            SignupAnswer.write(response, HttpStatus.LENGTH_REQUIRED.value(), "The length of the signup is missing.");
        } else if (length > MAX_BYTES) {
            SignupAnswer.write(response, HttpStatus.CONTENT_TOO_LARGE.value(), TOO_LARGE);
        } else {
            chain.doFilter(request, response);
        }
    }
}
