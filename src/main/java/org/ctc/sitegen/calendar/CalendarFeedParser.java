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
import java.time.temporal.TemporalAmount;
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
import java.util.stream.Stream;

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

    /**
     * The occurrences in start order and, when the expansion lost occurrences, a short notice saying which and the
     * instant from which occurrences may be missing; both {@code null} when nothing was lost.
     */
    public record Result(List<CalendarOccurrence> occurrences, String notice, Instant shownUntil) {
        public Result {
            occurrences = List.copyOf(occurrences);
        }
    }

    public Result parse(InputStream ics, CalendarWindow range)
            throws IOException, ParserException {
        Calendar calendar = new CalendarBuilder().build(ics);
        ZoneId floatingZone = floatingZone(calendar);
        List<VEvent> events = calendar.getComponents(Component.VEVENT);
        var window = new Period<>(range.from().atZone(ZoneOffset.UTC), range.to().atZone(ZoneOffset.UTC));

        Set<VEvent> broken = Collections.newSetFromMap(new IdentityHashMap<>());
        Map<String, Set<OccurrenceKey>> overridden = overriddenStarts(events, broken, floatingZone);
        var expansion = new Expansion(window);
        for (VEvent event : events) {
            if (!broken.contains(event) && !isCancelled(event)) {
                expandEvent(event, expansion, overridden, floatingZone);
            }
        }
        expansion.dropFromCutPoint();
        String notice = expansion.notice();
        expansion.occurrences.sort(BY_START);
        return new Result(expansion.occurrences, notice, notice == null ? null : expansion.limit.getEnd().toInstant());
    }

    /** The starts each UID's RECURRENCE-ID overrides replace; overrides with an unreadable RECURRENCE-ID go to {@code broken}. */
    private static Map<String, Set<OccurrenceKey>> overriddenStarts(List<VEvent> events, Set<VEvent> broken,
            ZoneId floatingZone) {
        Map<String, Set<OccurrenceKey>> overridden = new HashMap<>();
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
        return overridden;
    }

    private void expandEvent(VEvent event, Expansion expansion, Map<String, Set<OccurrenceKey>> overridden,
            ZoneId floatingZone) {
        Optional<Frequency> subDaily = subDailyFrequency(event);
        if (subDaily.isPresent()) {
            skip(event, "sub-daily recurrence FREQ=" + subDaily.get());
            return;
        }
        if (event.getProperty(Property.EXRULE).isPresent()) {
            skip(event, "EXRULE is not supported");
            return;
        }
        try {
            removeDuplicateRules(event);
            Exclusions exclusions = exclusions(event, overridden, floatingZone);
            Bound bound = bounded(event, expansion.limit, expansion.window.getEnd(), exclusions, floatingZone);
            ZonedDateTime end = bound.window().getEnd();
            if (bound.cut() && hasStartsFrom(event, exclusions, end, expansion.window.getEnd(), floatingZone)) {
                expansion.stopAt(end, uid(event));
            }
            expansion.add(expand(event, exclusions, bound.window(), floatingZone));
        } catch (RuntimeException e) {
            skip(event, e.getMessage());
        }
    }

    /** The occurrences collected so far and how far later events may still expand. */
    private static final class Expansion {
        private final Period<ZonedDateTime> window;
        private final List<CalendarOccurrence> occurrences = new ArrayList<>();
        private final List<String> stoppedEarly = new ArrayList<>();
        /** Ends where later events stop expanding; every occurrence before its end is kept. */
        private Period<ZonedDateTime> limit;
        private ZonedDateTime cutPoint;
        private boolean capped;

        Expansion(Period<ZonedDateTime> window) {
            this.window = window;
            this.limit = window;
        }

        /** Records an event that stopped expanding at {@code end}; the earliest such end becomes the cut point. */
        void stopAt(ZonedDateTime end, String uid) {
            if (cutPoint == null || end.isBefore(cutPoint)) {
                cutPoint = end;
                stoppedEarly.clear();
            }
            if (end.equals(cutPoint)) {
                stoppedEarly.add(uid);
            }
            limit = new Period<>(limit.getStart(), cutPoint);
        }

        void add(List<CalendarOccurrence> expanded) {
            occurrences.addAll(expanded);
            if (truncate(occurrences)) {
                capped = true;
                limit = shrink(limit, occurrences);
            }
        }

        void dropFromCutPoint() {
            if (cutPoint != null) {
                Instant cut = cutPoint.toInstant();
                occurrences.removeIf(o -> !o.sortKey().isBefore(cut));
            }
        }

        String notice() {
            if (occurrences.size() == MAX_OCCURRENCES && (capped || cutPoint != null)) {
                log.warn("Calendar feed exceeds {} occurrences; keeping the earliest", MAX_OCCURRENCES);
                return "more than " + MAX_OCCURRENCES + " occurrences, keeping the earliest";
            }
            if (cutPoint != null) {
                String uids = LogSanitizer.sanitize(String.join(", ", stoppedEarly));
                log.warn("Expansion of calendar event(s) {} stopped early; nothing from {} on is shown", uids, cutPoint.toInstant());
                return "event(s) " + uids + " stopped expanding early; nothing from " + cutPoint.toInstant() + " on is shown";
            }
            return null;
        }
    }

    /** Excluded starts of a master event: EXDATE values and the starts its overrides replace. */
    record Exclusions(Set<OccurrenceKey> keys, Set<LocalDate> dates) {
        boolean excludes(Temporal start, ZoneId floatingZone) {
            return keys.contains(OccurrenceKey.of(start, floatingZone)) || dates.contains(localDate(start));
        }
    }

    static Exclusions exclusions(VEvent event, Map<String, Set<OccurrenceKey>> overridden, ZoneId floatingZone) {
        Set<OccurrenceKey> keys = new HashSet<>();
        Set<LocalDate> dates = new HashSet<>();
        if (event.getProperty(Property.RECURRENCE_ID).isEmpty()) {
            keys.addAll(overridden.getOrDefault(uid(event), Set.of()));
            for (Property property : event.getProperties(Property.EXDATE)) {
                for (Object date : ((ExDate<?>) property).getDates()) {
                    if (date instanceof LocalDate localDate) {
                        dates.add(localDate);
                    } else {
                        keys.add(OccurrenceKey.of((Temporal) date, floatingZone));
                    }
                }
            }
        }
        return new Exclusions(keys, dates);
    }

    /** Whether a rule of the event yields a start in [from, to] that no exclusion removes; true when unsure. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static boolean hasStartsFrom(VEvent event, Exclusions exclusions, ZonedDateTime from, ZonedDateTime to,
            ZoneId floatingZone) {
        Temporal seed = ((DateProperty<?>) event.getProperty(Property.DTSTART).orElseThrow()).getDate();
        int probe = (int) Math.min(exclusions.keys().size() + 24L * exclusions.dates().size() + 1, 4L * MAX_OCCURRENCES);
        for (Property property : event.getProperties(Property.RRULE)) {
            List<Temporal> dates = ((RRule) property).getRecur().getDates(seed, from, to, probe);
            if (dates.size() >= probe || dates.stream().anyMatch(d -> !exclusions.excludes(d, floatingZone))) {
                return true;
            }
        }
        return false;
    }

    /** Ends the window at the start of the last kept occurrence, so later events expand nothing past the cap. */
    static Period<ZonedDateTime> shrink(Period<ZonedDateTime> limit, List<CalendarOccurrence> kept) {
        ZonedDateTime last = kept.getLast().sortKey().atZone(ZoneOffset.UTC);
        return last.isAfter(limit.getStart()) && last.isBefore(limit.getEnd()) ? new Period<>(limit.getStart(), last) : limit;
    }

    static void removeDuplicateRules(VEvent event) {
        Set<String> seen = new HashSet<>();
        for (Property rule : event.getProperties(Property.RRULE)) {
            if (!seen.add(rule.getValue())) {
                event.remove(rule);
            }
        }
    }

    /** The expansion window of one event and whether it ends before the window it was given. */
    record Bound(Period<ZonedDateTime> window, boolean cut) {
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

    private List<CalendarOccurrence> expand(VEvent event, Exclusions exclusions, Period<ZonedDateTime> window,
            ZoneId floatingZone) {
        List<CalendarOccurrence> occurrences = new ArrayList<>();
        for (var period : event.<Temporal>calculateRecurrenceSet(window)) {
            if (!exclusions.excludes(period.getStart(), floatingZone)) {
                occurrences.add(occurrence(event, period.getStart(), period.getEnd(), floatingZone));
            }
        }
        return occurrences;
    }

    /**
     * Ends the window early when the recurrence rules together would yield more starts than {@link #MAX_OCCURRENCES}
     * plus the event's distinct exclusions up to {@code feedEnd}, which count up to {@link #MAX_OCCURRENCES}, so the
     * expansion stays bounded. Counting against the feed end keeps the allowance independent of earlier events.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    static Bound bounded(VEvent event, Period<ZonedDateTime> window, ZonedDateTime feedEnd, Exclusions exclusions,
            ZoneId floatingZone) {
        Optional<Property> start = event.getProperty(Property.DTSTART);
        if (start.isEmpty()) {
            return new Bound(window, false);
        }
        Temporal seed = ((DateProperty<?>) start.get()).getDate();
        ZonedDateTime searchStart = window.getStart().minus(span(event, seed, floatingZone));
        Instant from = searchStart.toInstant();
        Instant to = feedEnd.toInstant();
        long inWindow = Stream.concat(
                        exclusions.keys().stream().map(key -> key.date() == null ? key.instant() : startInstant(key.date(), floatingZone)),
                        exclusions.dates().stream().map(date -> startInstant(date, floatingZone)))
                .filter(at -> !at.isBefore(from) && !at.isAfter(to))
                .distinct()
                .count();
        int limit = MAX_OCCURRENCES + 1 + (int) Math.min(inWindow, MAX_OCCURRENCES);
        List<Recur> rules = event.getProperties(Property.RRULE).stream().map(p -> (Recur) ((RRule<?>) p).getRecur()).toList();
        ZonedDateTime end = limitedEnd(rules, seed, searchStart, window.getEnd(), limit, floatingZone);
        return end.equals(window.getEnd()) ? new Bound(window, false) : new Bound(new Period<>(window.getStart(), end), true);
    }

    /** The end before which the rules yield at most {@code limit} starts, counted together. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static ZonedDateTime limitedEnd(List<Recur> rules, Temporal seed, ZonedDateTime searchStart,
            ZonedDateTime end, int limit, ZoneId floatingZone) {
        List<Instant> starts = new ArrayList<>();
        for (Recur recur : rules) {
            for (Object date : recur.getDates(seed, searchStart, end, limit)) {
                starts.add(startInstant((Temporal) date, floatingZone));
            }
            if (starts.size() >= limit) {
                starts.sort(Comparator.naturalOrder());
                starts.subList(limit, starts.size()).clear();
                // One second past the last counted start keeps it, so a cut always leaves something for truncate to drop.
                ZonedDateTime last = starts.getLast().atZone(ZoneOffset.UTC).plusSeconds(1);
                end = last.isBefore(end) ? last : end;
            }
        }
        return end;
    }

    /** How long the event lasts, as an upper bound; zero when unknown. */
    private static Duration span(VEvent event, Temporal seed, ZoneId floatingZone) {
        Optional<Property> end = event.getProperty(Property.DTEND);
        if (end.isPresent()) {
            Duration between = Duration.between(startInstant(seed, floatingZone),
                    startInstant(((DateProperty<?>) end.get()).getDate(), floatingZone));
            return between.isNegative() ? Duration.ZERO : between;
        }
        Optional<Property> duration = event.getProperty(Property.DURATION);
        if (duration.isPresent()) {
            TemporalAmount amount = ((net.fortuna.ical4j.model.property.Duration) duration.get()).getDuration();
            Duration length = amount instanceof java.time.Period period
                    ? Duration.ofDays(period.toTotalMonths() * 31 + period.getDays()) : Duration.from(amount);
            return length.isNegative() ? Duration.ZERO : length;
        }
        return Duration.ZERO;
    }

    private static Instant startInstant(Temporal temporal, ZoneId floatingZone) {
        return temporal instanceof LocalDate date ? date.atStartOfDay(ZoneOffset.UTC).toInstant() : instant(temporal, floatingZone);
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
    private static LocalDate localDate(Temporal start) {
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
