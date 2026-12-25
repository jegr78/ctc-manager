package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.ctc.domain.model.LineupWindowKind;
import org.junit.jupiter.api.Test;

class LineupWindowPolicyTest {
    private static final Instant START = Instant.parse("2035-01-10T19:00:00Z");
    private static final Instant DEADLINE = Instant.parse("2035-01-10T18:00:00Z");
    private final LineupWindowPolicy policy = new LineupWindowPolicy(Clock.fixed(DEADLINE, ZoneOffset.UTC));

    @Test
    void givenPublishedSettingsBeforeDeadline_whenAssessing_thenOpenUntilOneHourBeforeStart() {
        // when
        var decision = policy.assessAt(new LineupWindowPolicy.Context(true, true, null, START), DEADLINE.minusNanos(1000));
        // then
        assertThat(decision.editable()).as("one microsecond before the deadline").isTrue();
        assertThat(decision.deadline()).isEqualTo(DEADLINE);
    }

    @Test
    void givenDeadlineReached_whenAssessing_thenRejectTeams() {
        // when
        var decision = policy.assessAt(new LineupWindowPolicy.Context(true, true, LineupWindowKind.OPEN, START), DEADLINE);
        // then
        assertThat(decision.editable()).as("a manual opening never extends the deadline").isFalse();
        assertThat(decision.reason()).isEqualTo("The lineup deadline has passed");
    }

    @Test
    void givenNoStartTime_whenAssessing_thenOpenWithoutDeadline() {
        // when
        var decision = policy.assessAt(new LineupWindowPolicy.Context(true, true, null, null), Instant.parse("2099-01-01T00:00:00Z"));
        // then
        assertThat(decision.editable()).isTrue();
        assertThat(decision.deadline()).isNull();
        assertThat(decision.reason()).isEqualTo("Open, no start time scheduled");
    }

    @Test
    void givenUnpublishedSettings_whenAssessing_thenClosedUntilManagementOpens() {
        // given
        var unpublished = new LineupWindowPolicy.Context(true, false, null, START);
        var opened = new LineupWindowPolicy.Context(true, false, LineupWindowKind.OPEN, START);
        // when / then
        assertThat(policy.assessAt(unpublished, DEADLINE.minusSeconds(60)).reason()).isEqualTo("Opens when the settings for this race are published");
        assertThat(policy.assessAt(opened, DEADLINE.minusSeconds(60)).editable()).as("management opening replaces the publication").isTrue();
    }

    @Test
    void givenManagementClosed_whenAssessing_thenClosedDespitePublication() {
        // when
        var decision = policy.assessAt(new LineupWindowPolicy.Context(true, true, LineupWindowKind.CLOSE, START), DEADLINE.minusSeconds(60));
        // then
        assertThat(decision.editable()).isFalse();
        assertThat(decision.reason()).isEqualTo("Management closed lineups for this race");
    }

    @Test
    void givenInvalidTarget_whenAssessing_thenClosed() {
        // when
        var decision = policy.assessAt(new LineupWindowPolicy.Context(false, true, LineupWindowKind.OPEN, START), DEADLINE.minusSeconds(60));
        // then
        assertThat(decision.editable()).isFalse();
        assertThat(decision.reason()).isEqualTo("The race is not open for lineups");
    }

    @Test
    void givenStartAcrossClockChanges_whenComputingDeadline_thenSubtractOneElapsedHour() {
        // when / then
        assertThat(LineupWindowPolicy.deadline(Instant.parse("2035-03-25T01:30:00Z")))
                .as("one elapsed hour before the start, whatever the local clock does").isEqualTo(Instant.parse("2035-03-25T00:30:00Z"));
        assertThat(LineupWindowPolicy.deadline(Instant.parse("2035-10-28T01:30:00Z"))).isEqualTo(Instant.parse("2035-10-28T00:30:00Z"));
        assertThat(LineupWindowPolicy.deadline(null)).isNull();
    }
}
