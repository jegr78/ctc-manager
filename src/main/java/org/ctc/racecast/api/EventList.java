package org.ctc.racecast.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record EventList(int v, List<Event> events) {

    public EventList {
        events = List.copyOf(events);
    }

    /** {@code starts_at} is the first leg's start as an ISO instant. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Event(String ref, String title, @JsonProperty("starts_at") String startsAt) { }
}
