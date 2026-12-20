package org.ctc.sitegen.model;

import java.util.List;

/**
 * The public calendar page. {@code months} groups the feed's occurrences by UTC month and is empty when the feed is
 * unavailable.
 */
public record CalendarPageView(boolean available, String webcalUrl, String googleUrl, String generatedAt, List<Month> months) {

    public CalendarPageView {
        months = List.copyOf(months);
    }

    public record Month(String label, List<Event> events) {
        public Month {
            events = List.copyOf(events);
        }
    }

    /**
     * One occurrence. {@code start} and {@code end} are ISO instants, or ISO dates with an exclusive end for all-day
     * events; {@code href} is relative to the site root or {@code null}; {@code descriptionHtml} is already sanitized.
     */
    public record Event(boolean allDay, String start, String end, String utcText, String title, String href,
                        String location, String descriptionHtml) {
    }
}
