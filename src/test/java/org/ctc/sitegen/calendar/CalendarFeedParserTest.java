package org.ctc.sitegen.calendar;

import net.fortuna.ical4j.data.CalendarBuilder;
import net.fortuna.ical4j.model.Component;
import net.fortuna.ical4j.model.Period;
import net.fortuna.ical4j.model.component.VEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.Temporal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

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

    @Test
    void givenDenseRuleStartingLongBeforeWindow_whenParsing_thenCappedInsideWindow(CapturedOutput output) throws Exception {
        // when / then
        List<CalendarOccurrence> occurrences = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> parse("cap-old-seed.ics"));

        assertThat(occurrences).hasSize(CalendarFeedParser.MAX_OCCURRENCES);
        assertThat(occurrences.getFirst().start()).as("the first kept start is the window start").isEqualTo(FROM);
        assertThat(output.getOut().lines().filter(l -> l.contains("occurrences")).count()).as("one cap warning").isEqualTo(1);
    }

    @Test
    void givenEventsStartingAfterTheCap_whenParsing_thenTheyAreNotKept() throws Exception {
        // given
        var events = new StringBuilder(event("early@test", "Early", "20260901T000000Z",
                "RRULE:FREQ=DAILY;BYHOUR=" + ALL_HOURS + "\r\n"));
        for (int i = 0; i < 50; i++) {
            events.append(event("late-" + i + "@test", "Late", "20270101T000000Z",
                    "RRULE:FREQ=DAILY;BYHOUR=" + ALL_HOURS + "\r\n"));
        }
        String ics = calendar(events.toString());

        // when
        List<CalendarOccurrence> occurrences = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> parseText(ics));

        // then
        assertThat(occurrences).hasSize(CalendarFeedParser.MAX_OCCURRENCES).extracting(CalendarOccurrence::title)
                .as("only the earliest event fills the cap").containsOnly("Early");
    }

    @Test
    void givenExdatesBelowTheCap_whenParsing_thenNothingIsDroppedAndNoWarning(CapturedOutput output) throws Exception {
        // when
        List<CalendarOccurrence> occurrences = parse("cap-exdate.ics");

        // then
        assertThat(occurrences).as("2,010 starts minus 10 EXDATEs").hasSize(CalendarFeedParser.MAX_OCCURRENCES);
        assertThat(output.getOut()).as("nothing was dropped, so no cap warning").doesNotContain("exceeds");
    }

    @Test
    void givenEarlyStopWithoutDrop_whenParsing_thenItWarns(CapturedOutput output) throws Exception {
        // when
        List<CalendarOccurrence> occurrences = parseText(calendar(hourlyWithThirtyDateExdates()));

        // then
        assertThat(occurrences).as("30 date EXDATEs remove 720 hours but count as 30 exclusions")
                .hasSizeLessThan(CalendarFeedParser.MAX_OCCURRENCES);
        assertThat(output.getOut()).as("the warning names the event").contains("date-exdates@test").contains("stopped early");
    }

    @Test
    void givenEarlyStop_whenParsingInEitherEventOrder_thenTheSamePrefixIsKept(CapturedOutput output) throws Exception {
        // given
        String hourly = hourlyWithThirtyDateExdates();
        String fourPerDay = event("four@test", "Four", "20260901T000000Z", "RRULE:FREQ=DAILY;BYHOUR=0,6,12,18\r\n");

        // when
        List<Instant> hourlyFirst = parseText(calendar(hourly + fourPerDay)).stream().map(CalendarOccurrence::start).toList();
        List<Instant> fourFirst = parseText(calendar(fourPerDay + hourly)).stream().map(CalendarOccurrence::start).toList();

        // then
        assertThat(fourFirst).as("the kept set does not depend on event order").isEqualTo(hourlyFirst);
        List<Instant> expected = new ArrayList<>();
        for (int hour = 0; hour < 24 * 365; hour++) {
            Instant start = FROM.plus(Duration.ofHours(hour));
            if (hour >= 24 * 30) expected.add(start);
            if (hour % 6 == 0) expected.add(start);
        }
        assertThat(hourlyFirst).as("a prefix of all occurrences in start order")
                .isNotEmpty().isEqualTo(expected.subList(0, hourlyFirst.size()));
        assertThat(hourlyFirst.getLast()).as("nothing after the hourly event's early stop")
                .isBefore(Instant.parse("2026-11-24T14:00:01Z"));
        assertThat(output.getOut().lines().filter(l -> l.contains("stopped early")))
                .as("each parse names the event whose expansion stopped early").hasSize(2)
                .allMatch(l -> l.contains("date-exdates@test"));
        assertThat(output.getOut()).as("fewer than 2,000 kept, so no cap warning").doesNotContain("exceeds");
    }

    @Test
    void givenEarlyStopWithoutFurtherStarts_whenParsing_thenLaterEventsStayAndNoWarning(CapturedOutput output) throws Exception {
        // given
        var exdates = new StringBuilder();
        for (int i = 0; i < 5_000; i++) {
            exdates.append(i % 1000 == 0 ? "\r\nEXDATE:" : ",").append(ICS_INSTANT.format(FROM.plus(Duration.ofHours(i))));
        }
        String allExcluded = event("all-excluded@test", "Gone", "20260901T000000Z",
                "RRULE:FREQ=DAILY;COUNT=5000;BYHOUR=" + ALL_HOURS + exdates + "\r\n");
        String later = event("later@test", "Later Race", "20270501T190000Z", "");

        // when
        List<CalendarOccurrence> occurrences = parseText(calendar(allExcluded + later));

        // then
        assertThat(occurrences).extracting(CalendarOccurrence::title).containsExactly("Later Race");
        assertThat(output.getOut()).as("nothing real was lost").doesNotContain("stopped early");
    }

    @Test
    void givenExruleEvent_whenParsing_thenItIsSkippedAndOthersKept(CapturedOutput output) throws Exception {
        // given
        String ics = calendar(event("exrule@test", "Exrule", "20260901T190000Z",
                "RRULE:FREQ=DAILY\r\nEXRULE:FREQ=WEEKLY\r\n") + event("plain@test", "Plain", "20260902T190000Z", ""));

        // when / then
        assertThat(parseText(ics)).extracting(CalendarOccurrence::title).containsExactly("Plain");
        assertThat(output.getOut()).as("the skip names event and reason").contains("exrule@test").contains("EXRULE");
    }

    @Test
    void givenExclusionsBeyondTheFirstEvent_whenParsingInEitherOrder_thenTheSameSetIsKept() throws Exception {
        // given
        String x = hourlyWithDateExdates("x@test", dates(LocalDate.of(2026, 9, 1), 70), dates(LocalDate.of(2027, 6, 1), 40));
        String y = hourlyWithDateExdates("y@test", dates(LocalDate.of(2026, 9, 1), 80));

        // when
        List<Instant> xFirst = parseText(calendar(x + y)).stream().map(CalendarOccurrence::start).toList();
        List<Instant> yFirst = parseText(calendar(y + x)).stream().map(CalendarOccurrence::start).toList();

        // then
        assertThat(yFirst).as("the kept set does not depend on event order").isNotEmpty().isEqualTo(xFirst);
    }

    @Test
    void givenManyDenseRulesInOneEvent_whenParsing_thenAllRulesShareOneLimit() throws Exception {
        // given
        var rules = new StringBuilder();
        for (int minute = 0; minute < 60; minute++) {
            for (int second = 0; second < 5; second++) {
                rules.append("RRULE:FREQ=DAILY;BYHOUR=").append(ALL_HOURS).append(";BYMINUTE=").append(minute)
                        .append(";BYSECOND=").append(second).append("\r\n");
            }
        }
        rules.append("RRULE:FREQ=DAILY;BYHOUR=").append(ALL_HOURS).append(";BYMINUTE=0;BYSECOND=0\r\n");
        String ics = calendar(event("many-rules@test", "Many Rules", "20260901T000000Z", rules.toString()));
        VEvent event = firstEvent(ics);
        CalendarFeedParser.removeDuplicateRules(event);

        // when
        var bound = CalendarFeedParser.bounded(event, window(), TO.atZone(ZoneOffset.UTC), noOverrides(event), ZoneOffset.UTC);
        List<CalendarOccurrence> occurrences = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> parseText(ics));

        // then
        assertThat(bound.cut()).as("the bound cuts the window").isTrue();
        assertThat(bound.window().getEnd().toInstant()).as("all rules together count toward one limit")
                .isBeforeOrEqualTo(FROM.plus(Duration.ofMinutes(400)).plusSeconds(1));
        assertThat(occurrences).hasSize(CalendarFeedParser.MAX_OCCURRENCES);
        assertThat(occurrences.getLast().start()).as("the earliest starts across all rules are kept")
                .isEqualTo(FROM.plus(Duration.ofMinutes(399)).plusSeconds(4));
    }

    @Test
    void givenKeptOccurrences_whenShrinking_thenWindowEndsAtTheLastKeptStart() {
        // given
        Instant last = FROM.plus(Duration.ofHours(1999));
        var kept = List.of(timed(FROM), timed(last));

        // when / then
        assertThat(CalendarFeedParser.shrink(window(), kept).getEnd().toInstant()).as("end at the last kept start").isEqualTo(last);
        assertThat(CalendarFeedParser.shrink(window(), List.of(timed(TO.plusSeconds(60)))))
                .as("a last start outside the window keeps it").isEqualTo(window());
    }

    @Test
    void givenShrunkWindow_whenBoundingALaterEvent_thenItExpandsToNothing() throws Exception {
        // given
        var shrunk = CalendarFeedParser.shrink(window(), List.of(timed(FROM.plus(Duration.ofHours(1999)))));
        VEvent late = firstEvent(calendar(event("late@test", "Late", "20270101T000000Z",
                "RRULE:FREQ=DAILY;BYHOUR=" + ALL_HOURS + "\r\n")));

        // when
        var bound = CalendarFeedParser.bounded(late, shrunk, TO.atZone(ZoneOffset.UTC), noOverrides(late), ZoneOffset.UTC);

        // then
        assertThat(late.<Temporal>calculateRecurrenceSet(bound.window())).as("no occurrence after the shrunk end").isEmpty();
    }

    @Test
    void givenExdatesOutsideTheWindow_whenBounding_thenTheLimitIsNotRaised() throws Exception {
        // given
        var exdates = new StringBuilder();
        var past = Instant.parse("2015-01-01T00:00:00Z");
        for (int i = 0; i < 100_000; i++) {
            exdates.append(i % 1000 == 0 ? "\r\nEXDATE:" : ",")
                    .append(ICS_INSTANT.format(past.plus(Duration.ofHours(i))));
        }
        String ics = calendar(event("many-exdates@test", "Hourly", "20150101T000000Z",
                "RRULE:FREQ=DAILY;BYHOUR=" + ALL_HOURS + exdates + "\r\n"));
        VEvent event = firstEvent(ics);

        // when
        var bounded = CalendarFeedParser.bounded(event, window(), TO.atZone(ZoneOffset.UTC), noOverrides(event), ZoneOffset.UTC).window();

        // then
        assertThat(bounded.getEnd().toInstant()).as("exclusions outside the window add nothing to the limit")
                .isBeforeOrEqualTo(FROM.plus(Duration.ofHours(CalendarFeedParser.MAX_OCCURRENCES)).plusSeconds(1));
        assertThat(assertTimeoutPreemptively(Duration.ofSeconds(10), () -> parseText(ics)))
                .hasSize(CalendarFeedParser.MAX_OCCURRENCES).first().extracting(CalendarOccurrence::start).isEqualTo(FROM);
    }

    @Test
    void givenExclusionsInsideTheWindow_whenBounding_thenTheLimitRisesAtMostByTheCap() throws Exception {
        // given
        var exdates = new StringBuilder();
        for (int i = 0; i < 5_000; i++) {
            exdates.append(i % 1000 == 0 ? "\r\nEXDATE:" : ",").append(ICS_INSTANT.format(FROM.plus(Duration.ofHours(i))));
        }
        String ics = calendar(event("dense-exdates@test", "Hourly", "20260901T000000Z",
                "RRULE:FREQ=DAILY;BYHOUR=" + ALL_HOURS + exdates + "\r\n"));
        VEvent event = firstEvent(ics);

        // when
        var bounded = CalendarFeedParser.bounded(event, window(), TO.atZone(ZoneOffset.UTC), noOverrides(event), ZoneOffset.UTC).window();

        // then
        assertThat(bounded.getEnd().toInstant()).as("at most 2 x cap + 1 starts are expanded")
                .isBeforeOrEqualTo(FROM.plus(Duration.ofHours(2L * CalendarFeedParser.MAX_OCCURRENCES)).plusSeconds(1));
    }

    @Test
    void givenRunawayRule_whenParsing_thenNoticeNamesTheCap() throws Exception {
        // when
        CalendarFeedParser.Result result = parsed("cap-single.ics");

        // then
        assertThat(result.notice()).isEqualTo("more than 2000 occurrences, keeping the earliest");
        assertThat(result.shownUntil()).as("the feed is complete up to the last kept start")
                .isEqualTo(result.occurrences().getLast().sortKey());
    }

    @Test
    void givenEarlyStop_whenParsing_thenNoticeNamesTheEventAndTheCut() throws Exception {
        // when
        CalendarFeedParser.Result result = parsedText(calendar(hourlyWithThirtyDateExdates()));

        // then
        Instant cut = result.occurrences().getLast().start();
        assertThat(result.notice()).as("names the event and the instant after the last kept start")
                .startsWith("event(s) date-exdates@test stopped expanding early; nothing from ")
                .endsWith(" on is shown");
        Instant from = Instant.parse(result.notice().replaceAll(".*nothing from (\\S+) on is shown", "$1"));
        assertThat(from).as("the cut follows the last kept start").isAfter(cut);
        assertThat(result.shownUntil()).as("the shown range ends at the cut").isEqualTo(from);
    }

    @Test
    void givenFeedWithinTheCap_whenParsing_thenNoNotice() throws Exception {
        // when / then
        assertThat(parsed("cap-exdate.ics").notice()).as("nothing was lost").isNull();
        assertThat(parsed("utc.ics").notice()).as("plain feed").isNull();
        assertThat(parsed("cap-exdate.ics").shownUntil()).as("nothing was cut").isNull();
    }

    private static VEvent firstEvent(String ics) throws Exception {
        return new CalendarBuilder().build(new ByteArrayInputStream(ics.getBytes(StandardCharsets.UTF_8)))
                .<VEvent>getComponents(Component.VEVENT).getFirst();
    }

    private static CalendarFeedParser.Exclusions noOverrides(VEvent event) {
        return CalendarFeedParser.exclusions(event, Map.of(), ZoneOffset.UTC);
    }

    private static Period<ZonedDateTime> window() {
        return new Period<>(FROM.atZone(ZoneOffset.UTC), TO.atZone(ZoneOffset.UTC));
    }

    private static CalendarOccurrence timed(Instant start) {
        return new CalendarOccurrence("race@test", start, start.plusSeconds(60), null, null, false, "Race", null, null);
    }

    private static final DateTimeFormatter ICS_INSTANT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final String ALL_HOURS = "0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23";

    private static String hourlyWithThirtyDateExdates() {
        var exdates = new StringBuilder("EXDATE;VALUE=DATE:");
        for (int day = 0; day < 30; day++) {
            exdates.append(day == 0 ? "" : ",").append(DateTimeFormatter.BASIC_ISO_DATE.format(LocalDate.of(2026, 9, 1).plusDays(day)));
        }
        return event("date-exdates@test", "Hourly", "20260901T000000Z",
                "RRULE:FREQ=DAILY;BYHOUR=" + ALL_HOURS + "\r\n" + exdates + "\r\n");
    }

    private static List<LocalDate> dates(LocalDate first, int days) {
        return first.datesUntil(first.plusDays(days)).toList();
    }

    @SafeVarargs
    private static String hourlyWithDateExdates(String uid, List<LocalDate>... groups) {
        var lines = new StringBuilder("RRULE:FREQ=DAILY;BYHOUR=" + ALL_HOURS + "\r\n");
        for (List<LocalDate> group : groups) {
            lines.append("EXDATE;VALUE=DATE:").append(String.join(",", group.stream().map(DateTimeFormatter.BASIC_ISO_DATE::format).toList()))
                    .append("\r\n");
        }
        return event(uid, "Hourly " + uid, "20260901T000000Z", lines.toString());
    }

    private static String event(String uid, String summary, String start, String rules) {
        return "BEGIN:VEVENT\r\nUID:" + uid + "\r\nDTSTAMP:20261201T000000Z\r\nDTSTART:" + start
                + "\r\nDURATION:PT1S\r\n" + rules + "SUMMARY:" + summary + "\r\nEND:VEVENT\r\n";
    }

    private static String calendar(String events) {
        return "BEGIN:VCALENDAR\r\nPRODID:-//Test Calendar//EN\r\nVERSION:2.0\r\n" + events + "END:VCALENDAR\r\n";
    }

    private List<CalendarOccurrence> parseText(String ics) throws Exception {
        return parsedText(ics).occurrences();
    }

    private CalendarFeedParser.Result parsedText(String ics) throws Exception {
        return parser.parse(new ByteArrayInputStream(ics.getBytes(StandardCharsets.UTF_8)), new CalendarWindow(FROM, TO));
    }

    private List<CalendarOccurrence> parse(String fixture) throws Exception {
        return parsed(fixture).occurrences();
    }

    private CalendarFeedParser.Result parsed(String fixture) throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/sitegen/calendar/" + fixture)) {
            assertThat(in).as("fixture %s exists", fixture).isNotNull();
            return parser.parse(in, new CalendarWindow(FROM, TO));
        }
    }
}
