package org.ctc.racecast.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.extern.slf4j.Slf4j;
import org.ctc.racecast.InvalidRacecastRequestException;
import org.ctc.racecast.UnknownReferenceException;
import org.ctc.racecast.api.ApiError;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Answers every failure under {@code /racecast/} with the contract's versioned JSON, including the
 * ones no controller handles (unknown path, wrong method, wrong content type). Other paths pass on.
 */
@Slf4j
public class RacecastErrorResolver implements HandlerExceptionResolver {

    static final String PREFIX = "/racecast/";

    private final ObjectMapper json;

    public RacecastErrorResolver(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public ModelAndView resolveException(HttpServletRequest request, HttpServletResponse response, Object handler,
                                         Exception e) {
        var path = request.getRequestURI().substring(request.getContextPath().length());
        if (!path.startsWith(PREFIX)) return null;
        var answer = answer(e);
        if (answer.status().is5xxServerError()) log.error("racecast request failed", e);
        try {
            response.setStatus(answer.status().value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding("UTF-8");
            json.writeValue(response.getOutputStream(), ApiError.of(answer.error()));
        } catch (IOException written) {
            log.warn("racecast error answer could not be written: {}", written.getClass().getSimpleName());
        }
        return new ModelAndView();
    }

    private record Answer(HttpStatus status, String error) { }

    private static Answer answer(Exception e) {
        return switch (e) {
            case UnknownReferenceException unknown -> new Answer(HttpStatus.NOT_FOUND, unknown.getMessage());
            case InvalidRacecastRequestException invalid -> new Answer(HttpStatus.BAD_REQUEST, invalid.getMessage());
            case HttpMessageNotReadableException unreadable ->
                    new Answer(HttpStatus.BAD_REQUEST, "the body does not match the contract");
            case MissingServletRequestParameterException missing ->
                    new Answer(HttpStatus.BAD_REQUEST, missing.getParameterName() + " is required");
            case HttpRequestMethodNotSupportedException method -> new Answer(HttpStatus.METHOD_NOT_ALLOWED, "method not allowed");
            case HttpMediaTypeNotSupportedException type ->
                    new Answer(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "unsupported content type");
            case NoResourceFoundException missing -> new Answer(HttpStatus.NOT_FOUND, "unknown path");
            default -> new Answer(HttpStatus.INTERNAL_SERVER_ERROR, "internal error");
        };
    }
}
