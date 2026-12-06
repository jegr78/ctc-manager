package org.ctc.racecast.api;

import java.util.List;

/** {@code GET /v1/event}: the races of a pairing in leg order and the widgets this service offers. */
public record EventInfo(int v, String title, List<EventRace> races, List<Widget> widgets) {

    public EventInfo {
        races = List.copyOf(races);
        widgets = List.copyOf(widgets);
    }

    public record EventRace(String race, String title) { }
}
