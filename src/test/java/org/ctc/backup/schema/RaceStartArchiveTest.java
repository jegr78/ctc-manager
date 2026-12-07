package org.ctc.backup.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class RaceStartArchiveTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @ParameterizedTest
    @CsvSource({
            "2026-01-10T20:00:00,2026-01-10T20:00:00Z",
            "2026-07-01T20:30:00,2026-07-01T19:30:00Z",
            "2026-03-29T01:30:00,2026-03-29T01:30:00Z",
            "2026-10-25T01:30:00,2026-10-25T00:30:00Z"})
    void givenSchema28LondonWallTime_whenNormalize_thenUtcInstant(String london, String utc) {
        // given
        ObjectNode row = mapper.createObjectNode().put("dateTime", london);

        // when
        var normalized = RaceStartArchive.normalize(28, "races", row);

        // then
        assertThat(normalized.get("dateTime").asText()).as("London %s", london).isEqualTo(utc);
        assertThat(row.get("dateTime").asText()).as("the input row stays untouched").isEqualTo(london);
    }

    @Test
    void givenSchema28WithoutStart_whenNormalize_thenNull() {
        // when
        var normalized = RaceStartArchive.normalize(28, "races", mapper.createObjectNode());

        // then
        assertThat(normalized.get("dateTime").isNull()).isTrue();
    }

    @Test
    void givenSchema28StartWithOffset_whenNormalize_thenRejected() {
        // given
        ObjectNode row = mapper.createObjectNode().put("dateTime", "2026-07-01T19:30:00Z");

        // when / then
        assertThatThrownBy(() -> RaceStartArchive.normalize(28, "races", row))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Invalid race start");
    }

    @Test
    void givenSchema29Instant_whenNormalize_thenKept() {
        // given
        ObjectNode row = mapper.createObjectNode().put("dateTime", "2026-07-01T19:30:00Z");

        // when
        var normalized = RaceStartArchive.normalize(29, "races", row);

        // then
        assertThat(normalized.get("dateTime").asText()).isEqualTo("2026-07-01T19:30:00Z");
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-07-01T19:30:00", "not-a-date"})
    void givenSchema29StartWithoutOffset_whenNormalize_thenRejected(String value) {
        // given
        ObjectNode row = mapper.createObjectNode().put("dateTime", value);

        // when / then
        assertThatThrownBy(() -> RaceStartArchive.normalize(29, "races", row))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Invalid race start");
    }

    @Test
    void givenAnotherTable_whenNormalize_thenUnchanged() {
        // given
        ObjectNode row = mapper.createObjectNode().put("dateTime", "2026-07-01T19:30:00");

        // when / then
        assertThat(RaceStartArchive.normalize(28, "matchdays", row)).isSameAs(row);
    }
}
