package org.ctc.backup.schema;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class SignupBackupValidatorTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2027-01-10T12:00:00Z");
    private static final String PAST = "2027-01-10T12:00:00Z";
    private static final String FUTURE = "2027-01-10T12:00:01Z";
    private static final String SEASON = UUID.randomUUID().toString();
    private static final String OTHER_SEASON = UUID.randomUUID().toString();
    private static final String SEASON_TEAM = UUID.randomUUID().toString();
    private static final String OTHER_SEASON_TEAM = UUID.randomUUID().toString();
    private static final String SIGNUP = UUID.randomUUID().toString();
    private static final String LOGO = "/uploads/signups/" + SIGNUP + "/logo.png";
    private static final String USER_ID = "123456789012345678";
    private static final String PERSON = "Test Person";

    @Test
    void givenValidSignupsAndPeople_whenValidating_thenAccepted() {
        // given
        var validator = validator(38);

        // when / then
        assertThatCode(() -> {
            validator.accept("team_signups", signup().put("primaryColor", "#Ffdd00").put("internalReason", "Test line\nTest line"));
            validator.accept("team_signups", signup().put("id", UUID.randomUUID().toString()).put("status", "OPEN").putNull("logoUrl")
                    .putNull("decidedAt").putNull("seasonTeam"));
            for (int index = 0; index < 200; index++) validator.accept("team_signup_people", signupPerson().put("sortIndex", index));
            validator.accept("season_team_people", teamPerson());
            validator.accept("season_team_people", teamPerson().put("sortIndex", 1).putNull("discordUserId"));
            validator.accept("season_team_people", teamPerson().put("seasonTeam", OTHER_SEASON_TEAM));
            validator.accept("discord_global_config", JSON.createObjectNode().put("signupChannelId", USER_ID));
            validator.accept("discord_global_config", JSON.createObjectNode().putNull("signupChannelId"));
        }).doesNotThrowAnyException();
    }

    @Test
    void givenApprovedSignupWhoseTeamLeftTheSeason_whenValidating_thenAccepted() {
        // when / then
        assertThatCode(() -> validator(38).accept("team_signups", signup().putNull("seasonTeam"))).doesNotThrowAnyException();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidSignups")
    void givenInvalidSignup_whenValidating_thenRejected(String name, Consumer<ObjectNode> change) {
        // given
        var row = signup();
        change.accept(row);

        // when / then
        assertThatThrownBy(() -> validator(38).accept("team_signups", row)).as(name).isInstanceOf(IllegalArgumentException.class);
    }

    static Stream<Arguments> invalidSignups() {
        return Stream.of(
                invalid("no id", row -> row.remove("id")),
                invalid("unknown season", row -> row.put("season", UUID.randomUUID().toString())),
                invalid("no season", row -> row.putNull("season")),
                invalid("unknown season team", row -> row.put("seasonTeam", UUID.randomUUID().toString())),
                invalid("season team of another season", row -> row.put("seasonTeam", OTHER_SEASON_TEAM)),
                invalid("unknown status", row -> row.put("status", "WAITING")),
                invalid("no status", row -> row.remove("status")),
                invalid("approved without decision time", row -> row.putNull("decidedAt")),
                invalid("rejected without decision time", row -> row.put("status", "REJECTED").putNull("decidedAt")),
                invalid("blank name", row -> row.put("name", " ")),
                invalid("long name", row -> row.put("name", "x".repeat(101))),
                invalid("name with a line break", row -> row.put("name", "Test\nTeam")),
                invalid("name without letter or digit", row -> row.put("name", "---")),
                invalid("name that is no text", row -> row.put("name", 5)),
                invalid("no short name", row -> row.putNull("shortName")),
                invalid("long short name", row -> row.put("shortName", "x".repeat(11))),
                invalid("color name", row -> row.put("primaryColor", "yellow")),
                invalid("short color", row -> row.put("secondaryColor", "#fff")),
                invalid("empty color", row -> row.put("accentColor", "")),
                invalid("long reason", row -> row.put("internalReason", "x".repeat(501))),
                invalid("logo of another signup", row -> row.put("logoUrl", "/uploads/signups/" + OTHER_SEASON + "/logo.png")),
                invalid("logo outside the folder", row -> row.put("logoUrl", "/uploads/teams/logo.png")),
                invalid("logo path that leaves the folder", row -> row.put("logoUrl", "/uploads/signups/" + SIGNUP + "/../logo.png")),
                invalid("logo in a subfolder", row -> row.put("logoUrl", "/uploads/signups/" + SIGNUP + "/sub/logo.png")),
                invalid("logo without file", row -> row.put("logoUrl", "/uploads/signups/" + SIGNUP + "/missing.png")),
                invalid("no submission time", row -> row.remove("submittedAt")),
                invalid("implausible submission time", row -> row.put("submittedAt", "9999-01-01T00:00:00Z")),
                invalid("unreadable decision time", row -> row.put("decidedAt", "yesterday")),
                invalid("no timestamp", row -> row.remove("updatedAt")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidPeople")
    void givenInvalidPerson_whenValidating_thenRejectedWithoutTheName(String name, String table, Consumer<ObjectNode> change) {
        // given
        var row = "team_signup_people".equals(table) ? signupPerson() : teamPerson();
        change.accept(row);
        var validator = validator(38);
        validator.accept("team_signups", signup());

        // when / then
        assertThatThrownBy(() -> validator.accept(table, row)).as(name).isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining(PERSON);
    }

    static Stream<Arguments> invalidPeople() {
        Stream<Arguments> both = Stream.of("team_signup_people", "season_team_people").flatMap(table -> Stream.of(
                invalidPerson("unknown role", table, row -> row.put("role", "DRIVER")),
                invalidPerson("no name", table, row -> row.putNull("name")),
                invalidPerson("long name", table, row -> row.put("name", PERSON + "x".repeat(60))),
                invalidPerson("name with a line break", table, row -> row.put("name", PERSON + "\nx")),
                invalidPerson("short user ID", table, row -> row.put("discordUserId", "1234")),
                invalidPerson("empty user ID", table, row -> row.put("discordUserId", "")),
                invalidPerson("negative position", table, row -> row.put("sortIndex", -1)),
                invalidPerson("position of a 201st person", table, row -> row.put("sortIndex", 200)),
                invalidPerson("no position", table, row -> row.remove("sortIndex")),
                invalidPerson("no timestamp", table, row -> row.remove("createdAt"))));
        return Stream.concat(both, Stream.of(
                invalidPerson("unknown signup", "team_signup_people", row -> row.put("signup", UUID.randomUUID().toString())),
                invalidPerson("long Discord name", "team_signup_people", row -> row.put("discordName", "x".repeat(65))),
                invalidPerson("unknown season team", "season_team_people", row -> row.put("seasonTeam", UUID.randomUUID().toString()))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"team_signup_people", "season_team_people"})
    void givenTwoPeopleOnOnePosition_whenValidating_thenRejected(String table) {
        // given
        var validator = validator(38);
        validator.accept("team_signups", signup());
        validator.accept(table, "team_signup_people".equals(table) ? signupPerson() : teamPerson());

        // when / then
        assertThatThrownBy(() -> validator.accept(table, "team_signup_people".equals(table) ? signupPerson() : teamPerson()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("position");
    }

    @Test
    void givenSignupTwice_whenValidating_thenRejected() {
        // given
        var validator = validator(38);
        validator.accept("team_signups", signup());

        // when / then
        assertThatThrownBy(() -> validator.accept("team_signups", signup()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("appears twice");
    }

    @Test
    void givenTwoSeasonsThatAcceptSignups_whenValidating_thenRejected() {
        // given
        var validator = new SignupBackupValidator(38, Set.of(), NOW);
        validator.accept("seasons", season(SEASON).put("signupOpen", true));

        // when / then
        assertThatThrownBy(() -> validator.accept("seasons", season(OTHER_SEASON).put("signupOpen", true).put("signupClosesAt", FUTURE)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("more than one season");
    }

    @Test
    void givenSecondSeasonWhoseClosingTimeHasPassed_whenValidating_thenAccepted() {
        // given
        var validator = new SignupBackupValidator(38, Set.of(), NOW);

        // when / then
        assertThatCode(() -> {
            validator.accept("seasons", season(SEASON).put("signupOpen", true).put("signupClosesAt", PAST));
            validator.accept("seasons", season(OTHER_SEASON).put("signupOpen", true));
        }).doesNotThrowAnyException();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidSettings")
    void givenInvalidSettings_whenValidating_thenRejected(String name, int version, String table, ObjectNode row) {
        // when / then
        assertThatThrownBy(() -> validator(version).accept(table, row)).as(name).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void givenAnInvalidOrTooNewChannel_whenValidating_thenTheMessageNamesItLikeTheSettingsPage() {
        // given
        var invalid = JSON.createObjectNode().put("signupChannelId", "general");
        var valid = JSON.createObjectNode().put("signupChannelId", USER_ID);

        // when / then
        assertThatThrownBy(() -> validator(38).accept("discord_global_config", invalid))
                .hasMessage("Invalid signups and roster requests channel ID");
        assertThatThrownBy(() -> validator(37).accept("discord_global_config", valid))
                .hasMessage("Settings of the signups and roster requests channel require backup schema 38");
    }

    static Stream<Arguments> invalidSettings() {
        String id = UUID.randomUUID().toString();
        return Stream.of(
                Arguments.of("no switch", 38, "seasons", JSON.createObjectNode().put("id", id)),
                Arguments.of("unreadable closing time", 38, "seasons", season(id).put("signupClosesAt", "soon")),
                Arguments.of("implausible closing time", 38, "seasons", season(id).put("signupClosesAt", "2100-01-01T00:00:00Z")),
                Arguments.of("invalid channel", 38, "discord_global_config", JSON.createObjectNode().put("signupChannelId", "general")),
                Arguments.of("open season in an older archive", 37, "seasons", season(id).put("signupOpen", true)),
                Arguments.of("closing time in an older archive", 37, "seasons", season(id).put("signupClosesAt", FUTURE)),
                Arguments.of("channel in an older archive", 37, "discord_global_config", JSON.createObjectNode().put("signupChannelId", USER_ID)),
                Arguments.of("signup in an older archive", 37, "team_signups", signup()),
                Arguments.of("signup person in an older archive", 37, "team_signup_people", signupPerson()),
                Arguments.of("season team person in an older archive", 37, "season_team_people", teamPerson()));
    }

    @Test
    void givenOlderArchiveWithoutSignupSettings_whenValidating_thenAccepted() {
        // when / then
        assertThatCode(() -> {
            validator(37).accept("seasons", JSON.createObjectNode().put("id", SEASON));
            validator(37).accept("discord_global_config", JSON.createObjectNode());
        }).doesNotThrowAnyException();
    }

    private static Arguments invalid(String name, Consumer<ObjectNode> change) {
        return Arguments.of(name, change);
    }

    private static Arguments invalidPerson(String name, String table, Consumer<ObjectNode> change) {
        return Arguments.of(name + " in " + table, table, change);
    }

    private static SignupBackupValidator validator(int version) {
        var validator = new SignupBackupValidator(version, Set.of(LOGO.substring(1), "uploads/teams/logo.png", "uploads/signups/logo.png",
                "uploads/signups/" + SIGNUP + "/sub/logo.png", "uploads/signups/" + OTHER_SEASON + "/logo.png"), NOW);
        validator.accept("seasons", season(SEASON));
        validator.accept("seasons", season(OTHER_SEASON));
        validator.accept("season_teams", JSON.createObjectNode().put("id", SEASON_TEAM).put("season", SEASON));
        validator.accept("season_teams", JSON.createObjectNode().put("id", OTHER_SEASON_TEAM).put("season", OTHER_SEASON));
        return validator;
    }

    private static ObjectNode season(String id) {
        return JSON.createObjectNode().put("id", id).put("signupOpen", false).putNull("signupClosesAt");
    }

    private static ObjectNode signup() {
        return timed(JSON.createObjectNode().put("id", SIGNUP)).put("season", SEASON).put("seasonTeam", SEASON_TEAM).put("status", "APPROVED")
                .put("name", "Test Team").put("shortName", "TST").put("logoUrl", LOGO)
                .put("submittedAt", "2027-01-05T10:00:00.123456Z").put("decidedAt", "2027-01-06T10:00:00Z");
    }

    private static ObjectNode signupPerson() {
        return person().put("signup", SIGNUP).put("discordName", "test.person");
    }

    private static ObjectNode teamPerson() {
        return person().put("seasonTeam", SEASON_TEAM);
    }

    private static ObjectNode person() {
        return timed(JSON.createObjectNode().put("id", UUID.randomUUID().toString())).put("role", "MANAGER").put("sortIndex", 0)
                .put("name", PERSON).put("discordUserId", USER_ID);
    }

    private static ObjectNode timed(ObjectNode row) {
        return row.put("createdAt", "2027-01-05T10:00:00").put("updatedAt", "2027-01-05T10:00:00");
    }
}
