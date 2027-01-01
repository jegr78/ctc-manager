package org.ctc.backup.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DriverAccountBackupValidatorTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ACCOUNT = "123456789012345678";

    @Test
    void givenDriversWithAndWithoutAccount_whenAccepting_thenTheyPass() {
        // given
        var validator = new DriverAccountBackupValidator(45);

        // when / then
        assertThatCode(() -> {
            validator.accept("drivers", driver(1, ACCOUNT, false));
            validator.accept("drivers", driver(2, null, true));
            validator.accept("drivers", driver(3, null, false));
            validator.accept("teams", JSON.createObjectNode());
        }).doesNotThrowAnyException();
    }

    @Test
    void givenOlderArchiveWithAccount_whenAccepting_thenRefused() {
        assertThatThrownBy(() -> new DriverAccountBackupValidator(44).accept("drivers", driver(1, ACCOUNT, false)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("The Discord account of a driver requires backup schema 45");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Private", "1234567890123456", "123456789012345678901"})
    void givenInvalidAccount_whenAccepting_thenRefusedWithoutItsValue(String account) {
        refuses(driver(1, account, false), "has an invalid Discord account");
    }

    @Test
    void givenAccountAsNumber_whenAccepting_thenRefused() {
        refuses(driver(1, null, false).put("discordUserId", 123456789012345678L), "has an invalid Discord account");
    }

    @Test
    void givenAccountAndMark_whenAccepting_thenRefused() {
        refuses(driver(1, ACCOUNT, true), "has a Discord account and is marked as not on Discord");
    }

    @Test
    void givenOneAccountOnTwoDrivers_whenAccepting_thenRefused() {
        // given
        var validator = new DriverAccountBackupValidator(45);
        validator.accept("drivers", driver(1, ACCOUNT, false));

        // when / then
        assertThatThrownBy(() -> validator.accept("drivers", driver(2, ACCOUNT, false))).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Driver " + new UUID(0, 2) + " repeats the Discord account of another driver");
    }

    private static void refuses(ObjectNode row, String problem) {
        assertThatThrownBy(() -> new DriverAccountBackupValidator(45).accept("drivers", row)).isInstanceOfSatisfying(
                IllegalArgumentException.class, refused -> assertThat(refused.getMessage()).isEqualTo("Driver " + new UUID(0, 1) + " " + problem));
    }

    private static ObjectNode driver(int number, String account, boolean mark) {
        return JSON.createObjectNode().put("id", new UUID(0, number).toString()).put("discordUserId", account).put("notOnDiscord", mark);
    }
}
