package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.ctc.domain.model.InfoGraphicContent;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class InfoGraphicDefaultsTest {

    @ParameterizedTest
    @EnumSource(InfoGraphicDefaults.class)
    void givenDefaultSet_whenReading_thenQuickFactsAndBothCheatSheetsInOrder(InfoGraphicDefaults set) {
        // when
        var graphics = set.graphics();

        // then
        assertThat(graphics).extracting(g -> g.content().titleLine1() + " " + g.content().titleLine2())
                .containsExactly("Quick Facts", "Lobby Host", "Race Director");
        assertThat(graphics).extracting(InfoGraphicDefaults.Graphic::showInStream)
                .as("only Quick Facts is meant for stream viewers").containsExactly(true, false, false);
    }

    @ParameterizedTest
    @EnumSource(InfoGraphicDefaults.class)
    void givenDefaultSet_whenValidating_thenEveryGraphicPassesContentAndLayoutRules(InfoGraphicDefaults set) {
        // when / then
        for (var graphic : set.graphics()) {
            var content = graphic.content();
            var revalidated = InfoGraphicContent.of(content.titleLine1(), content.titleLine2(), content.footer(), content.bulletText());
            assertThat(revalidated).isEqualTo(content);
            assertThat(InfoGraphicLayout.fontSize(content.bullets())).isGreaterThanOrEqualTo(InfoGraphicLayout.MIN_FONT_SIZE);
        }
    }

    @ParameterizedTest
    @EnumSource(InfoGraphicDefaults.class)
    void givenDefaultSet_whenReadingBullets_thenNoKnownTypos(InfoGraphicDefaults set) {
        // when / then
        set.graphics().forEach(graphic -> assertThat(graphic.content().bulletText())
                .doesNotContain("qualifiyng").doesNotContain("discord ").doesNotContain("’"));
    }

    @org.junit.jupiter.api.Test
    void given2027Set_whenReading_thenBulletCountsMatchTheAgreedTexts() {
        // when
        var graphics = InfoGraphicDefaults.CTC_2027.graphics();

        // then
        assertThat(graphics).extracting(g -> g.content().bullets().size()).containsExactly(7, 6, 7);
        assertThat(graphics.getFirst().content().bulletText()).doesNotContain("Bot");
        assertThat(graphics.get(2).content().bulletText()).doesNotContain("Abort").doesNotContain("Lobby crash");
    }
}
