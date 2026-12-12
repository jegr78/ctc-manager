package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.ctc.domain.model.InfoGraphicContent;
import org.ctc.domain.service.InfoGraphicLayout;
import org.junit.jupiter.api.Test;

class InfoGraphicRenderModelTest {

    @Test
    void givenContent_whenBuildingTheModel_thenTextsYearAndFittedFontSize() {
        // given
        var content = InfoGraphicContent.of("Quick", "Facts", "Game On!", "One\nTwo");

        // when
        var model = InfoGraphicRenderModel.of(2027, content);

        // then
        assertThat(model.seasonYear()).isEqualTo("2027");
        assertThat(model.titleLine1()).isEqualTo("Quick");
        assertThat(model.titleLine2()).isEqualTo("Facts");
        assertThat(model.footer()).isEqualTo("Game On!");
        assertThat(model.bullets()).containsExactly("One", "Two");
        assertThat(model.bodyStyle()).isEqualTo("font-size: " + InfoGraphicLayout.MAX_FONT_SIZE + "px");
    }
}
