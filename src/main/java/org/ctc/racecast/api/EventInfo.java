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

    /** A leg; {@code overlay_url} names its generated HUD overlay graphic, {@code graphics} every generated broadcast graphic. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EventRace(String race, String title, @JsonProperty("overlay_url") String overlayUrl,
                            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<EventGraphic> graphics) {

        public EventRace {
            graphics = graphics == null ? List.of() : List.copyOf(graphics);
        }

        public EventRace(String race, String title) {
            this(race, title, null, List.of());
        }

        public EventRace withOverlayUrl(String url) {
            return new EventRace(race, title, url, graphics);
        }

        public EventRace withGraphics(List<EventGraphic> replaced) {
            return new EventRace(race, title, overlayUrl, replaced);
        }
    }

    public record EventGraphic(String name, String url) { }
}
