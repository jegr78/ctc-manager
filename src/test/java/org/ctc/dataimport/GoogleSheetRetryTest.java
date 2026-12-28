package org.ctc.dataimport;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.ctc.dataimport.exception.DisabledGoogleApiException;
import org.ctc.dataimport.exception.GoogleApiException;
import org.ctc.dataimport.exception.PermissionGoogleApiException;
import org.ctc.dataimport.exception.TransientGoogleApiException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class GoogleSheetRetryTest {

    private final GoogleSheetRetry retry = new GoogleSheetRetry(List.of(Duration.ZERO, Duration.ZERO));
    private final AtomicInteger attempts = new AtomicInteger();

    private String failing(GoogleApiException failure, int failures) throws GoogleApiException {
        if (attempts.incrementAndGet() <= failures) throw failure;
        return "read";
    }

    @Test
    void givenConnectionProblemThatPasses_whenReading_thenTheSheetIsRead() throws Exception {
        // when
        var read = retry.read(() -> failing(new TransientGoogleApiException("down", null), 2));

        // then
        assertThat(read).isEqualTo("read");
        assertThat(attempts).hasValue(3);
    }

    @Test
    void givenConnectionProblemThatStays_whenReadingTwoSheets_thenTheSecondGetsOneAttempt() {
        // given
        var failure = new TransientGoogleApiException("down", null);

        // when / then
        assertThatThrownBy(() -> retry.read(() -> failing(failure, 9))).isSameAs(failure);
        assertThat(attempts).as("attempts for the first sheet").hasValue(3);
        assertThatThrownBy(() -> retry.read(() -> failing(failure, 9))).isSameAs(failure);
        assertThat(attempts).as("attempts for both sheets").hasValue(4);
    }

    @Test
    void givenRefusedOrDisabledAccess_whenReading_thenThereIsNoSecondAttempt() {
        // when / then
        for (var refusal : List.of(mock(PermissionGoogleApiException.class), mock(DisabledGoogleApiException.class))) {
            attempts.set(0);
            assertThatThrownBy(() -> retry.read(() -> failing(refusal, 9))).isSameAs(refusal);
            assertThat(attempts).hasValue(1);
        }
    }

    @Test
    void givenInterruptedThread_whenAReadFails_thenItEndsWithTheFailureAndKeepsTheInterrupt() {
        // given
        var failure = new TransientGoogleApiException("down", null);
        Thread.currentThread().interrupt();

        // when / then
        assertThatThrownBy(() -> new GoogleSheetRetry(List.of(Duration.ofSeconds(30))).read(() -> failing(failure, 9))).isSameAs(failure);
        assertThat(Thread.interrupted()).isTrue();
        assertThat(attempts).hasValue(1);
    }
}
