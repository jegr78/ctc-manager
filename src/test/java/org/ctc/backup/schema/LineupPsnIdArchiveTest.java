package org.ctc.backup.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LineupPsnIdArchiveTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void givenRowsWithoutOrWithAValidPsnId_whenNormalize_thenKept() throws Exception {
        // given
        var old = mapper.readTree("{\"id\": \"1\"}");
        var empty = mapper.readTree("{\"psnId\": null}");
        var chosen = mapper.readTree("{\"psnId\": \"Former\"}");

        // when / then
        assertThat(LineupPsnIdArchive.normalize(30, "race_lineups", old)).isEqualTo(old);
        assertThat(LineupPsnIdArchive.normalize(31, "race_lineups", empty)).isEqualTo(empty);
        assertThat(LineupPsnIdArchive.normalize(31, "race_lineups", chosen)).isEqualTo(chosen);
    }

    @Test
    void givenSchema30RowWithPsnId_whenNormalize_thenRejected() throws Exception {
        // given
        var row = mapper.readTree("{\"psnId\": \"Former\"}");

        // when / then
        assertThatThrownBy(() -> LineupPsnIdArchive.normalize(30, "race_lineups", row))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("schema 31");
    }

    @ParameterizedTest
    @ValueSource(strings = {"5", "{}", "[]", "\" \"", "long"})
    void givenInvalidPsnId_whenNormalize_thenRejected(String value) throws Exception {
        // given
        var row = mapper.readTree("{\"psnId\": " + (value.equals("long") ? '"' + "x".repeat(256) + '"' : value) + "}");

        // when / then
        assertThatThrownBy(() -> LineupPsnIdArchive.normalize(31, "race_lineups", row))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Invalid lineup PSN ID");
    }
}
