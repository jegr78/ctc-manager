package org.ctc.backup.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.ctc.domain.model.RaceDistanceUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RaceDistanceArchiveTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void givenOlderSeason_whenNormalize_thenItRacesByLaps() throws Exception {
        var normalized = RaceDistanceArchive.normalize(32, "seasons", mapper.readTree("{\"id\": \"1\"}"));
        assertThat(RaceDistanceArchive.unit(normalized)).isEqualTo(RaceDistanceUnit.LAPS);
    }

    @Test
    void givenCurrentSeasonInMinutes_whenNormalize_thenKept() throws Exception {
        var row = mapper.readTree("{\"raceDistanceUnit\": \"MINUTES\"}");
        assertThat(RaceDistanceArchive.normalize(33, "seasons", row)).isEqualTo(row);
        assertThat(RaceDistanceArchive.unit(row)).isEqualTo(RaceDistanceUnit.MINUTES);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '\'', textBlock = """
            32 | {"raceDistanceUnit": "MINUTES"}
            33 | {}
            33 | {"raceDistanceUnit": null}
            33 | {"raceDistanceUnit": "HOURS"}
            33 | {"raceDistanceUnit": 1}
            """)
    void givenInvalidUnit_whenNormalize_thenRejected(int version, String json) throws Exception {
        var row = mapper.readTree(json);
        assertThatThrownBy(() -> RaceDistanceArchive.normalize(version, "seasons", row)).isInstanceOf(IllegalArgumentException.class);
    }
}
