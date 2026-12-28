package org.ctc.sitegen.model;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import org.ctc.sitegen.calendar.CalendarOccurrence;

/**
 * The next event on the home page. {@code shown} is the event a page without JavaScript shows, in UTC; {@code events}
 * are all events that have not ended everywhere, in start order, so that the browser picks the next one itself.
 * {@code ended} means that {@code shown} is over in UTC and only visitors further west may still see it.
 */
public record NextEventView(Shown shown, boolean ended, List<Event> events) {

    private static final ZoneOffset LAST_ZONE = ZoneOffset.ofHours(-12);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH);
    private static final DateTimeFormatter TIMED = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy, HH:mm 'UTC'", Locale.ENGLISH);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter RANGE_END = DateTimeFormatter.ofPattern("EEE d MMMM yyyy", Locale.ENGLISH);

    public NextEventView {
        events = List.copyOf(events);
    }

    /** {@code start} and {@code end} are ISO instants, or ISO dates with an exclusive end for all-day events. */
    public record Event(boolean allDay, String start, String end, String title) {
    }

    public record Shown(String datetime, String day, String month, String title, String time) {
    }

    /** Null without an event that is running or still to come; {@code occurrences} are in start order. */
    public static NextEventView of(List<CalendarOccurrence> occurrences, Instant now) {
        var open = occurrences.stream().filter(occurrence -> end(occurrence, LAST_ZONE).isAfter(now)).toList();
        if (open.isEmpty()) return null;
        var next = open.stream().filter(occurrence -> end(occurrence, ZoneOffset.UTC).isAfter(now)).findFirst();
        return new NextEventView(shown(next.orElse(open.getFirst())), next.isEmpty(), open.stream().map(NextEventView::event).toList());
    }

    private static Instant end(CalendarOccurrence occurrence, ZoneOffset zone) {
        return occurrence.allDay() ? occurrence.endDate().atStartOfDay(zone).toInstant() : occurrence.end();
    }

    private static Event event(CalendarOccurrence occurrence) {
        return occurrence.allDay()
                ? new Event(true, occurrence.startDate().toString(), occurrence.endDate().toString(), occurrence.shownTitle())
                : new Event(false, occurrence.start().toString(), occurrence.end().toString(), occurrence.shownTitle());
    }

    private static Shown shown(CalendarOccurrence occurrence) {
        var start = occurrence.sortKey().atZone(ZoneOffset.UTC);
        return new Shown(event(occurrence).start(), String.valueOf(start.getDayOfMonth()), MONTH.format(start), occurrence.shownTitle(),
                occurrence.allDay() ? days(occurrence.startDate(), occurrence.endDate().minusDays(1)) : TIMED.format(start));
    }

    private static String days(LocalDate first, LocalDate last) {
        if (!last.isAfter(first)) return DAY.format(first);
        String shared = first.getYear() != last.getYear() ? " MMMM yyyy" : first.getMonth() != last.getMonth() ? " MMMM" : "";
        return DateTimeFormatter.ofPattern("EEE d" + shared, Locale.ENGLISH).format(first) + " – " + RANGE_END.format(last);
    }
}
