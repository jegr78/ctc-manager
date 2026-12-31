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

class RosterRequestBackupValidatorTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SEASON = id(1), TEAM = id(2), DRIVER = id(3), UNKNOWN = id(4), BATCH = id(5);
    private static final String MEMBER = "123456789012345678";

    static Stream<Arguments> validRows() {
        return Stream.of(
                row("new driver", row -> { }),
                row("longest texts", row -> row.put("psnId", "P".repeat(16)).put("displayName", "N".repeat(64))),
                row("no display name", row -> row.putNull("displayName")),
                row("known driver", row -> row.put("driver", DRIVER).putNull("psnId")),
                row("new driver linked to an existing one", row -> row.put("driver", DRIVER)),
                row("removal", row -> row.put("kind", "REMOVE").put("driver", DRIVER).putNull("psnId")),
                row("return", row -> row.put("kind", "BRING_BACK").put("driver", DRIVER).putNull("psnId")),
                row("rename", row -> row.put("kind", "RENAME").put("driver", DRIVER)),
                row("approval", row -> decide(row, "APPROVED", "Private admin")),
                row("closing", row -> decide(row, "CLOSED", "Private admin")),
                row("withdrawal", row -> decide(row, "WITHDRAWN", MEMBER)),
                row("rejection", row -> decide(row, "REJECTED", "Private admin").put("reason", "R".repeat(300))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validRows")
    void givenValidRequest_whenAccepting_thenItPasses(String name, Consumer<ObjectNode> change) {
        // given
        var row = request(10, 0);
        change.accept(row);

        // when / then
        assertThatCode(() -> validator().accept("roster_requests", row)).doesNotThrowAnyException();
    }

    static Stream<Arguments> invalidRows() {
        return Stream.of(
                row("id", row -> row.remove("id")),
                row("appears twice", row -> row.put("id", id(10))),
                row("season", row -> row.put("season", UNKNOWN)),
                row("season", row -> row.remove("season")),
                row("team", row -> row.put("team", UNKNOWN)),
                row("team", row -> row.put("team", "Private")),
                row("driver", row -> row.put("driver", UNKNOWN)),
                row("driver", row -> row.put("driver", "Private")),
                row("kind", row -> row.put("kind", "Private")),
                row("kind", row -> row.remove("kind")),
                row("status", row -> row.put("status", "Private")),
                row("driver or a psnId", row -> row.putNull("psnId")),
                row("driver", row -> row.put("kind", "REMOVE").putNull("psnId")),
                row("psnId", row -> row.put("kind", "REMOVE").put("driver", DRIVER)),
                row("driver", row -> row.put("kind", "BRING_BACK").putNull("psnId")),
                row("psnId", row -> row.put("kind", "BRING_BACK").put("driver", DRIVER)),
                row("driver", row -> row.put("kind", "RENAME")),
                row("psnId", row -> row.put("kind", "RENAME").put("driver", DRIVER).putNull("psnId")),
                row("psnId", row -> row.put("psnId", "Pr")),
                row("psnId", row -> row.put("psnId", "Private".repeat(3))),
                row("psnId", row -> row.put("psnId", " Private")),
                row("psnId", row -> row.put("psnId", 12345)),
                row("displayName", row -> row.put("displayName", "Private".repeat(10))),
                row("displayName", row -> row.put("displayName", 5)),
                row("batchId", row -> row.put("batchId", "Private")),
                row("position", row -> row.put("position", -1)),
                row("position", row -> row.put("position", "1")),
                row("position", row -> row.remove("position")),
                row("repeats a position", row -> row.put("position", 0)),
                row("channelId", row -> row.put("channelId", "Private")),
                row("channelId", row -> row.remove("channelId")),
                row("submittedBy", row -> row.put("submittedBy", "Private")),
                row("submittedAt", row -> row.remove("submittedAt")),
                row("submittedAt", row -> row.put("submittedAt", "Private")),
                row("submittedAt", row -> row.put("submittedAt", "2100-01-01T10:00:00Z")),
                row("open", row -> row.put("decidedBy", "Private admin")),
                row("open", row -> row.put("decidedAt", "2027-01-06T10:00:00Z")),
                row("open", row -> row.put("reason", "Private reason")),
                row("decidedAt", row -> decide(row, "APPROVED", "Private admin").putNull("decidedAt")),
                row("decidedAt", row -> decide(row, "WITHDRAWN", MEMBER).putNull("decidedAt")),
                row("decidedAt", row -> decide(row, "CLOSED", "Private admin").put("decidedAt", "2019-12-31T10:00:00Z")),
                row("decidedBy", row -> decide(row, "APPROVED", " ")),
                row("decidedBy", row -> decide(row, "CLOSED", null)),
                row("decidedBy", row -> decide(row, "APPROVED", "Private".repeat(19))),
                row("decidedBy", row -> decide(row, "WITHDRAWN", "Private admin")),
                row("reason", row -> decide(row, "REJECTED", "Private admin")),
                row("reason", row -> decide(row, "REJECTED", "Private admin").put("reason", " ")),
                row("reason", row -> decide(row, "REJECTED", "Private admin").put("reason", "R".repeat(301))),
                row("reason", row -> decide(row, "APPROVED", "Private admin").put("reason", "Private reason")),
                row("createdAt", row -> row.remove("createdAt")),
                row("updatedAt", row -> row.put("updatedAt", "Private")));
    }

    @ParameterizedTest(name = "{0} {index}")
    @MethodSource("invalidRows")
    void givenInvalidRequest_whenAccepting_thenRefusedByFieldWithoutItsValue(String problem, Consumer<ObjectNode> change) {
        // given
        var validator = validator();
        validator.accept("roster_requests", request(10, 0));
        var row = request(11, 1);
        change.accept(row);

        // when / then
        assertThatThrownBy(() -> validator.accept("roster_requests", row)).isInstanceOfSatisfying(IllegalArgumentException.class,
                refused -> assertThat(refused.getMessage()).contains(problem).doesNotContain("Private"));
    }

    @Test
    void givenSamePositionInAnotherBatch_whenAccepting_thenItPasses() {
        // given
        var validator = validator();
        validator.accept("roster_requests", request(10, 0));

        // when / then
        assertThatCode(() -> validator.accept("roster_requests", request(11, 0).put("batchId", id(6)))).doesNotThrowAnyException();
    }

    @Test
    void givenOlderSchema_whenAcceptingARequest_thenRefused() {
        // when / then
        assertThatThrownBy(() -> new RosterRequestBackupValidator(43).accept("roster_requests", request(10, 0)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("backup schema 44");
    }

    @Test
    void givenTeamManagerRole_whenAcceptingTheConfiguration_thenOnlyAnIdFromSchema44OnPasses() {
        // given
        var none = JSON.createObjectNode().putNull("teamManagerRoleId");
        var role = JSON.createObjectNode().put("teamManagerRoleId", MEMBER);

        // when / then
        assertThatCode(() -> {
            new RosterRequestBackupValidator(43).accept("discord_global_config", JSON.createObjectNode());
            new RosterRequestBackupValidator(43).accept("discord_global_config", none);
            new RosterRequestBackupValidator(44).accept("discord_global_config", none);
            new RosterRequestBackupValidator(44).accept("discord_global_config", role);
        }).doesNotThrowAnyException();
        assertThatThrownBy(() -> new RosterRequestBackupValidator(43).accept("discord_global_config", role))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("backup schema 44");
        for (String invalid : new String[] {"", "Private"}) {
            assertThatThrownBy(() -> new RosterRequestBackupValidator(44)
                    .accept("discord_global_config", JSON.createObjectNode().put("teamManagerRoleId", invalid)))
                    .isInstanceOf(IllegalArgumentException.class).hasMessage("Invalid Team Manager role ID");
        }
    }

    private static RosterRequestBackupValidator validator() {
        var validator = new RosterRequestBackupValidator(44);
        validator.accept("seasons", JSON.createObjectNode().put("id", SEASON));
        validator.accept("teams", JSON.createObjectNode().put("id", TEAM));
        validator.accept("drivers", JSON.createObjectNode().put("id", DRIVER));
        return validator;
    }

    private static ObjectNode request(int number, int position) {
        return JSON.createObjectNode().put("id", id(number)).put("season", SEASON).put("team", TEAM).put("kind", "ADD").putNull("driver")
                .put("psnId", "Private_1").put("displayName", "Private name").put("batchId", BATCH).put("position", position)
                .put("channelId", "223456789012345678").put("submittedBy", MEMBER).put("submittedAt", "2027-01-05T10:00:00Z")
                .put("status", "OPEN").putNull("decidedBy").putNull("decidedAt").putNull("reason")
                .put("createdAt", "2027-01-05T10:00:00").put("updatedAt", "2027-01-05T10:00:00");
    }

    private static ObjectNode decide(ObjectNode row, String status, String by) {
        return row.put("status", status).put("decidedBy", by).put("decidedAt", "2027-01-06T10:00:00Z");
    }

    private static Arguments row(String name, Consumer<ObjectNode> change) {
        return Arguments.of(name, change);
    }

    private static String id(int number) {
        return new UUID(0, number).toString();
    }
}
