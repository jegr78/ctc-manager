package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HomeSelectionArchiveTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void givenOlderArchive_whenNormalizing_thenTheSeasonLimitsSelections() {
        // given
        var row = json.createObjectNode();

        // when
        var normalized = HomeSelectionArchive.normalize(35, "seasons", row);

        // then
        assertThat(normalized.path("homeSelectionsOnce").asBoolean()).isTrue();
        assertThat(row.has("homeSelectionsOnce")).isFalse();
    }

    @Test
    void givenCurrentArchive_whenNormalizing_thenKeepABooleanAndRejectAnythingElse() {
        // given
        var valid = json.createObjectNode().put("homeSelectionsOnce", false);
        var invalid = json.createObjectNode().put("homeSelectionsOnce", "false");

        // when / then
        assertThat(HomeSelectionArchive.normalize(36, "seasons", valid)).isSameAs(valid);
        assertThatThrownBy(() -> HomeSelectionArchive.normalize(36, "seasons", invalid)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> HomeSelectionArchive.normalize(36, "seasons", json.createObjectNode())).isInstanceOf(IllegalArgumentException.class);
    }
}
