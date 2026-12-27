package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotPlayedArchiveTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void givenOlderArchive_whenNormalizing_thenNoMatchIsMarked() {
        // when / then
        assertThat(NotPlayedArchive.normalize(36, "playoff_matchups", json.createObjectNode()).path("notPlayed").asBoolean(true)).isFalse();
    }

    @Test
    void givenCurrentArchive_whenNormalizing_thenKeepAValidMarkAndRequireTheField() {
        // given
        var valid = marked();

        // when / then
        assertThat(NotPlayedArchive.normalize(37, "playoff_matchups", valid)).isSameAs(valid);
        assertThatThrownBy(() -> NotPlayedArchive.normalize(37, "playoff_matchups", json.createObjectNode()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"winner\":\"a\"}", "{\"walkoverTeam\":\"a\"}", "{\"bye\":true}", "{\"team1\":null}", "{\"team2\":null}"})
    void givenMarkedMatchWithADecisionOrWithoutATeam_whenNormalizing_thenRejected(String contradiction) throws Exception {
        // given
        var row = marked();
        row.setAll((ObjectNode) json.readTree(contradiction));

        // when / then
        assertThatThrownBy(() -> NotPlayedArchive.normalize(37, "playoff_matchups", row)).isInstanceOf(IllegalArgumentException.class);
    }

    private ObjectNode marked() {
        return json.createObjectNode().put("notPlayed", true).put("team1", "a").put("team2", "b").put("bye", false);
    }
}
