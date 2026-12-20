package org.ctc.sitegen.calendar;

import lombok.extern.slf4j.Slf4j;
import org.ctc.util.LogSanitizer;
import net.fortuna.ical4j.data.CalendarBuilder;
import net.fortuna.ical4j.data.ParserException;
import net.fortuna.ical4j.model.Calendar;
import net.fortuna.ical4j.model.Component;
import net.fortuna.ical4j.model.Period;
import net.fortuna.ical4j.model.Property;
import net.fortuna.ical4j.model.Recur;
import net.fortuna.ical4j.model.component.VEvent;
import net.fortuna.ical4j.model.property.DateProperty;
import net.fortuna.ical4j.model.property.ExDate;
import net.fortuna.ical4j.model.property.RRule;
import net.fortuna.ical4j.transform.recurrence.Frequency;

import java.io.IOException;
import java.io.InputStream;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.Temporal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Expands the events of an iCalendar feed into the occurrences that overlap a time window, sorted by start and capped at {@link #MAX_OCCURRENCES}; broken events and sub-daily rules are skipped. */
@Slf4j
public class CalendarFeedParser {

    static final int MAX_OCCURRENCES = 2000;
    private static final Set<Frequency> SUB_DAILY = Set.of(Frequency.SECONDLY, Frequency.MINUTELY, Frequency.HOURLY);
    private static final Comparator<CalendarOccurrence> BY_START = Comparator.comparing(CalendarOccurrence::sortKey);

    private final Duration defaultDuration;

    public CalendarFeedParser(Duration defaultDuration) {
        this.defaultDuration = defaultDuration;
    }

    public List<CalendarOccurrence> parse(InputStream ics, CalendarWindow range)
            throws IOException, ParserException {
        Calendar calendar = new CalendarBuilder().build(ics);
        ZoneId floatingZone = floatingZone(calendar);
        List<VEvent> events = calendar.getComponents(Component.VEVENT);
        var window = new Period<>(range.from().atZone(ZoneOffset.UTC), range.to().atZone(ZoneOffset.UTC));

        Map<String, Set<OccurrenceKey>> overridden = new HashMap<>();
        Set<VEvent> broken = Collections.newSetFromMap(new IdentityHashMap<>());
        for (VEvent event : events) {
            Optional<Property> recurrenceId = event.getProperty(Property.RECURRENCE_ID);
            if (recurrenceId.isPresent()) {
                try {
                    overridden.computeIfAbsent(uid(event), k -> new HashSet<>())
                            .add(OccurrenceKey.of(((DateProperty<?>) recurrenceId.get()).getDate(), floatingZone));
                } catch (RuntimeException e) {
                    broken.add(event);
                    skip(event, e.getMessage());
                }
            }
        }

        List<CalendarOccurrence> occurrences = new ArrayList<>();
        boolean capped = false;
        for (VEvent event : events) {
            if (broken.contains(event) || isCancelled(event)) {
                continue;
            }
            Optional<Frequency> subDaily = subDailyFrequency(event);
            if (subDaily.isPresent()) {
                skip(event, "sub-daily recurrence FREQ=" + subDaily.get());
                continue;
            }
            try {
                Period<ZonedDateTime> eventWindow = bounded(event, window, floatingZone);
                capped |= eventWindow != window;
                occurrences.addAll(expand(event, overridden, eventWindow, floatingZone));
                capped |= truncate(occurrences);
            } catch (RuntimeException e) {
                skip(event, e.getMessage());
            }
        }
        if (capped) {
            log.warn("Calendar feed exceeds {} occurrences; keeping the earliest", MAX_OCCURRENCES);
        }
        occurrences.sort(BY_START);
        return occurrences;
    }

    /** Sorts and cuts the list to {@link #MAX_OCCURRENCES}; returns whether anything was dropped. */
    private static boolean truncate(List<CalendarOccurrence> occurrences) {
        if (occurrences.size() <= MAX_OCCURRENCES) {
            return false;
        }
        occurrences.sort(BY_START);
        occurrences.subList(MAX_OCCURRENCES, occurrences.size()).clear();
        return true;
    }

    private static Optional<Frequency> subDailyFrequency(VEvent event) {
        return event.getProperties(Property.RRULE).stream()
                .map(p -> ((RRule<?>) p).getRecur().getFrequency())
                .filter(SUB_DAILY::contains)
                .findFirst();
    }

    private List<CalendarOccurrence> expand(VEvent event, Map<String, Set<OccurrenceKey>> overridden,
            Period<ZonedDateTime> window, ZoneId floatingZone) {
        List<CalendarOccurrence> occurrences = new ArrayList<>();
        boolean master = event.getProperty(Property.RECURRENCE_ID).isEmpty();
        Set<OccurrenceKey> skipped = new HashSet<>();
        Set<LocalDate> skippedDates = new HashSet<>();
        if (master) {
            skipped.addAll(overridden.getOrDefault(uid(event), Set.of()));
            for (Property property : event.getProperties(Property.EXDATE)) {
                for (Object date : ((ExDate<?>) property).getDates()) {
                    if (date instanceof LocalDate localDate) {
                        skippedDates.add(localDate);
                    } else {
                        skipped.add(OccurrenceKey.of((Temporal) date, floatingZone));
                    }
                }
            }
        }
        for (var period : event.<Temporal>calculateRecurrenceSet(window)) {
            Temporal start = period.getStart();
            if (!skipped.contains(OccurrenceKey.of(start, floatingZone))
                    && !skippedDates.contains(localDate(start, floatingZone))) {
                occurrences.add(occurrence(event, start, period.getEnd(), floatingZone));
            }
        }
        return occurrences;
    }

    /** Ends the window early when one recurrence rule alone would yield more than {@link #MAX_OCCURRENCES} starts. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Period<ZonedDateTime> bounded(VEvent event, Period<ZonedDateTime> window, ZoneId floatingZone) {
        Optional<Property> start = event.getProperty(Property.DTSTART);
        if (start.isEmpty()) {
            return window;
        }
        Temporal seed = ((DateProperty<?>) start.get()).getDate();
        ZonedDateTime end = window.getEnd();
        for (Property property : event.getProperties(Property.RRULE)) {
            Recur recur = ((RRule<?>) property).getRecur();
            List<Temporal> dates = recur.getDates(seed, window.getStart(), end, MAX_OCCURRENCES + 1);
            if (dates.size() > MAX_OCCURRENCES) {
                Instant last = dates.stream().map(d -> d instanceof LocalDate date
                        ? date.atStartOfDay(ZoneOffset.UTC).toInstant() : instant(d, floatingZone)).max(Comparator.naturalOrder()).orElseThrow();
                end = last.atZone(ZoneOffset.UTC).isBefore(end) ? last.atZone(ZoneOffset.UTC) : end;
            }
        }
        return end.equals(window.getEnd()) ? window : new Period<>(window.getStart(), end);
    }

    private static void skip(VEvent event, String reason) {
        log.warn("Skipping calendar event {}: {}", LogSanitizer.sanitize(uid(event)), LogSanitizer.sanitize(reason));
    }

    private CalendarOccurrence occurrence(VEvent event, Temporal start, Temporal end, ZoneId floatingZone) {
        String uid = uid(event);
        String title = text(event, Property.SUMMARY);
        String location = text(event, Property.LOCATION);
        String description = text(event, Property.DESCRIPTION);
        if (start instanceof LocalDate startDate) {
            LocalDate endDate = end instanceof LocalDate date && date.isAfter(startDate) ? date : startDate.plusDays(1);
            return new CalendarOccurrence(uid, null, null, startDate, endDate, true, title, location, description);
        }
        Instant startInstant = instant(start, floatingZone);
        boolean hasEnd = event.getProperty(Property.DTEND).isPresent() || event.getProperty(Property.DURATION).isPresent();
        Instant endInstant = hasEnd ? instant(end, floatingZone) : startInstant.plus(defaultDuration);
        return new CalendarOccurrence(uid, startInstant, endInstant, null, null, false, title, location, description);
    }

    /** Identifies an occurrence by its start: a date for all-day events, otherwise an instant. */
    private record OccurrenceKey(LocalDate date, Instant instant) {
        static OccurrenceKey of(Temporal start, ZoneId floatingZone) {
            return start instanceof LocalDate date ? new OccurrenceKey(date, null)
                    : new OccurrenceKey(null, CalendarFeedParser.instant(start, floatingZone));
        }
    }

    private static Instant instant(Temporal temporal, ZoneId floatingZone) {
        if (temporal instanceof LocalDateTime local) {
            return local.atZone(floatingZone).toInstant();
        }
        return Instant.from(temporal);
    }

    /** The calendar date of a start in its own zone: the TZID zone, the floating zone or UTC. */
    private static LocalDate localDate(Temporal start, ZoneId floatingZone) {
        if (start instanceof LocalDate date) {
            return date;
        }
        if (start instanceof Instant instant) {
            return LocalDate.ofInstant(instant, ZoneOffset.UTC);
        }
        return start instanceof LocalDateTime local ? local.toLocalDate() : LocalDate.from(start);
    }

    private static ZoneId floatingZone(Calendar calendar) {
        try {
            return calendar.getProperty("X-WR-TIMEZONE")
                    .map(p -> ZoneId.of(p.getValue().strip()))
                    .orElse(ZoneOffset.UTC);
        } catch (DateTimeException e) {
            return ZoneOffset.UTC;
        }
    }

    private static boolean isCancelled(VEvent event) {
        return event.getProperty(Property.STATUS).map(p -> "CANCELLED".equalsIgnoreCase(p.getValue())).orElse(false);
    }

    private static String uid(VEvent event) {
        return event.getProperty(Property.UID).map(Property::getValue).orElse("");
    }

    private static String text(VEvent event, String name) {
        return event.getProperty(name).map(Property::getValue).map(String::strip).filter(s -> !s.isEmpty()).orElse(null);
    }
}
