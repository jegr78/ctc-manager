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

class CommunityLinkBackupValidatorTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void givenValidLinks_whenAccepting_thenEveryRowPasses() {
        // given
        var validator = new CommunityLinkBackupValidator(42);

        // when / then
        assertThatCode(() -> {
            validator.accept("community_links", row(1));
            validator.accept("community_links", row(2));
            validator.accept("teams", JSON.createObjectNode());
        }).doesNotThrowAnyException();
    }

    @Test
    void givenOlderSchema_whenAcceptingALink_thenRejected() {
        // when / then
        assertThatThrownBy(() -> new CommunityLinkBackupValidator(41).accept("community_links", row(1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("backup schema 42");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidRows")
    void givenInvalidLink_whenAccepting_thenRejectedByIdWithoutItsText(String problem, Consumer<ObjectNode> change) {
        // given
        var validator = new CommunityLinkBackupValidator(42);
        validator.accept("community_links", row(1));
        var row = row(2);
        change.accept(row);

        // when / then
        assertThatThrownBy(() -> validator.accept("community_links", row)).isInstanceOfSatisfying(IllegalArgumentException.class,
                refused -> assertThat(refused.getMessage()).contains(problem).doesNotContain("Private"));
    }

    static Stream<Arguments> invalidRows() {
        return Stream.of(
                invalid("id", row -> row.remove("id")),
                invalid("twice", row -> row.set("id", row(1).get("id"))),
                invalid("name", row -> row.putNull("name")),
                invalid("name", row -> row.put("name", "Private".repeat(12))),
                invalid("name", row -> row.put("name", " Private")),
                invalid("url", row -> row.put("url", 5)),
                invalid("url", row -> row.put("url", "javascript:Private")),
                invalid("url", row -> row.put("url", "https://Private:x@example.test/")),
                invalid("url", row -> row.put("url", "https://example.test/Private\u00E4")),
                invalid("repeats an address", row -> row.put("url", "https://EXAMPLE.test/1")),
                invalid("sortIndex", row -> row.put("sortIndex", "1")),
                invalid("sortIndex", row -> row.remove("sortIndex")),
                invalid("sortIndex", row -> row.put("sortIndex", -1)),
                invalid("sortIndex", row -> row.put("sortIndex", 100_001)),
                invalid("name", row -> row.put("name", "\u200B")),
                invalid("createdAt", row -> row.remove("createdAt")),
                invalid("updatedAt", row -> row.put("updatedAt", "Private")));
    }

    private static Arguments invalid(String problem, Consumer<ObjectNode> change) {
        return Arguments.of(problem, change);
    }

    private static ObjectNode row(int number) {
        return JSON.createObjectNode().put("id", new UUID(0, number).toString()).put("name", "Private " + number).put("url", "https://example.test/" + number)
                .put("sortIndex", number).put("createdAt", "2027-01-05T10:00:00").put("updatedAt", "2027-01-05T10:00:00");
    }
}
