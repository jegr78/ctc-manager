package org.ctc.racecast.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** {@code POST /v1/result}: the fields of racecast's final classification this service keeps. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ResultBody(Integer v, String ref, String race, @JsonProperty("track_name") String trackName,
                         @JsonProperty("finished_at") String finishedAt, Lap fastest, List<Row> entries) {

    public ResultBody {
        entries = entries == null ? null : List.copyOf(entries);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Row(Integer pos, String entry, String driver, String team, Boolean finished, String status) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Lap(String entry) { }
}
