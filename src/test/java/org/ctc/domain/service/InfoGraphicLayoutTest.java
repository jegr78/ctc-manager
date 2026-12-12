package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Collections;
import java.util.List;
import org.ctc.domain.exception.ValidationException;
import org.junit.jupiter.api.Test;

class InfoGraphicLayoutTest {

    @Test
    void givenFewShortBullets_whenFitting_thenLargestFontSize() {
        // when
        int size = InfoGraphicLayout.fontSize(List.of("Prepare and save lobby settings", "Open lobby and share Room ID"));

        // then
        assertThat(size).isEqualTo(InfoGraphicLayout.MAX_FONT_SIZE);
    }

    @Test
    void givenMoreText_whenFitting_thenSmallerFontThanShortText() {
        // given
        var shortText = List.of("One", "Two");
        var longText = Collections.nCopies(10, "Announce the race start after the end of the qualifying session (max. 2 minutes break)");

        // when
        int small = InfoGraphicLayout.fontSize(longText);

        // then
        assertThat(small).isLessThan(InfoGraphicLayout.fontSize(shortText)).isGreaterThanOrEqualTo(InfoGraphicLayout.MIN_FONT_SIZE);
    }

    @Test
    void givenTextBeyondTheMinimumSize_whenFitting_thenRejectedWithOverflowMessage() {
        // given
        var tooMuch = Collections.nCopies(14, "x ".repeat(140).strip());

        // when / then
        assertThatThrownBy(() -> InfoGraphicLayout.fontSize(tooMuch))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("does not fit");
    }

    @Test
    void givenWordsAndLimit_whenWrapping_thenGreedyLineCount() {
        // when / then
        assertThat(InfoGraphicLayout.lineCount("aaa bbb ccc", 7)).isEqualTo(2);
        assertThat(InfoGraphicLayout.lineCount("aaa bbb ccc", 11)).isEqualTo(1);
        assertThat(InfoGraphicLayout.lineCount("abcdefghij", 4)).as("an overlong word breaks across lines").isEqualTo(3);
    }
}
