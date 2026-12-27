package org.ctc.backup.schema;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BackupRowBudgetTest {
    private static final int LARGE_LEAGUE = 30_000;
    private final ObjectMapper json = new ObjectMapper();
    private final String day = UUID.randomUUID().toString(), match = UUID.randomUUID().toString();
    private final String home = UUID.randomUUID().toString(), away = UUID.randomUUID().toString();

    @Test
    void givenManyResultsWithoutDisqualification_whenReading_thenStayWithinTheRowBudget() {
        // given
        var validator = new DisqualificationBackupValidator(BackupSchema.SCHEMA_VERSION);
        // when / then
        assertThatCode(() -> {
            for (int i = 0; i < LARGE_LEAGUE; i++) {
                validator.accept("race_results", row(i).put("race", match).put("driver", home).put("position", 1).put("disqualified", false)
                        .put("pointsRace", 1).put("pointsQuali", 0).put("pointsFl", 0).put("pointsTotal", 1));
            }
        }).as("a result counts as one row").doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"penalties", "disqualifications", "incidents", "walkovers", "pick windows"})
    void givenManyPairings_whenReading_thenStayWithinTheRowBudget(String kind) {
        // given
        var accept = validator(kind);
        // when / then
        assertThatCode(() -> {
            for (int i = 0; i < LARGE_LEAGUE; i++) {
                accept.accept("matches", row(i).put("matchday", day).put("homeTeam", home).put("awayTeam", away)
                        .put("bye", false).put("walkoverTeam", home));
                accept.accept("races", row(i).put("matchday", day).put("match", match).putNull("playoffMatchup")
                        .putNull("homeTeamOverride").putNull("awayTeamOverride"));
            }
        }).as("a pairing and its race count as two rows").doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"penalties", "disqualifications", "incidents", "pick windows", "picks"})
    void givenMoreThan100000Rows_whenReading_thenRejectBeforeUnboundedRetention(String kind) {
        // given
        var accept = validator(kind);
        for (int i = 0; i < 100_000; i++) accept.accept("season_phases", row(i).put("season", home));
        // when / then
        assertThatThrownBy(() -> accept.accept("season_phases", row(100_000).put("season", home)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("budget");
    }

    @Test
    void givenManySignupPeople_whenReading_thenCountOneRowPerPersonAndRejectAboveTheBudget() {
        // given
        var validator = new SignupBackupValidator(BackupSchema.SCHEMA_VERSION, Set.of(), Instant.EPOCH);
        for (int team = 0; team < 500; team++) {
            validator.accept("season_teams", json.createObjectNode().put("id", new UUID(1, team).toString()).put("season", home));
        }
        // when / then
        assertThatCode(() -> {
            for (int i = 0; i < 99_500; i++) validator.accept("season_team_people", seasonTeamPerson(i));
        }).as("a person counts as one row").doesNotThrowAnyException();
        assertThatThrownBy(() -> validator.accept("season_team_people", seasonTeamPerson(99_500)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("budget");
    }

    private ObjectNode seasonTeamPerson(int number) {
        return row(number).put("seasonTeam", new UUID(1, number / 200).toString()).put("sortIndex", number % 200).put("role", "MANAGER")
                .put("name", "Test Person").put("discordUserId", "123456789012345678")
                .put("createdAt", "2027-01-05T10:00:00").put("updatedAt", "2027-01-05T10:00:00");
    }

    private static BiConsumer<String, JsonNode> validator(String kind) {
        int version = BackupSchema.SCHEMA_VERSION;
        return switch (kind) {
            case "penalties" -> new RacePenaltyBackupValidator(version)::accept;
            case "disqualifications" -> new DisqualificationBackupValidator(version)::accept;
            case "incidents" -> new IncidentBackupValidator(version)::accept;
            case "walkovers" -> new MatchWalkoverBackupValidator()::accept;
            case "pick windows" -> new PickWindowBackupValidator()::accept;
            case "picks" -> new PickBackupValidator(version)::accept;
            default -> throw new AssertionError(kind);
        };
    }

    private ObjectNode row(int number) { return json.createObjectNode().put("id", new UUID(0, number).toString()); }
}
