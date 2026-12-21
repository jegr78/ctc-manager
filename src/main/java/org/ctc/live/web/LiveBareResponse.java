package org.ctc.live.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

/** Writes a status with its reason phrase as plain text, without an error dispatch to the admin error page. */
final class LiveBareResponse {

    static final String PATH = "/live";

    private LiveBareResponse() {
    }

    static boolean isLive(HttpServletRequest request) {
        return isLive(request.getRequestURI(), request.getContextPath());
    }

    static boolean isLive(String uri, String contextPath) {
        if (uri == null) return false;
        var path = contextPath != null && uri.startsWith(contextPath) ? uri.substring(contextPath.length()) : uri;
        return path.equals(PATH) || path.startsWith(PATH + "/") || path.startsWith(PATH + ";");
    }

    static void write(HttpServletResponse response, int status) throws IOException {
        var reason = HttpStatus.resolve(status);
        response.resetBuffer();
        response.setStatus(status);
        response.setContentType(MediaType.TEXT_PLAIN_VALUE + ";charset=UTF-8");
        var body = (reason == null ? "Error" : reason.getReasonPhrase()).getBytes(StandardCharsets.UTF_8);
        response.setContentLength(body.length);
        response.getOutputStream().write(body);
        response.flushBuffer();
    }
}
