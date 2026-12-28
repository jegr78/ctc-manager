package org.ctc.signup.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.SignupRejectedException;
import org.ctc.publicweb.PublicArea;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

/**
 * Answers every failure of a signup request with JSON, so it never shows the admin error page. Messages of unexpected
 * exceptions reach neither the applicant nor the log, because they can quote the name of a person.
 */
@Slf4j
public class SignupErrorResolver implements HandlerExceptionResolver {

    private static final String UNREADABLE = "The signup could not be read.";
    private static final String FAILED = "The signup could not be processed. Please try again later.";

    private record Refusal(HttpStatus status, SignupAnswer answer) {
        Refusal(HttpStatus status, String message) {
            this(status, new SignupAnswer(null, message));
        }
    }

    @Override
    public ModelAndView resolveException(HttpServletRequest request, HttpServletResponse response, Object handler, Exception e) {
        if (!PublicArea.SIGNUP.covers(request)) return null;
        var refusal = refusal(e);
        if (refusal.status() == HttpStatus.INTERNAL_SERVER_ERROR) log.error("A signup request failed", withoutMessages(e));
        try {
            SignupAnswer.write(response, refusal.status().value(), refusal.answer());
        } catch (IOException | IllegalStateException written) {
            log.warn("The answer to a signup request could not be written: {}", written.getClass().getSimpleName());
        }
        return new ModelAndView();
    }

    private static Refusal refusal(Exception e) {
        return switch (e) {
            case SignupRejectedException rejected ->
                    new Refusal(status(rejected.getReason()), new SignupAnswer(rejected.getField(), rejected.getMessage()));
            case HttpMessageNotReadableException unreadable -> new Refusal(HttpStatus.BAD_REQUEST, UNREADABLE);
            case MissingServletRequestPartException missing -> new Refusal(HttpStatus.BAD_REQUEST, UNREADABLE);
            case MaxUploadSizeExceededException tooLarge -> new Refusal(HttpStatus.CONTENT_TOO_LARGE, SignupRequestSizeFilter.TOO_LARGE);
            case MultipartException damaged -> new Refusal(HttpStatus.BAD_REQUEST, UNREADABLE);
            case ErrorResponse known when known.getStatusCode().is4xxClientError() -> other(known);
            default -> new Refusal(HttpStatus.INTERNAL_SERVER_ERROR, FAILED);
        };
    }

    private static Refusal other(ErrorResponse known) {
        var status = HttpStatus.resolve(known.getStatusCode().value());
        return status == null ? new Refusal(HttpStatus.BAD_REQUEST, UNREADABLE) : new Refusal(status, status.getReasonPhrase());
    }

    /** The page takes a 409 without a field as closed signups, so a full season answers like a busy server. */
    static HttpStatus status(SignupRejectedException.Reason reason) {
        return switch (reason) {
            case INVALID -> HttpStatus.BAD_REQUEST;
            case CLOSED, DUPLICATE, OVERLOOKED_MATCH -> HttpStatus.CONFLICT;
            case FULL, BUSY -> HttpStatus.SERVICE_UNAVAILABLE;
        };
    }

    /** The types of the failure and its causes with the stack of the innermost one. */
    private static Throwable withoutMessages(Exception failure) {
        String types = Stream.iterate((Throwable) failure, cause -> cause != null, Throwable::getCause).limit(10)
                .map(cause -> cause.getClass().getName()).collect(Collectors.joining(", caused by "));
        var anonymous = new IllegalStateException(types);
        anonymous.setStackTrace(NestedExceptionUtils.getMostSpecificCause(failure).getStackTrace());
        return anonymous;
    }
}
