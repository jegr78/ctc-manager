package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RaceOutcomeArchiveTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void givenOlderArchive_whenNormalizing_thenEveryResultFinished() {
        // given
        var row = JSON.createObjectNode().put("position", 3);

        // when
        var normalized = RaceOutcomeArchive.normalize(34, "race_results", row);

        // then
        assertThat(normalized.path("outcome").asText()).isEqualTo("FINISHED");
        assertThat(normalized.path("dnfWithoutPoints").isBoolean() && normalized.path("dsqKeepsPoints").isBoolean()).isTrue();
        assertThat(row.has("outcome")).isFalse();
    }

    @Test
    void givenCurrentArchive_whenRowIsValid_thenItStaysUnchanged() {
        // given
        var row = dns();

        // when / then
        assertThat(RaceOutcomeArchive.normalize(35, "race_results", row)).isSameAs(row);
    }

    static Stream<Arguments> invalidRows() {
        return Stream.of(invalid("missing outcome", row -> row.remove("outcome")), invalid("DSQ is stored apart", row -> row.put("outcome", "DSQ")),
                invalid("untyped flag", row -> row.put("dnfWithoutPoints", "true")), invalid("DNF flag on a DNS", row -> row.put("dnfWithoutPoints", true)),
                invalid("DSQ flag without a DSQ", row -> row.put("dsqKeepsPoints", true)), invalid("DNS with a position", row -> row.put("position", 4)),
                invalid("DNS with points", row -> row.put("pointsTotal", 1)), invalid("DNS with a DSQ", row -> row.put("disqualified", true)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidRows")
    void givenInvalidRow_whenNormalizing_thenRejected(String name, Consumer<ObjectNode> change) {
        // given
        var row = dns();
        change.accept(row);

        // when / then
        assertThatThrownBy(() -> RaceOutcomeArchive.normalize(35, "race_results", row)).as(name).isInstanceOf(IllegalArgumentException.class);
    }

    private static Arguments invalid(String name, Consumer<ObjectNode> change) { return Arguments.of(name, change); }

    private static ObjectNode dns() {
        return JSON.createObjectNode().put("outcome", "DNS").put("dnfWithoutPoints", false).put("dsqKeepsPoints", false).put("disqualified", false).put("fastestLap", false)
                .put("position", 0).put("qualiPosition", 0).put("pointsRace", 0).put("pointsQuali", 0).put("pointsFl", 0).put("pointsTotal", 0);
    }
}
