package org.ctc.discord.picks;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Keeps one member from flooding the public commands: one request at a time, one answer every ten seconds and one
 * visible share a minute. Only what was delivered counts, so a typo can be corrected at once.
 */
@Component
@RequiredArgsConstructor
class PublicReplyLimit {
    static final String RUNNING = "Your last request is still running.";
    static final String SHARED = "You shared an answer a moment ago. Try again in a minute.";
    static final String UNKNOWN = "This request could not be completed. Try again.";
    private static final Duration ANSWER_INTERVAL = Duration.ofSeconds(10);
    private static final Duration SHARE_INTERVAL = Duration.ofSeconds(60);
    private final Clock clock;
    private final Set<String> running = new HashSet<>();
    private final Map<String, Instant> answers = new HashMap<>();
    private final Map<String, Instant> shares = new HashMap<>();

    /** Null admits the request, which {@link #finish} must end; otherwise the text that refuses it. */
    synchronized String start(String userId) {
        forgetExpired();
        var last = answers.get(userId);
        if (last != null) {
            long seconds = Math.ceilDiv(Duration.between(clock.instant(), last.plus(ANSWER_INTERVAL)).toMillis(), 1000L);
            return "Try again in " + seconds + (seconds == 1 ? " second." : " seconds.");
        }
        return admit(userId);
    }

    /** Like {@link #start} for a visible share, ended by {@link #finishShare}. */
    synchronized String startShare(String userId) {
        forgetExpired();
        return shares.containsKey(userId) ? SHARED : admit(userId);
    }

    synchronized void finish(String userId, boolean delivered) { end(userId, delivered, answers); }

    synchronized void finishShare(String userId, boolean delivered) { end(userId, delivered, shares); }

    synchronized int remembered() { return answers.size() + shares.size(); }

    private String admit(String userId) {
        if (userId == null) return UNKNOWN;
        return running.add(userId) ? null : RUNNING;
    }

    private void end(String userId, boolean delivered, Map<String, Instant> log) {
        running.remove(userId);
        if (delivered) log.put(userId, clock.instant());
    }

    private void forgetExpired() {
        var now = clock.instant();
        answers.values().removeIf(last -> !now.isBefore(last.plus(ANSWER_INTERVAL)));
        shares.values().removeIf(last -> !now.isBefore(last.plus(SHARE_INTERVAL)));
    }
}
