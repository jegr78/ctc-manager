package org.ctc.racecast;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RacecastTextTest {

    @Test
    void givenTextLongerThanLimit_whenLimiting_thenCutToLimitWithEllipsis() {
        // when
        var limited = RacecastText.limit("Matchday 12 · Very Long Team Name vs Other Long Team Name", 20);

        // then
        assertThat(limited).as("a cut text keeps the limit including its ellipsis")
                .isEqualTo("Matchday 12 · Very…");
    }

    @Test
    void givenTextWithControlCharacters_whenLimiting_thenControlCharactersBecomeSpaces() {
        // when
        var limited = RacecastText.limit("Leg\t1\nHOME\u0000", 60);

        // then
        assertThat(limited).as("racecast drops any string holding a control character").isEqualTo("Leg 1 HOME");
    }

    @Test
    void givenSupplementaryCharacters_whenLimiting_thenCountCodePointsAndNeverSplitASurrogatePair() {
        // given
        var text = "🏁".repeat(10);

        // when
        var limited = RacecastText.limit(text, 5);

        // then
        assertThat(limited.codePointCount(0, limited.length())).as("the contract counts characters, not UTF-16 units").isEqualTo(5);
        assertThat(limited).isEqualTo("🏁".repeat(4) + "…");
    }
}
