package org.ctc.signup.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import tools.jackson.databind.json.JsonMapper;

/** The JSON body of every refused signup request; the field is the one the applicant has to correct, if any. */
@JsonInclude(JsonInclude.Include.NON_NULL)
record SignupAnswer(String field, String message) {

    private static final JsonMapper JSON = JsonMapper.shared();

    static void write(HttpServletResponse response, int status, String message) throws IOException {
        write(response, status, new SignupAnswer(null, message));
    }

    /** Answers 429 and says in how many minutes the next try makes sense. */
    static void tooMany(HttpServletResponse response, String reason, Duration wait) throws IOException {
        long seconds = Math.max(1, wait.plusMillis(999).toSeconds());
        long minutes = (seconds + 59) / 60;
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(seconds));
        write(response, HttpStatus.TOO_MANY_REQUESTS.value(),
                reason + " Please try again in " + minutes + (minutes == 1 ? " minute." : " minutes."));
    }

    /** Written directly, because {@code sendError} would dispatch to the admin error page. */
    static void write(HttpServletResponse response, int status, SignupAnswer answer) throws IOException {
        byte[] body = JSON.writeValueAsBytes(answer);
        response.resetBuffer();
        response.setStatus(status);
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setContentLength(body.length);
        response.getOutputStream().write(body);
        response.flushBuffer();
    }
}
