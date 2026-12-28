package org.ctc.live.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.extern.slf4j.Slf4j;
import org.ctc.publicweb.BareResponse;
import org.ctc.publicweb.PublicArea;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponse;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

/** Answers every failure on the public live path with a bare status text, so it never shows the admin error page. */
@Slf4j
public class LiveErrorResolver implements HandlerExceptionResolver {

    @Override
    public ModelAndView resolveException(HttpServletRequest request, HttpServletResponse response, Object handler,
                                         Exception e) {
        if (!PublicArea.LIVE.covers(request)) return null;
        var status = e instanceof ErrorResponse known ? known.getStatusCode().value()
                : HttpStatus.INTERNAL_SERVER_ERROR.value();
        if (status >= 500) log.error("Public live request failed", e);
        try {
            BareResponse.write(response, status);
        } catch (IOException | IllegalStateException written) {
            log.warn("Public live error answer could not be written: {}", written.getClass().getSimpleName());
        }
        return new ModelAndView();
    }
}
