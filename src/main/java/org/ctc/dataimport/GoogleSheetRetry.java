package org.ctc.dataimport;

import java.time.Duration;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.ctc.dataimport.exception.GoogleApiException;
import org.ctc.dataimport.exception.TransientGoogleApiException;

/**
 * Repeats reads of one import after a connection problem. It waits between the attempts, so never use it inside a transaction.
 * Once a sheet failed on every attempt, the others get one attempt each, because Google is likely unreachable.
 */
@Slf4j
class GoogleSheetRetry {

    private final List<Duration> pauses;
    private boolean unreachable;

    @FunctionalInterface
    interface Read<T> {
        T run() throws GoogleApiException;
    }

    GoogleSheetRetry() {
        this(List.of(Duration.ofMillis(500), Duration.ofSeconds(1), Duration.ofSeconds(2)));
    }

    GoogleSheetRetry(List<Duration> pauses) {
        this.pauses = pauses;
    }

    <T> T read(Read<T> read) throws GoogleApiException {
        for (int attempt = 0; ; attempt++) {
            try {
                return read.run();
            } catch (TransientGoogleApiException failure) {
                if (unreachable || attempt == pauses.size() || !pause(pauses.get(attempt))) {
                    unreachable = true;
                    throw failure;
                }
                log.info("Google Sheets read failed on attempt {}, trying again", attempt + 1);
            }
        }
    }

    private static boolean pause(Duration pause) {
        try {
            Thread.sleep(pause);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
