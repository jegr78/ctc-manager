package org.ctc.dataimport;

import com.google.api.client.http.HttpResponseException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.List;
import java.util.function.LongSupplier;
import java.util.stream.Stream;
import javax.net.ssl.SSLException;
import lombok.extern.slf4j.Slf4j;
import org.ctc.dataimport.exception.GoogleApiException;
import org.ctc.dataimport.exception.TransientGoogleApiException;

/**
 * Repeats reads of one import after a failure that can pass. It waits between the attempts, so never use it inside a transaction.
 * No second attempt starts later than 30 seconds after the import began. While Google cannot be reached, every further sheet gets one
 * attempt, and none after these 30 seconds.
 */
@Slf4j
class GoogleSheetRetry {

    private static final Duration BUDGET = Duration.ofSeconds(30);

    private final List<Duration> pauses;
    private final LongSupplier nanoTime;
    private final long start;
    /** The failure of the last sheet when the network failed, else null. */
    private TransientGoogleApiException unreachable;

    @FunctionalInterface
    interface Read<T> {
        T run() throws GoogleApiException;
    }

    GoogleSheetRetry() {
        this(List.of(Duration.ofMillis(500), Duration.ofSeconds(1), Duration.ofSeconds(2)), System::nanoTime);
    }

    GoogleSheetRetry(List<Duration> pauses, LongSupplier nanoTime) {
        this.pauses = pauses;
        this.nanoTime = nanoTime;
        this.start = nanoTime.getAsLong();
    }

    <T> T read(Read<T> read) throws GoogleApiException {
        if (unreachable != null && !fitsBudget(Duration.ZERO)) throw unreachable;
        for (int attempt = 0; ; attempt++) {
            try {
                T result = read.run();
                unreachable = null;
                return result;
            } catch (TransientGoogleApiException failure) {
                boolean network = isNetworkFailure(failure);
                boolean repeat = unreachable == null && (network || isPassingStatus(failure)) && attempt < pauses.size()
                        && fitsBudget(pauses.get(attempt)) && pause(pauses.get(attempt));
                if (!repeat) {
                    unreachable = network ? failure : null;
                    throw failure;
                }
                log.info("Google Sheets read failed on attempt {}, trying again", attempt + 1);
            }
        }
    }

    private boolean fitsBudget(Duration pause) {
        return nanoTime.getAsLong() - start + pause.toNanos() < BUDGET.toNanos();
    }

    private static boolean isPassingStatus(Throwable failure) {
        return causes(failure).filter(HttpResponseException.class::isInstance).map(cause -> ((HttpResponseException) cause).getStatusCode())
                .anyMatch(status -> status == 408 || status == 429 || status >= 500);
    }

    private static boolean isNetworkFailure(Throwable failure) {
        return causes(failure).anyMatch(cause -> cause instanceof SocketException || cause instanceof SocketTimeoutException
                || cause instanceof UnknownHostException || cause instanceof SSLException);
    }

    private static Stream<Throwable> causes(Throwable failure) {
        return Stream.iterate(failure, cause -> cause != null, Throwable::getCause).limit(10);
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
