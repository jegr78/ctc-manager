package org.ctc.publicweb;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

/** Writes a status with its reason phrase as plain text, without an error dispatch to the admin error page. */
public final class BareResponse {

    private BareResponse() {
    }

    public static void write(HttpServletResponse response, int status) throws IOException {
        var reason = HttpStatus.resolve(status);
        response.resetBuffer();
        response.setStatus(status);
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Cache-Control", "no-store");
        response.setContentType(MediaType.TEXT_PLAIN_VALUE + ";charset=UTF-8");
        var body = (reason == null ? "Error" : reason.getReasonPhrase()).getBytes(StandardCharsets.UTF_8);
        response.setContentLength(body.length);
        response.getOutputStream().write(body);
        response.flushBuffer();
    }
}
