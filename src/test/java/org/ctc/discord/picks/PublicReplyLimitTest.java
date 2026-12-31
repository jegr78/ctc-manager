package org.ctc.discord.picks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import org.ctc.discord.picks.PublicReplyLimit.Outcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.ParameterizedTest;

class PublicReplyLimitTest {
    private static final Instant NOW = Instant.parse("2026-12-31T12:00:00Z");
    private final Clock clock = mock(Clock.class);
    private final PublicReplyLimit limit = new PublicReplyLimit(clock);

    @BeforeEach
    void setUp() { at(0); }

    @Test
    void givenDeliveredAnswer_whenAskingAgain_thenRefuseUntilTenSecondsHavePassed() {
        // given
        assertThat(limit.start("200")).isNull();
        limit.finish("200", Outcome.DELIVERED);
        // when / then
        assertThat(limit.start("200")).isEqualTo("Try again in 10 seconds.");
        at(8_500);
        assertThat(limit.start("200")).as("rounded up").isEqualTo("Try again in 2 seconds.");
        at(9_999);
        assertThat(limit.start("200")).isEqualTo("Try again in 1 second.");
        at(10_000);
        assertThat(limit.start("200")).isNull();
    }

    @Test
    void givenRequestThatNeverRan_whenAskingAgain_thenAdmitAtOnce() {
        // given
        limit.start("200");
        limit.finish("200", Outcome.NOT_RUN);
        // when / then
        assertThat(limit.start("200")).isNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void givenFailedRequest_whenAskingOrSharingAgain_thenRefuseThatMemberForTwoSeconds(boolean share) {
        // given
        if (share) {
            limit.startShare("200");
            limit.finishShare("200", Outcome.FAILED);
        } else {
            limit.start("200");
            limit.finish("200", Outcome.FAILED);
        }
        // when / then
        assertThat(limit.start("200")).isEqualTo("Try again in 2 seconds.");
        assertThat(limit.startShare("200")).isEqualTo("Try again in 2 seconds.");
        assertThat(limit.start("201")).as("another member").isNull();
        at(1_999);
        assertThat(limit.start("200")).isEqualTo("Try again in 1 second.");
        at(2_000);
        assertThat(limit.start("200")).isNull();
    }

    @Test
    void givenRunningRequest_whenAskingOrSharing_thenRefuseOnlyThatMember() {
        // given
        assertThat(limit.start("200")).isNull();
        // when / then
        assertThat(limit.start("200")).isEqualTo(PublicReplyLimit.RUNNING);
        assertThat(limit.startShare("200")).isEqualTo(PublicReplyLimit.RUNNING);
        assertThat(limit.start("201")).isNull();
    }

    @Test
    void givenDeliveredAnswer_whenSharingAtOnce_thenAdmitItOnceAMinute() {
        // given
        limit.start("200");
        limit.finish("200", Outcome.DELIVERED);
        assertThat(limit.startShare("200")).isNull();
        limit.finishShare("200", Outcome.DELIVERED);
        // when / then
        at(59_999);
        assertThat(limit.startShare("200")).isEqualTo(PublicReplyLimit.SHARED);
        assertThat(limit.start("200")).as("a share never delays the next answer").isNull();
        limit.finish("200", Outcome.NOT_RUN);
        at(60_000);
        assertThat(limit.startShare("200")).isNull();
    }

    @Test
    void givenShareThatNeverRan_whenSharingAgain_thenAdmit() {
        // given
        limit.startShare("200");
        limit.finishShare("200", Outcome.NOT_RUN);
        // when / then
        assertThat(limit.startShare("200")).isNull();
    }

    @Test
    void givenNoUser_whenAsking_thenRefuse() {
        assertThat(limit.start(null)).isEqualTo(PublicReplyLimit.UNKNOWN);
        assertThat(limit.startShare(null)).isEqualTo(PublicReplyLimit.UNKNOWN);
    }

    @Test
    void givenManyMembers_whenTheirLimitsHaveExpired_thenForgetThem() {
        // given
        for (int member = 0; member < 100; member++) {
            limit.start("m" + member);
            limit.finish("m" + member, Outcome.DELIVERED);
            limit.startShare("m" + member);
            limit.finishShare("m" + member, Outcome.DELIVERED);
        }
        assertThat(limit.remembered()).isEqualTo(200);
        // when
        at(60_000);
        limit.start("200");
        // then
        assertThat(limit.remembered()).isZero();
    }

    private void at(long millis) { when(clock.instant()).thenReturn(NOW.plusMillis(millis)); }
}
