package org.ctc.backup.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BroadcastArchiveTest {

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void givenOlderArchive_whenNormalizing_thenMatchupsHaveNoBroadcast() {
        // given
        var claimed = json.createObjectNode().put("streamLink", "https://example.test/a").put("streamer", "Test");

        // when
        var matchup = BroadcastArchive.normalize(40, "playoff_matchups", claimed);

        // then
        assertThat(matchup.get("streamLink").isNull()).isTrue();
        assertThat(matchup.get("streamer").isNull()).isTrue();
        assertThat(BroadcastArchive.normalize(40, "matches", claimed)).as("matches had both fields before").isSameAs(claimed);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"streamLink\":null,\"streamer\":null}", "{\"streamLink\":\"see Discord\",\"streamer\":\"Test\"}"})
    void givenCurrentArchive_whenNormalizing_thenKeepTheStoredText(String row) throws Exception {
        // given
        var stored = json.readTree(row);

        // when / then
        assertThat(BroadcastArchive.normalize(41, "playoff_matchups", stored)).isSameAs(stored);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"streamLink\":null}", "{\"streamLink\":1,\"streamer\":null}", "{\"streamLink\":null,\"streamer\":true}"})
    void givenCurrentArchiveWithoutValidFields_whenNormalizing_thenRejected(String row) throws Exception {
        // given
        var stored = json.readTree(row);

        // when / then
        assertThatThrownBy(() -> BroadcastArchive.normalize(41, "playoff_matchups", stored)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void givenTextLongerThanItsColumn_whenNormalizing_thenRejected() {
        // given
        var row = json.createObjectNode().put("streamLink", "x".repeat(501)).putNull("streamer");

        // when / then
        assertThatThrownBy(() -> BroadcastArchive.normalize(41, "playoff_matchups", row)).hasMessageContaining("streamLink");
    }
}
