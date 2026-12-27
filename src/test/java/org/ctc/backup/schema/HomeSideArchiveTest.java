package org.ctc.backup.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HomeSideArchiveTest {

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void givenOlderArchive_whenNormalizing_thenNoSideIsSetByHand() {
        // given
        var claimed = json.createObjectNode().put("manualTeam2Home", true);

        // when / then
        assertThat(HomeSideArchive.normalize(37, "playoff_matchups", json.createObjectNode()).get("manualTeam2Home").isNull()).isTrue();
        assertThat(HomeSideArchive.normalize(37, "playoff_matchups", claimed).get("manualTeam2Home").isNull()).isTrue();
        assertThat(HomeSideArchive.normalize(37, "races", claimed)).isSameAs(claimed);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"manualTeam2Home\":null}", "{\"manualTeam2Home\":true}", "{\"manualTeam2Home\":false}"})
    void givenCurrentArchive_whenNormalizing_thenKeepTheSide(String row) throws Exception {
        // given
        var stored = json.readTree(row);

        // when / then
        assertThat(HomeSideArchive.normalize(39, "playoff_matchups", stored)).isSameAs(stored);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"manualTeam2Home\":\"yes\"}", "{\"manualTeam2Home\":1}"})
    void givenCurrentArchiveWithoutAValidSide_whenNormalizing_thenRejected(String row) throws Exception {
        // given
        var stored = json.readTree(row);

        // when / then
        assertThatThrownBy(() -> HomeSideArchive.normalize(39, "playoff_matchups", stored)).isInstanceOf(IllegalArgumentException.class);
    }
}
