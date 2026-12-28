package org.ctc.signup.web;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.NestedExceptionUtils;

/** Logs every kind of failure at most once in ten minutes, because strangers can repeat one as often as they like. */
@Slf4j
@RequiredArgsConstructor
class SignupFailureLog {

    private static final Duration INTERVAL = Duration.ofMinutes(10);
    private static final int MAX_KINDS = 100;

    private final Clock clock;
    private final Map<String, Reported> kinds = new HashMap<>();

    private record Reported(Instant at, int omitted) { }

    synchronized void report(Exception failure) {
        String kind = types(failure);
        var now = clock.instant();
        var last = kinds.get(kind);
        if (last != null && now.isBefore(last.at().plus(INTERVAL))) {
            kinds.put(kind, new Reported(last.at(), last.omitted() + 1));
            return;
        }
        if (kinds.size() >= MAX_KINDS) kinds.clear();
        kinds.put(kind, new Reported(now, 0));
        log.error("A signup request failed; {} failures of this kind were left out before", last == null ? 0 : last.omitted(),
                withoutMessages(kind, failure));
    }

    private static String types(Exception failure) {
        return Stream.iterate((Throwable) failure, cause -> cause != null, Throwable::getCause).limit(10)
                .map(cause -> cause.getClass().getName()).collect(Collectors.joining(", caused by "));
    }

    /** The types of the failure and its causes with the stack of the innermost one; a message can quote a person. */
    private static Throwable withoutMessages(String kind, Exception failure) {
        var anonymous = new IllegalStateException(kind);
        anonymous.setStackTrace(NestedExceptionUtils.getMostSpecificCause(failure).getStackTrace());
        return anonymous;
    }
}
