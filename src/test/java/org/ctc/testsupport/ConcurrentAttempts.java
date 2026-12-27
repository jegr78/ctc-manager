package org.ctc.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.transaction.support.TransactionTemplate;

/** Runs two writers so that the second starts while the first has not committed. */
public final class ConcurrentAttempts {
    private ConcurrentAttempts() { }

    /** Requires that the second attempt waits for the first, and returns the second one's failure or null. */
    public static Throwable second(TransactionTemplate tx, Callable<?> first, Callable<?> second) throws Exception {
        var saved = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var writer = workers.submit(() -> tx.execute(status -> {
                try {
                    first.call();
                    saved.countDown();
                    return release.await(15, TimeUnit.SECONDS);
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            }));
            try {
                assertThat(saved.await(15, TimeUnit.SECONDS)).as("first attempt finished").isTrue();
                var waiting = workers.submit(second);
                assertThatThrownBy(() -> waiting.get(500, TimeUnit.MILLISECONDS))
                        .as("the second attempt waits for the first").isInstanceOf(TimeoutException.class);
                release.countDown();
                assertThat(writer.get(15, TimeUnit.SECONDS)).isTrue();
                try {
                    waiting.get(15, TimeUnit.SECONDS);
                    return null;
                } catch (ExecutionException failure) {
                    return failure.getCause();
                }
            } finally {
                release.countDown();
            }
        }
    }
}
