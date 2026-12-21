package org.ctc.live.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.ErrorResponse;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

/** Answers every failure under {@code /live/} with a bare status text, so the public path never shows the admin error page. */
@Slf4j
public class LiveErrorResolver implements HandlerExceptionResolver {

    static final String PREFIX = "/live/";

    @Override
    public ModelAndView resolveException(HttpServletRequest request, HttpServletResponse response, Object handler,
                                         Exception e) {
        var path = request.getRequestURI().substring(request.getContextPath().length());
        if (!path.startsWith(PREFIX)) return null;
        var status = e instanceof ErrorResponse known ? known.getStatusCode().value()
                : HttpStatus.INTERNAL_SERVER_ERROR.value();
        if (status >= 500) log.error("Public live request failed", e);
        var reason = HttpStatus.resolve(status);
        try {
            response.resetBuffer();
            response.setStatus(status);
            response.setContentType(MediaType.TEXT_PLAIN_VALUE);
            response.setCharacterEncoding("UTF-8");
            response.getWriter().write(reason == null ? "Error" : reason.getReasonPhrase());
        } catch (IOException | IllegalStateException written) {
            log.warn("Public live error answer could not be written: {}", written.getClass().getSimpleName());
        }
        return new ModelAndView();
    }
}
