package org.ctc.racecast.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;

/** {@code POST /v1/live}: the fields of racecast's live state this service reads; every other field is ignored. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LiveState(Integer v, String ref, String race, String mode, List<Row> entries, Lap fastest) {

    public LiveState {
        entries = entries == null ? null : List.copyOf(entries);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Row(Integer pos, String entry, String driver) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Lap(String entry, String driver) { }
}
