package org.ctc.racecast.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record EventInfo(int v, String title, List<EventRace> races, List<Widget> widgets) {

    public EventInfo {
        races = List.copyOf(races);
        widgets = List.copyOf(widgets);
    }

    public EventInfo withRaces(List<EventRace> replaced) {
        return new EventInfo(v, title, replaced, widgets);
    }

    /** A leg; {@code overlay_url} names its generated HUD overlay graphic once one exists. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EventRace(String race, String title, @JsonProperty("overlay_url") String overlayUrl) {

        public EventRace(String race, String title) {
            this(race, title, null);
        }

        public EventRace withOverlayUrl(String url) {
            return new EventRace(race, title, url);
        }
    }
}
