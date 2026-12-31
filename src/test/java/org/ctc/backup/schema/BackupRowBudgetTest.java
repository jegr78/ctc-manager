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

    @ParameterizedTest
    @ValueSource(strings = {"team_signup_people", "season_team_people"})
    void givenMorePeopleThanTheRowBudget_whenReading_thenAcceptThemAndRefuseADuplicate(String table) {
        // given
        var validator = new SignupBackupValidator(BackupSchema.SCHEMA_VERSION, Set.of(), Instant.EPOCH);
        validator.accept("seasons", json.createObjectNode().put("id", home).put("signupOpen", false));
        for (int owner = 0; owner < 600; owner++) {
            var row = json.createObjectNode().put("id", new UUID(1, owner).toString()).put("season", home);
            validator.accept("season_teams", row);
            validator.accept("team_signups", timed(row.deepCopy()).put("status", "REJECTED").put("name", "Test Team").put("shortName", "TST")
                    .put("submittedAt", "2027-01-05T10:00:00Z").put("decidedAt", "2027-01-06T10:00:00Z"));
        }
        // when / then
        assertThatCode(() -> {
            for (int i = 0; i < 120_000; i++) validator.accept(table, person(i));
        }).as("every person the app can store").doesNotThrowAnyException();
        assertThatThrownBy(() -> validator.accept(table, person(119_999)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("position");
    }

    @Test
    void givenMoreThan100000SeasonTeams_whenReadingForSignups_thenRejectBeforeUnboundedRetention() {
        // given
        var validator = new SignupBackupValidator(BackupSchema.SCHEMA_VERSION, Set.of(), Instant.EPOCH);
        for (int i = 0; i < 100_000; i++) validator.accept("season_teams", row(i).put("season", home));
        // when / then
        assertThatThrownBy(() -> validator.accept("season_teams", row(100_000).put("season", home)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("budget");
    }

    @Test
    void givenMoreThan100000Races_whenReadingForRecordedIncidents_thenRejectBeforeUnboundedRetention() {
        // given
        var validator = new RecordedIncidentBackupValidator(BackupSchema.SCHEMA_VERSION);
        for (int i = 0; i < 100_000; i++) validator.accept("races", row(i));
        // when / then
        assertThatThrownBy(() -> validator.accept("races", row(100_000)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("budget");
    }

    @Test
    void givenMoreThan100000CommunityLinks_whenReading_thenRejectBeforeUnboundedRetention() {
        // given
        var validator = new CommunityLinkBackupValidator(BackupSchema.SCHEMA_VERSION);
        for (int i = 0; i < 100_000; i++) validator.accept("community_links", link(i));
        // when / then
        assertThatThrownBy(() -> validator.accept("community_links", link(100_000)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("budget");
    }

    @Test
    void givenMoreThan100000RosterRequests_whenReading_thenCountOnePerRowAndRejectBeforeUnboundedRetention() {
        // given
        var validator = new RosterRequestBackupValidator(BackupSchema.ROSTER_REQUESTS_VERSION);
        for (String table : new String[] {"seasons", "teams", "drivers"}) validator.accept(table, json.createObjectNode().put("id", home));
        for (int i = 0; i < 99_997; i++) validator.accept("roster_requests", rosterRequest(i));
        // when / then
        assertThatThrownBy(() -> validator.accept("roster_requests", rosterRequest(99_997)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("budget");
    }

    private ObjectNode rosterRequest(int number) {
        return timed(row(number)).put("season", home).put("team", home).put("driver", home).put("kind", "RENAME").put("psnId", "P".repeat(16))
                .put("displayName", "N".repeat(64)).put("batchId", new UUID(2, number / 20).toString()).put("position", number % 20)
                .put("channelId", "123456789012345678").put("submittedBy", "123456789012345678").put("submittedAt", "2027-01-05T10:00:00Z")
                .put("status", "REJECTED").put("decidedBy", "A".repeat(128)).put("decidedAt", "2027-01-06T10:00:00Z").put("reason", "R".repeat(300));
    }

    private ObjectNode link(int number) {
        return timed(row(number)).put("name", "Test").put("url", "https://example.test/" + number).put("sortIndex", number);
    }

    private ObjectNode person(int number) {
        String owner = new UUID(1, number / 200).toString();
        return timed(row(number)).put("seasonTeam", owner).put("signup", owner).put("sortIndex", number % 200).put("role", "MANAGER")
                .put("name", "Test Person").put("discordUserId", "123456789012345678");
    }

    private static ObjectNode timed(ObjectNode row) {
        return row.put("createdAt", "2027-01-05T10:00:00").put("updatedAt", "2027-01-05T10:00:00");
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
