package org.ctc.backup.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RosterStateArchiveTest {

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void given42Archive_whenNormalizing_thenEverybodyIsInTheRoster() {
        // given
        var claimed = json.createObjectNode().put("inRoster", false);

        // when
        var driver = RosterStateArchive.normalize(42, "season_drivers", claimed);

        // then
        assertThat(driver.get("inRoster").booleanValue()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"inRoster\":null}", "{\"inRoster\":\"false\"}", "{\"inRoster\":0}"})
    void given43Archive_whenTheFlagIsMissingOrNoBoolean_thenRefuse(String row) throws Exception {
        // given
        var stored = json.readTree(row);

        // when / then
        assertThatThrownBy(() -> RosterStateArchive.normalize(43, "season_drivers", stored))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("roster");
    }

    @Test
    void givenOtherTable_whenNormalizing_thenSameRow() {
        // given
        var row = json.createObjectNode();

        // when / then
        assertThat(RosterStateArchive.normalize(42, "season_teams", row)).isSameAs(row);
    }
}
