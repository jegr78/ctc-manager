package org.ctc.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;
import org.ctc.domain.exception.ValidationException;
import org.junit.jupiter.api.Test;

class InfoGraphicContentTest {

    @Test
    void givenBulletTextWithBlankLinesAndPadding_whenParsing_thenOneTrimmedBulletPerNonBlankLine() {
        // given
        String text = "  First point \r\n\n Second point\n   \nThird\n";

        // when
        List<String> bullets = InfoGraphicContent.parseBullets(text);

        // then
        assertThat(bullets).containsExactly("First point", "Second point", "Third");
    }

    @Test
    void givenNullBulletText_whenParsing_thenNoBullets() {
        // when / then
        assertThat(InfoGraphicContent.parseBullets(null)).isEmpty();
    }

    @Test
    void givenTitleLines_whenDerivingSlug_thenLowercaseHyphenatedAscii() {
        // when / then
        assertThat(InfoGraphicContent.slugBase("Quick", "Facts")).isEqualTo("quick-facts");
        assertThat(InfoGraphicContent.slugBase("Race", "DIRECTOR")).isEqualTo("race-director");
        assertThat(InfoGraphicContent.slugBase("Lobby & Host!", null)).isEqualTo("lobby-host");
        assertThat(InfoGraphicContent.slugBase("Pénalty  Rules", "")).isEqualTo("penalty-rules");
    }

    @Test
    void givenTitleWithoutLettersOrDigits_whenDerivingSlug_thenFallbackName() {
        // when / then
        assertThat(InfoGraphicContent.slugBase("!!!", "???")).isEqualTo("info");
    }

    @Test
    void whenCheckingSlugs_thenOnlyHyphenJoinedLowercaseGroupsPass() {
        // when / then
        assertThat(InfoGraphicContent.isSlug("quick-facts-2")).isTrue();
        assertThat(InfoGraphicContent.isSlug("info")).isTrue();
        for (String invalid : new String[] {"", "-quick", "quick-", "quick--facts", "Quick", "quick_facts", "../x"}) {
            assertThat(InfoGraphicContent.isSlug(invalid)).as(invalid).isFalse();
        }
    }

    @Test
    void givenTakenSlugs_whenAllocating_thenFirstFreeNumberedVariant() {
        // when / then
        assertThat(InfoGraphicContent.uniqueSlug("quick-facts", Set.of())).isEqualTo("quick-facts");
        assertThat(InfoGraphicContent.uniqueSlug("quick-facts", Set.of("quick-facts", "quick-facts-2")))
                .isEqualTo("quick-facts-3");
    }

    @Test
    void givenValidInput_whenCreatingContent_thenTrimmedValuesAndOptionalSecondLine() {
        // when
        var content = InfoGraphicContent.of(" Quick ", "  ", " Game On! ", "a\nb");

        // then
        assertThat(content.titleLine1()).isEqualTo("Quick");
        assertThat(content.titleLine2()).as("blank second title line is absent").isNull();
        assertThat(content.footer()).isEqualTo("Game On!");
        assertThat(content.bullets()).containsExactly("a", "b");
        assertThat(content.bulletText()).isEqualTo("a\nb");
    }

    @Test
    void givenMissingFirstTitleLine_whenCreatingContent_thenRejected() {
        // when / then
        assertThatThrownBy(() -> InfoGraphicContent.of(" ", "Facts", "Game On!", "a"))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("title");
    }

    @Test
    void givenNoBullets_whenCreatingContent_thenRejected() {
        // when / then
        assertThatThrownBy(() -> InfoGraphicContent.of("Quick", "Facts", "Game On!", "\n \n"))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("bullet");
    }

    @Test
    void givenTooLongFields_whenCreatingContent_thenRejected() {
        // when / then
        assertThatThrownBy(() -> InfoGraphicContent.of("x".repeat(InfoGraphicContent.MAX_TITLE + 1), null, "f", "a"))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> InfoGraphicContent.of("t", null, "f".repeat(InfoGraphicContent.MAX_FOOTER + 1), "a"))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> InfoGraphicContent.of("t", null, "f", "b".repeat(InfoGraphicContent.MAX_BULLET + 1)))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> InfoGraphicContent.of("t", null, "f", "b\n".repeat(InfoGraphicContent.MAX_BULLETS + 1)))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void givenBlankFooter_whenCreatingContent_thenFooterIsAbsent() {
        // when / then
        assertThat(InfoGraphicContent.of("t", null, " ", "a").footer()).isNull();
    }
}
