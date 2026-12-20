package org.ctc.sitegen;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.Season;
import org.ctc.sitegen.calendar.CalendarDescription;
import org.ctc.sitegen.calendar.CalendarFeed;
import org.ctc.sitegen.calendar.CalendarFeedService;
import org.ctc.sitegen.calendar.CalendarOccurrence;
import org.ctc.sitegen.calendar.CalendarRaceLinks;
import org.ctc.sitegen.calendar.CalendarWindow;
import org.ctc.sitegen.calendar.RaceLink;
import org.ctc.sitegen.model.CalendarPageView;
import org.springframework.stereotype.Component;
import org.thymeleaf.context.Context;

/** Writes {@code calendar.html} from the public calendar feed; a feed failure becomes a warning and an unavailable page. */
@Slf4j
@Component
@RequiredArgsConstructor
public class CalendarPageGenerator {
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter TIMED = DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm 'UTC'", Locale.ENGLISH);
    private static final DateTimeFormatter ALL_DAY = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter GENERATED = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm 'UTC'", Locale.ENGLISH);

    private final CalendarFeedService feeds;
    private final CalendarRaceLinks raceLinks;
    private final SiteProperties properties;
    private final TemplateWriter writer;
    private final Clock clock;

    /** Writes the page unless the calendar is inactive; links race events to pages of {@code generatedSeasons}. */
    public void generate(Path outRoot, Collection<Season> generatedSeasons, String activeSeasonSlug, String activeSeasonName,
                         SiteGeneratorService.GenerationResult result) throws IOException {
        var calendar = properties.getCalendar();
        if (!calendar.isActive()) {
            return;
        }
        Instant now = clock.instant();
        CalendarFeed feed = feeds.load(now);
        List<CalendarPageView.Month> months = List.of();
        if (feed.isAvailable()) {
            var links = raceLinks.resolve(generatedSeasons);
            if (feed.notice() != null) {
                result.addWarning("Calendar feed truncated: " + feed.notice());
            }
            warnAboutMissingRaces(links, feed, CalendarWindow.around(now), result);
            months = months(feed.occurrences(), hrefs(links));
        } else {
            result.addWarning("Calendar feed unavailable: " + feed.failure());
        }
        var view = new CalendarPageView(feed.isAvailable(), calendar.webcalUrl(), calendar.getSubscribeUrl(),
                GENERATED.format(now.atZone(ZoneOffset.UTC)), months);
        var context = new Context(Locale.ENGLISH);
        context.setVariable("calendar", view);
        context.setVariable("currentPage", "calendar");
        context.setVariable("pageTitle", "Calendar");
        context.setVariable("breadcrumbCurrent", "Calendar");
        writer.write("site/calendar", context, outRoot.resolve("calendar.html"), outRoot, activeSeasonSlug, activeSeasonName);
        result.incrementPages();
    }

    private static void warnAboutMissingRaces(List<RaceLink> links, CalendarFeed feed, CalendarWindow window,
                                              SiteGeneratorService.GenerationResult result) {
        Set<String> uids = feed.occurrences().stream().map(CalendarOccurrence::uid).collect(Collectors.toSet());
        Instant shownUntil = feed.shownUntil() == null ? window.to() : feed.shownUntil();
        long missing = links.stream()
                .filter(link -> link.start() != null && !link.start().isBefore(window.from()) && link.start().isBefore(shownUntil))
                .filter(link -> !uids.contains(link.uid()))
                .count();
        if (missing > 0) {
            String warning = missing + " races with a calendar event are missing from the public calendar feed";
            log.warn(warning);
            result.addWarning(warning);
        }
    }

    private static Map<String, String> hrefs(List<RaceLink> links) {
        Map<String, String> hrefs = new HashMap<>();
        links.forEach(link -> hrefs.putIfAbsent(link.uid(), link.href()));
        return hrefs;
    }

    private static List<CalendarPageView.Month> months(List<CalendarOccurrence> occurrences, Map<String, String> hrefs) {
        Map<YearMonth, List<CalendarPageView.Event>> grouped = new LinkedHashMap<>();
        for (var occurrence : occurrences) {
            var month = YearMonth.from(occurrence.sortKey().atZone(ZoneOffset.UTC));
            grouped.computeIfAbsent(month, key -> new ArrayList<>()).add(event(occurrence, hrefs.get(occurrence.uid())));
        }
        return grouped.entrySet().stream()
                .map(entry -> new CalendarPageView.Month(MONTH.format(entry.getKey().atDay(1)), entry.getValue()))
                .toList();
    }

    private static CalendarPageView.Event event(CalendarOccurrence occurrence, String href) {
        String title = occurrence.title() == null || occurrence.title().isBlank() ? "Untitled event" : occurrence.title();
        String description = CalendarDescription.sanitize(occurrence.description());
        if (occurrence.allDay()) {
            return new CalendarPageView.Event(true, occurrence.startDate().toString(), occurrence.endDate().toString(),
                    ALL_DAY.format(occurrence.startDate()), title, href, occurrence.location(), description);
        }
        return new CalendarPageView.Event(false, occurrence.start().toString(), occurrence.end().toString(),
                TIMED.format(occurrence.start().atZone(ZoneOffset.UTC)), title, href, occurrence.location(), description);
    }
}
