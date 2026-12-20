package org.ctc.sitegen.calendar;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class CalendarWindowTest {

    @Test
    void givenMidMonth_whenAround_thenWindowStartsAtPreviousMonthAndEndsTwelveMonthsLater() {
        // when
        CalendarWindow window = CalendarWindow.around(Instant.parse("2026-12-20T10:00:00Z"));

        // then
        assertThat(window.from()).as("first day of previous month").isEqualTo(Instant.parse("2026-11-01T00:00:00Z"));
        assertThat(window.to()).as("twelve months after now").isEqualTo(Instant.parse("2027-12-20T10:00:00Z"));
    }

    @Test
    void givenJanuary_whenAround_thenWindowStartsInPreviousYear() {
        // when
        CalendarWindow window = CalendarWindow.around(Instant.parse("2027-01-05T00:00:00Z"));

        // then
        assertThat(window.from()).isEqualTo(Instant.parse("2026-12-01T00:00:00Z"));
    }
}
