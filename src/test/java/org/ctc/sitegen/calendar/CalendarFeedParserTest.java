package org.ctc.sitegen.calendar;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

@ExtendWith(OutputCaptureExtension.class)
class CalendarFeedParserTest {

    private static final Instant FROM = Instant.parse("2026-09-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2027-09-01T00:00:00Z");

    private final CalendarFeedParser parser = new CalendarFeedParser(Duration.ofMinutes(90));

    @Test
    void givenDuration_whenParsing_thenEndUsesDurationOverDefault() throws Exception {
        // when / then
        CalendarOccurrence race = parse("duration.ics").getFirst();

        assertThat(race.start()).isEqualTo(Instant.parse("2026-12-03T19:00:00Z"));
        assertThat(race.end()).as("DURATION wins over the 90-minute default").isEqualTo(Instant.parse("2026-12-03T21:00:00Z"));
    }

    @Test
    void givenUtcEvent_whenParsing_thenStartAndEndAreKept() throws Exception {
        // when / then
        List<CalendarOccurrence> occurrences = parse("utc.ics");

        assertThat(occurrences).hasSize(1);
        CalendarOccurrence race = occurrences.getFirst();
        assertThat(race.start()).isEqualTo(Instant.parse("2026-11-05T19:00:00Z"));
        assertThat(race.end()).isEqualTo(Instant.parse("2026-11-05T20:30:00Z"));
        assertThat(race.allDay()).isFalse();
        assertThat(race.startDate()).isNull();
        assertThat(race.endDate()).isNull();
        assertThat(race.title()).isEqualTo("GT7 Cup Round 1");
        assertThat(race.location()).isEqualTo("Spa-Francorchamps");
        assertThat(race.description()).isEqualTo("Practice from 19:00, race at 19:30.");
    }

    @Test
    void givenTzidEvents_whenParsing_thenInstantsFollowDstChange() throws Exception {
        // when / then
        List<CalendarOccurrence> occurrences = parse("tzid.ics");

        assertThat(occurrences).extracting(CalendarOccurrence::title, CalendarOccurrence::start).containsExactly(
                tuple("Berlin Monday Race", Instant.parse("2026-10-19T19:00:00Z")),
                tuple("London Tuesday Race", Instant.parse("2026-10-20T19:00:00Z")),
                tuple("Berlin Monday Race", Instant.parse("2026-10-26T20:00:00Z")),
                tuple("London Tuesday Race", Instant.parse("2026-10-27T20:00:00Z")));
        assertThat(occurrences.get(2).end()).isEqualTo(Instant.parse("2026-10-26T21:30:00Z"));
    }

    @Test
    void givenFloatingTime_whenParsing_thenCalendarTimezoneApplies() throws Exception {
        // when / then
        CalendarOccurrence race = parse("floating.ics").getFirst();

        assertThat(race.start()).isEqualTo(Instant.parse("2026-11-10T19:00:00Z"));
        assertThat(race.end()).isEqualTo(Instant.parse("2026-11-10T20:30:00Z"));
    }

    @Test
    void givenAllDayEvents_whenParsing_thenDatesStayUnconverted() throws Exception {
        // when / then
        List<CalendarOccurrence> occurrences = parse("all-day.ics");

        CalendarOccurrence christmas = occurrences.getFirst();
        assertThat(christmas.allDay()).isTrue();
        assertThat(christmas.startDate()).isEqualTo(LocalDate.of(2026, 12, 24));
        assertThat(christmas.endDate()).isEqualTo(LocalDate.of(2026, 12, 25));
        assertThat(christmas.start()).isNull();
        assertThat(christmas.end()).isNull();
        CalendarOccurrence withoutEnd = occurrences.get(1);
        assertThat(withoutEnd.endDate()).as("an all-day event without end lasts one day")
                .isEqualTo(LocalDate.of(2027, 1, 1));
    }

    @Test
    void givenRecurrenceOverride_whenParsing_thenOverrideReplacesOccurrence() throws Exception {
        // when / then
        List<CalendarOccurrence> occurrences = parse("recurring.ics");

        assertThat(occurrences).filteredOn(o -> o.start().isBefore(Instant.parse("2026-11-10T00:00:00Z"))
                        && o.start().isAfter(Instant.parse("2026-11-09T00:00:00Z")))
                .singleElement()
                .satisfies(o -> {
                    assertThat(o.start()).isEqualTo(Instant.parse("2026-11-09T20:00:00Z"));
                    assertThat(o.title()).isEqualTo("Weekly Race (moved)");
                });
        assertThat(occurrences).extracting(CalendarOccurrence::start)
                .doesNotContain(Instant.parse("2026-11-09T19:00:00Z"));
    }

    @Test
    void givenExdateAndCancelledOverride_whenParsing_thenOccurrencesAreRemoved() throws Exception {
        // when / then
        List<CalendarOccurrence> occurrences = parse("recurring.ics");

        assertThat(occurrences).extracting(CalendarOccurrence::start).containsExactly(
                Instant.parse("2026-11-02T19:00:00Z"), Instant.parse("2026-11-09T20:00:00Z"));
    }

