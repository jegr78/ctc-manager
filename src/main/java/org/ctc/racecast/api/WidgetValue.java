package org.ctc.racecast.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** The value of a {@code score} widget: labelled values, {@code provisional} while it may still change. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record WidgetValue(Boolean provisional, List<ScoreValue> values) {

    public WidgetValue {
        values = values == null ? null : List.copyOf(values);
    }

    public record ScoreValue(String label, String value) { }
}
