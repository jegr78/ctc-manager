package org.ctc.sitegen.model;

import java.text.BreakIterator;
import java.time.Instant;
import java.time.ZoneOffset;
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
    private static final int MAX_TITLE = 200;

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
        return new Event(occurrence.allDay(), occurrence.isoStart(), occurrence.isoEnd(), title(occurrence));
    }

    private static Shown shown(CalendarOccurrence occurrence) {
        var start = occurrence.sortKey().atZone(ZoneOffset.UTC);
        String time = occurrence.allDay() ? SiteTime.longText(occurrence.startDate(), occurrence.endDate().minusDays(1))
                : SiteTime.longText(occurrence.start(), occurrence.end());
        return new Shown(occurrence.isoStart(), String.valueOf(start.getDayOfMonth()), SiteTime.SHORT_MONTH.format(start), title(occurrence), time);
    }

    private static String title(CalendarOccurrence occurrence) {
        String title = occurrence.shownTitle();
        if (title.length() <= MAX_TITLE) return title;
        var characters = BreakIterator.getCharacterInstance(Locale.ENGLISH);
        characters.setText(title);
        return title.substring(0, characters.preceding(MAX_TITLE)) + "…";
    }
}