    @Test
    void givenNoEnd_whenParsing_thenDefaultDurationApplies() throws Exception {
        // when / then
        CalendarOccurrence race = parse("no-end.ics").getFirst();

        assertThat(race.start()).isEqualTo(Instant.parse("2026-12-01T19:00:00Z"));
        assertThat(race.end()).isEqualTo(Instant.parse("2026-12-01T20:30:00Z"));
    }

    @Test
    void givenCancelledEvent_whenParsing_thenItIsDropped() throws Exception {
        // when / then
        assertThat(parse("cancelled.ics")).extracting(CalendarOccurrence::title).containsExactly("Kept Race");
    }

    @Test
    void givenOccurrencesOutsideWindow_whenParsing_thenTheyAreExcluded() throws Exception {
        // when / then
        assertThat(parse("window.ics")).extracting(CalendarOccurrence::title).containsExactly("Inside Window");
    }

    @Test
    void givenBlankText_whenParsing_thenTextFieldsAreNull() throws Exception {
        // when / then
        CalendarOccurrence race = parse("text.ics").getFirst();

        assertThat(race.title()).isEqualTo("Endurance Night");
        assertThat(race.location()).isNull();
        assertThat(race.description()).isNull();
    }

    @Test
    void givenUntilIntervalAndByday_whenParsing_thenExpansionIsExact() throws Exception {
        // when / then
        assertThat(parse("rrule-until.ics")).extracting(CalendarOccurrence::start).containsExactly(
                Instant.parse("2026-10-19T18:00:00Z"), Instant.parse("2026-10-21T18:00:00Z"),
                Instant.parse("2026-11-02T19:00:00Z"), Instant.parse("2026-11-04T19:00:00Z"));
    }

    @Test
    void givenBrokenEvent_whenParsing_thenItIsSkippedAndOthersKept() throws Exception {
        // when / then
        assertThat(parse("broken.ics")).extracting(CalendarOccurrence::title).containsExactly("Good Race");
    }

    @Test
    void givenSubDailyRecurrence_whenParsing_thenItIsSkippedAndOthersKept(CapturedOutput output) throws Exception {
        // when / then
        assertThat(parse("sub-daily.ics")).extracting(CalendarOccurrence::title).containsOnly("Weekly Race").hasSize(3);
        assertThat(output.getOut()).contains("minutely-1@test").contains("MINUTELY");
    }

    @Test
    void givenRunawayRule_whenParsing_thenEarliestOccurrencesAreKept(CapturedOutput output) throws Exception {
        // when / then
        List<CalendarOccurrence> occurrences = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> parse("cap-single.ics"));

        assertThat(occurrences).hasSize(CalendarFeedParser.MAX_OCCURRENCES);
        assertThat(occurrences.getFirst().start()).isEqualTo(FROM);
        assertThat(occurrences.getLast().start()).as("the earliest occurrences are kept")
                .isEqualTo(FROM.plus(Duration.ofHours(CalendarFeedParser.MAX_OCCURRENCES - 1)));
        assertThat(output.getOut().lines().filter(l -> l.contains("occurrences")).count()).as("one cap warning").isEqualTo(1);
    }

    @Test
    void givenManyEvents_whenParsing_thenFeedIsCappedToEarliest() throws Exception {
        // when / then
        List<CalendarOccurrence> occurrences = parse("cap-feed.ics");

        assertThat(occurrences).hasSize(CalendarFeedParser.MAX_OCCURRENCES);
        assertThat(occurrences).extracting(CalendarOccurrence::start).isSorted();
        assertThat(occurrences.getLast().start()).as("the earliest occurrences across events are kept")
                .isEqualTo(FROM.plus(Duration.ofHours(CalendarFeedParser.MAX_OCCURRENCES - 1)));
    }

    @Test
    void givenDateExdate_whenParsing_thenTimedOccurrenceOnThatDateIsRemoved() throws Exception {
        // when / then
        assertThat(parse("exdate-date.ics")).extracting(CalendarOccurrence::start).as("Berlin 9 November is 8 November in UTC")
                .containsExactly(Instant.parse("2026-11-01T23:30:00Z"), Instant.parse("2026-11-15T23:30:00Z"));
    }

    @Test
    void givenBrokenOverride_whenParsing_thenItIsLoggedOnce(CapturedOutput output) throws Exception {
        // when / then
        assertThat(parse("broken-override.ics")).extracting(CalendarOccurrence::title).containsOnly("Weekly Race");
        assertThat(output.getOut().lines().filter(l -> l.contains("Skipping calendar event override-1@test")).count())
                .as("a broken override is logged once").isEqualTo(1);
    }

    @Test
    void givenGoogleEvent_whenParsing_thenOccurrenceKeepsUid() throws Exception {
        // when / then
        assertThat(parse("utc.ics").getFirst().uid()).isEqualTo("5q1f84k1augpln3hhllubafgs3@google.com");
    }

    @Test
    void givenRecurringEvent_whenExpanding_thenEveryOccurrenceKeepsTheSeriesUid() throws Exception {
        // when / then
        assertThat(parse("recurring.ics")).hasSize(2).extracting(CalendarOccurrence::uid)
                .containsOnly("weekly-1@test");
    }

    private List<CalendarOccurrence> parse(String fixture) throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/sitegen/calendar/" + fixture)) {
            assertThat(in).as("fixture %s exists", fixture).isNotNull();
            return parser.parse(in, new CalendarWindow(FROM, TO));
        }
    }
}
