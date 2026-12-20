package org.ctc.racecast.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** {@code POST /v1/live}: the fields of racecast's live state this service reads; every other field is ignored. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LiveState(Integer v, String ref, String race, String mode, List<Row> entries, Lap fastest) {

    public LiveState {
        entries = entries == null ? null : List.copyOf(entries);
    }

    /** {@code gamePos} is the game's own position, which older racecast versions do not send. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Row(Integer pos, String entry, String driver, @JsonProperty("game_pos") Integer gamePos, String status) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Lap(String entry, String driver) { }
}
