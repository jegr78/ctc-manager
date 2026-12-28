package org.ctc.dataimport;

import com.google.api.client.http.HttpHeaders;
import com.google.api.client.http.HttpResponseException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.ctc.dataimport.exception.DisabledGoogleApiException;
import org.ctc.dataimport.exception.GoogleApiException;
import org.ctc.dataimport.exception.PermissionGoogleApiException;
import org.ctc.dataimport.exception.TransientGoogleApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class GoogleSheetRetryTest {

    private static final TransientGoogleApiException OFFLINE = new TransientGoogleApiException("down", new java.net.ConnectException("refused"));

    private long now;
    private final GoogleSheetRetry retry = new GoogleSheetRetry(List.of(Duration.ZERO, Duration.ZERO), () -> now);
    private final AtomicInteger attempts = new AtomicInteger();

    private String failing(GoogleApiException failure, int failures) throws GoogleApiException {
        if (attempts.incrementAndGet() <= failures) throw failure;
        return "read";
    }

    @Test
    void givenConnectionProblemThatPasses_whenReading_thenTheSheetIsRead() throws Exception {
        // when
        var read = retry.read(() -> failing(OFFLINE, 2));

        // then
        assertThat(read).isEqualTo("read");
        assertThat(attempts).hasValue(3);
    }

    @Test
    void givenConnectionProblemThatStays_whenReadingTwoSheets_thenTheSecondGetsOneAttempt() {
        // given
        var failure = OFFLINE;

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
        var failure = OFFLINE;
        Thread.currentThread().interrupt();

        // when / then
        assertThatThrownBy(() -> new GoogleSheetRetry(List.of(Duration.ofSeconds(20)), () -> 0).read(() -> failing(failure, 9))).isSameAs(failure);
        assertThat(Thread.interrupted()).isTrue();
        assertThat(attempts).hasValue(1);
    }

    @Test
    void givenUnreachableGoogle_whenALaterSheetIsRead_thenRetriesAreBackForTheNextOne() throws Exception {
        // given
        assertThatThrownBy(() -> retry.read(() -> failing(OFFLINE, 9))).isSameAs(OFFLINE);
        assertThat(retry.read(() -> "read")).isEqualTo("read");
        attempts.set(0);

        // when / then
        assertThat(retry.read(() -> failing(OFFLINE, 2))).isEqualTo("read");
    }

    @ParameterizedTest
    @CsvSource({"400, 1", "409, 1", "408, 3", "429, 3", "500, 3", "503, 3"})
    void givenHttpError_whenReading_thenOnlyAPassingOneIsRepeatedAndTheNextSheetKeepsItsAttempts(int status, int expected) throws Exception {
        // given
        var failure = new TransientGoogleApiException("refused", new HttpResponseException.Builder(status, "", new HttpHeaders()).build());

        // when / then
        assertThatThrownBy(() -> retry.read(() -> failing(failure, 9))).isSameAs(failure);
        assertThat(attempts).hasValue(expected);
        attempts.set(0);
        assertThat(retry.read(() -> failing(OFFLINE, 2))).as("next sheet").isEqualTo("read");
    }

    @Test
    void givenUnreadableCredentials_whenReading_thenThereIsNoSecondAttempt() {
        // given
        var failure = new TransientGoogleApiException("credentials", new java.io.FileNotFoundException("missing"));

        // when / then
        assertThatThrownBy(() -> retry.read(() -> failing(failure, 9))).isSameAs(failure);
        assertThat(attempts).hasValue(1);
    }

    @Test
    void givenNetworkFailureAndThirtySecondsOver_whenReadingTheNextSheet_thenItIsReportedUnread() throws Exception {
        // given
        assertThatThrownBy(() -> retry.read(() -> failing(OFFLINE, 9))).isSameAs(OFFLINE);
        now = Duration.ofSeconds(30).toNanos();
        attempts.set(0);

        // when / then
        assertThatThrownBy(() -> retry.read(() -> failing(OFFLINE, 9))).isSameAs(OFFLINE);
        assertThat(attempts).as("reads after the budget").hasValue(0);
    }

    @Test
    void givenGoogleAnswersAndThirtySecondsOver_whenReadingTheNextSheet_thenItIsStillRead() throws Exception {
        // given
        assertThat(retry.read(() -> "read")).isEqualTo("read");
        now = Duration.ofSeconds(30).toNanos();

        // when / then
        assertThat(retry.read(() -> "read")).isEqualTo("read");
    }

    @Test
    void givenThirtySecondsAreOver_whenAReadFails_thenNoRetryStarts() {
        // given
        now = Duration.ofSeconds(30).toNanos();

        // when / then
        assertThatThrownBy(() -> retry.read(() -> failing(OFFLINE, 9))).isSameAs(OFFLINE);
        assertThat(attempts).hasValue(1);
    }
}
