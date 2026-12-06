package org.ctc.racecast.api;

import java.util.Map;

/** The answer to {@code POST /v1/live}: widget id to its current value. */
public record WidgetValues(int v, Map<String, WidgetValue> widgets) {

    public WidgetValues {
        widgets = Map.copyOf(widgets);
    }
}
