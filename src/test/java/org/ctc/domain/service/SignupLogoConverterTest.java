package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.ConversionUnavailableException;
import org.ctc.domain.exception.SignupRejectedException;
import org.ctc.domain.exception.SignupRejectedException.Reason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class SignupLogoConverterTest {

    private static final int MEGABYTE = 1024 * 1024;
    private static final byte[] LOGO = {1};
    private static final byte[] PNG = {2};

    private final PngConverter png = mock(PngConverter.class);
    private final SignupLogoConverter logos = new SignupLogoConverter(png, Duration.ofMillis(200));

    @Test
    void givenLogo_whenConverted_thenItMayHave4096PixelsPerSideAndKeeps1024() {
        // given
        when(png.reencode(LOGO, 4096, 1024)).thenReturn(PNG);

        // when / then
        assertThat(logos.convert(LOGO)).isEqualTo(PNG);
    }

    @Test
    void givenLogoAboveTwoMegabytes_whenConverted_thenRefusedWithoutDecoding() {
        // when / then
        refused(new byte[2 * MEGABYTE + 1], Reason.INVALID, "logo", "The logo is larger than 2 MB.");
        verifyNoInteractions(png);
    }

    @Test
    void givenLogoThatGrowsAboveTenMegabytes_whenConverted_thenRefused() {
        // given
        byte[] logo = new byte[2 * MEGABYTE];
        when(png.reencode(logo, 4096, 1024)).thenReturn(new byte[10 * MEGABYTE + 1]);

        // when / then
        refused(logo, Reason.INVALID, "logo", "The logo is larger than 10 MB after its conversion to PNG. Upload a smaller image.");
    }

    static Stream<RuntimeException> failures() {
        return Stream.of(new BusinessRuleException("damaged"), new ConversionUnavailableException("no browser"), new IllegalStateException("bug"));
    }

    @ParameterizedTest
    @MethodSource("failures")
    void givenFailedConversion_whenTheNextLogoComes_thenItIsConverted(RuntimeException failure) {
        // given
        when(png.reencode(any(), anyInt(), anyInt())).thenThrow(failure).thenReturn(PNG);
        assertThatThrownBy(() -> logos.convert(LOGO)).isInstanceOf(RuntimeException.class);

        // when / then
        assertThat(logos.convert(LOGO)).isEqualTo(PNG);
    }

    @Test
    void givenRefusedImage_whenConverted_thenTheLogoIsNamed() {
        // given
        when(png.reencode(any(), anyInt(), anyInt())).thenThrow(new BusinessRuleException("The image is damaged"));

        // when / then
        refused(LOGO, Reason.INVALID, "logo", "The image is damaged");
    }

    @Test
    void givenBrowserThatCannotStart_whenConverted_thenTheSenderIsAskedToTryLater() {
        // given
        when(png.reencode(any(), anyInt(), anyInt())).thenThrow(new ConversionUnavailableException("The WEBP image could not be converted"));

        // when / then
        busy();
    }

    @Test
    void givenConversionInProgress_whenAnotherLogoComes_thenItIsBusyAndNotConverted() throws Exception {
        // given
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(png.reencode(any(), anyInt(), anyInt())).thenAnswer(call -> {
            started.countDown();
            assertThat(release.await(15, TimeUnit.SECONDS)).isTrue();
            return PNG;
        });
        try (var worker = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                var first = worker.submit(() -> logos.convert(LOGO));
                assertThat(started.await(15, TimeUnit.SECONDS)).isTrue();

                // when / then
                busy();
                release.countDown();
                assertThat(first.get(15, TimeUnit.SECONDS)).isEqualTo(PNG);
                verify(png).reencode(LOGO, 4096, 1024);
            } finally {
                release.countDown();
            }
        }
        assertThat(logos.convert(LOGO)).as("the turn is free again").isEqualTo(PNG);
    }

    @Test
    void givenInterruptedSender_whenConverted_thenItIsBusyAndTheInterruptStays() {
        // given
        Thread.currentThread().interrupt();

        // when
        try {
            busy();
        } finally {
            // then
            assertThat(Thread.interrupted()).isTrue();
        }
        verifyNoInteractions(png);
    }

    private void busy() {
        refused(LOGO, Reason.BUSY, null, "The logo cannot be processed at the moment. Please try again later.");
    }

    private void refused(byte[] logo, Reason reason, String field, String message) {
        assertThatThrownBy(() -> logos.convert(logo)).isInstanceOfSatisfying(SignupRejectedException.class, rejected -> {
            assertThat(rejected.getReason()).isEqualTo(reason);
            assertThat(rejected.getField()).isEqualTo(field);
            assertThat(rejected).hasMessage(message);
        });
    }
}
