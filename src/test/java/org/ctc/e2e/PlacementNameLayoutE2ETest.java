package org.ctc.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import org.ctc.admin.dto.MatchdayGraphicData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

@Tag("e2e")
class PlacementNameLayoutE2ETest extends PlaywrightConfig {

    @Autowired private TemplateEngine templateEngine;

    @BeforeEach
    void setUp() { setupPage(); }

    @AfterEach
    void tearDown() { teardownPage(); }

    @ParameterizedTest
    @CsvSource({"settings,.matchday", "lineup,.matchday", "results,.matchday", "provisional-scores,.matchday", "match-results,.matchday",
            "lobby-settings,.h-matchday", "overlay,.matchday-title", "matchday-overview,.title", "matchday-pairings,.title", "matchday-schedule,.title",
            "matchday-results,.title", "playoff-round-overview,.title", "match-results-portrait,.title", "matchday-pairings-portrait,.title",
            "matchday-results-portrait,.title"})
    void givenTheLongestPlacementName_whenRendered_thenItStaysOnOneLineInsideItsArea(String template, String title) throws Exception {
        // given
        var font = "data:font/woff2;base64," + java.util.Base64.getEncoder()
                .encodeToString(new ClassPathResource("static/admin/fonts/ConthraxSb.woff2").getContentAsByteArray());
        boolean portrait = template.endsWith("portrait");
        String matchday = "Places 13-16 - Match 2";
        var context = new Context();
        context.setVariable("fontBase64", font);
        context.setVariable("matchdayContext", portrait ? matchday : matchday + " · Race 2");
        context.setVariable("matchdayTitle", matchday);
        context.setVariable("matchdayTitleClass", "alone counted");
        context.setVariable("homePositionLabel", "#13");
        context.setVariable("awayPositionLabel", "#14");
        context.setVariable("homeIsWinner", false);
        context.setVariable("awayIsWinner", false);
        context.setVariable("v", new EmptyValues());
        context.setVariable("data", new MatchdayGraphicData(matchday, "Test Season", "2026", null, font, List.of()));

        // when
        page.setViewportSize(portrait ? 1080 : 1920, portrait ? 1350 : 1080);
        page.setContent(templateEngine.process("admin/" + template + "-render", context));
        page.evaluate("() => document.fonts.ready");

        // then
        assertThat(page.evaluate("""
                selector => {
                    const title = document.querySelector(selector);
                    const range = document.createRange();
                    range.selectNodeContents(title);
                    const lines = new Set([...range.getClientRects()].map(rect => Math.round(rect.top))).size;
                    const text = range.getBoundingClientRect();
                    const area = title.parentElement.getBoundingClientRect();
                    const inside = text.left >= area.left - 1 && text.right <= area.right + 1 && text.left >= 0 && text.right <= innerWidth;
                    const footer = [...document.querySelectorAll('.footer .position')].every(cell => cell.scrollWidth <= cell.clientWidth && cell.innerText.length === 3);
                    return lines + (inside ? ' inside' : ' outside') + (footer ? '' : ' footer');
                }""", title)).as("lines and position of the title").isEqualTo("1 inside");
    }

    /** The template skips a missing value only when the map knows its key. */
    private static final class EmptyValues extends HashMap<String, Object> {
        @Override
        public boolean containsKey(Object key) { return true; }
    }
}
