package org.ctc.backup.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class RecordedIncidentBackupValidatorTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String RACE = UUID.randomUUID().toString();
    private static final String TEAM = UUID.randomUUID().toString();

    @Test
    void givenOpenAndDecidedIncident_whenAccepting_thenBothAreValid() {
        // given
        var validator = validator(40);

        // when / then
        assertThatCode(() -> {
            validator.accept("recorded_incidents", row(1));
            validator.accept("recorded_incidents", row(2).put("reportingTeam", TEAM).put("decision", "Private verdict").put("decisionDate", "2025-03-01")
                    .put("evidenceLinks", "https://example.test/a").put("sourceUrl", "https://example.test/s").put("externalReference", "https://example.test/s"));
        }).doesNotThrowAnyException();
    }

    @Test
    void givenOlderSchema_whenAcceptingAnIncident_thenRejected() {
        // when / then
        assertThatThrownBy(() -> validator(39).accept("recorded_incidents", row(1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("backup schema 40");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidRows")
    void givenInvalidIncident_whenAccepting_thenRejectedByIdWithoutItsText(String problem, Consumer<ObjectNode> change) {
        // given
        var validator = validator(40);
        validator.accept("recorded_incidents", row(1).put("externalReference", "https://example.test/ONE"));
        var row = row(2);
        change.accept(row);

        // when / then
        assertThatThrownBy(() -> validator.accept("recorded_incidents", row)).isInstanceOfSatisfying(IllegalArgumentException.class,
                refused -> assertThat(refused.getMessage()).contains(problem).doesNotContain("Private"));
    }

    static Stream<Arguments> invalidRows() {
        return Stream.of(
                invalid("race", row -> row.put("race", UUID.randomUUID().toString())),
                invalid("race", row -> row.remove("race")),
                invalid("team", row -> row.put("reportingTeam", UUID.randomUUID().toString())),
                invalid("number", row -> row.put("caseNumber", 0)),
                invalid("number", row -> row.put("caseNumber", 1)),
                invalid("number", row -> row.put("caseNumber", "2")),
                invalid("description", row -> row.putNull("description")),
                invalid("analysis", row -> row.put("analysis", "Private".repeat(600))),
                invalid("decision", row -> row.put("decision", " ")),
                invalid("decision", row -> row.put("decision", "\u0001")),
                invalid("location", row -> row.put("location", "x".repeat(200) + "   ")),
                invalid("description", row -> row.put("description", "Private\r\nreport")),
                invalid("number", row -> row.put("caseNumber", 10_000)),
                invalid("decisionDate", row -> row.put("decisionDate", "2025-03-01")),
                invalid("decision date", row -> row.put("decision", "Private").put("decisionDate", "Private")),
                invalid("evidenceLinks", row -> row.put("evidenceLinks", "javascript:Private")),
                invalid("sourceUrl", row -> row.put("sourceUrl", "http://example.test/Private")),
                invalid("repeats a reference", row -> row.put("externalReference", "https://example.test/one")),
                invalid("invalid reference", row -> row.put("externalReference", "Private reference")),
                invalid("createdAt", row -> row.remove("createdAt")));
    }

    private static Arguments invalid(String problem, Consumer<ObjectNode> change) {
        return Arguments.of(problem, change);
    }

    private static RecordedIncidentBackupValidator validator(int version) {
        var validator = new RecordedIncidentBackupValidator(version);
        validator.accept("teams", JSON.createObjectNode().put("id", TEAM));
        validator.accept("races", JSON.createObjectNode().put("id", RACE));
        return validator;
    }

    private static ObjectNode row(int number) {
        return JSON.createObjectNode().put("id", UUID.randomUUID().toString()).put("race", RACE).put("caseNumber", number)
                .put("description", "Private report").put("createdAt", "2025-03-01T10:00:00").put("updatedAt", "2025-03-01T10:00:00");
    }
}
