package org.ctc.backup.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PlacementBracketArchiveTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void givenOldRowsWithoutAndNewRowsWithPlacements_whenNormalize_thenKept() throws Exception {
        // given
        var old = mapper.readTree("{\"id\": \"1\"}");
        var round = mapper.readTree("{\"bestPlace\": 5}");
        var matchup = mapper.readTree("{\"loserNextMatchup\": \"2\"}");

        // when / then
        assertThat(PlacementBracketArchive.normalize(31, "playoff_rounds", old)).isEqualTo(old);
        assertThat(PlacementBracketArchive.normalize(31, "playoff_matchups", old)).isEqualTo(old);
        assertThat(PlacementBracketArchive.normalize(32, "playoff_rounds", round)).isEqualTo(round);
        assertThat(PlacementBracketArchive.normalize(32, "playoff_matchups", matchup)).isEqualTo(matchup);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "31 | playoff_rounds | {\"bestPlace\": 3}",
            "31 | playoff_matchups | {\"loserNextMatchup\": \"2\"}",
            "32 | playoff_rounds | {}",
            "32 | playoff_rounds | {\"bestPlace\": 0}",
            "32 | playoff_rounds | {\"bestPlace\": \"5\"}"})
    void givenUndeclaredOrInvalidPlacement_whenNormalize_thenRejected(int version, String table, String json) throws Exception {
        // given
        var row = mapper.readTree(json);

        // when / then
        assertThatThrownBy(() -> PlacementBracketArchive.normalize(version, table, row)).isInstanceOf(IllegalArgumentException.class);
    }
}
