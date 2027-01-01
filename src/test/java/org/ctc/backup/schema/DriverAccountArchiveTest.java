package org.ctc.backup.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DriverAccountArchiveTest {

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void given44Archive_whenNormalizing_thenTheDriverHasNoMark() {
        // when
        var driver = DriverAccountArchive.normalize(44, "drivers", json.createObjectNode());

        // then
        assertThat(driver.get("notOnDiscord").booleanValue()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"notOnDiscord\":null}", "{\"notOnDiscord\":\"false\"}", "{\"notOnDiscord\":0}"})
    void given45Archive_whenTheMarkIsMissingOrNoBoolean_thenRefuse(String row) throws Exception {
        // given
        var stored = json.readTree(row);

        // when / then
        assertThatThrownBy(() -> DriverAccountArchive.normalize(45, "drivers", stored))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Invalid Discord mark of a driver");
    }

    @Test
    void givenOtherTable_whenNormalizing_thenSameRow() {
        // given
        var row = json.createObjectNode();

        // when / then
        assertThat(DriverAccountArchive.normalize(44, "teams", row)).isSameAs(row);
    }
}
