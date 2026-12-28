package org.ctc.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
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
        var font = font();
        boolean portrait = template.endsWith("portrait");
        String matchday = "Places 13-16 - Match 2";
        var context = new Context();
        context.setVariable("fontBase64", font);
        context.setVariable("matchdayContext", portrait ? matchday : matchday + " · Race 2");
        context.setVariable("matchdayTitle", matchday);
        context.setVariable("matchdayTitleClass", "alone counted");
        context.setVariable("homePositionLabel", "#13");
        context.setVariable("awayPositionLabel", "#199");
        context.setVariable("homeIsWinner", false);
        context.setVariable("awayIsWinner", false);
        context.setVariable("v", new EmptyValues());
        context.setVariable("data", new MatchdayGraphicData(matchday, "Test Season", "2026", null, font, List.of(row(13, template.startsWith("playoff") ? 199 : 14), row(9, 0))));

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
                    return lines + (inside ? ' inside' : ' outside');
                }""", title)).as("lines and position of the title").isEqualTo("1 inside");
        var expected = switch (template) {
            case "settings", "lineup" -> List.of("#13", "#199");
            case "playoff-round-overview" -> List.of("#13", "#199", "#9", "");
            case "matchday-overview", "matchday-pairings" -> List.of("P13", "P14", "P9", "");
            default -> List.of();
        };
        assertThat(page.locator(".footer .position, .match-row .seed").allInnerTexts()).as("seeds").isEqualTo(expected);
        assertThat(page.evaluate("() => [...document.querySelectorAll('.footer .position, .match-row .seed')].filter(cell => cell.scrollWidth > cell.clientWidth).length"))
                .as("seeds wider than their cell").isEqualTo(0);
    }

    @ParameterizedTest
    @CsvSource({"alone counted,", "counted,Race 2"})
    void givenBracketRace_whenTheOverlayIsRendered_thenTitleRaceAndSeedsKeepToTheirAreas(String titleClass, String race) throws Exception {
        // given
        var context = new Context();
        context.setVariable("fontBase64", font());
        context.setVariable("matchdayTitle", "Places 13-16 - Match 2");
        context.setVariable("matchdayTitleClass", titleClass);
        context.setVariable("raceNumber", race);
        context.setVariable("homeTeamLine", "Seed 13");
        context.setVariable("awayTeamLine", "Seed 199");

        // when
        page.setViewportSize(1920, 1080);
        page.setContent(templateEngine.process("admin/overlay-render", context));
        page.evaluate("() => document.fonts.ready");

        // then
        assertThat(page.locator(".team-line").allInnerTexts()).containsExactly("Seed 13", "Seed 199");
        assertThat(page.evaluate("""
                () => {
                    const area = document.querySelector('.race-info').getBoundingClientRect();
                    const boxes = [...document.querySelectorAll('.race-info > *')].filter(part => part.innerText).map(part => {
                        const range = document.createRange();
                        range.selectNodeContents(part);
                        const text = range.getBoundingClientRect(), line = part.getBoundingClientRect();
                        return {left: text.left, right: text.right, top: line.top, bottom: line.bottom};
                    });
                    const inside = boxes.every(box => box.left >= area.left - 1 && box.right <= area.right + 1 && box.bottom <= area.bottom + 1);
                    const apart = boxes.every((box, i) => i === 0 || box.top >= boxes[i - 1].bottom - 1);
                    const lines = [...document.querySelectorAll('.team-line')].every(line => line.getClientRects().length === 1 && line.scrollWidth <= line.parentElement.clientWidth);
                    return (inside ? 'inside' : 'outside') + (apart ? ' apart' : ' overlapping') + (lines ? ' lines' : ' broken lines');
                }""")).isEqualTo("inside apart lines");
    }

    @ParameterizedTest
    @CsvSource({"true,13,SEED RECORD", "true,199,SEED RECORD", "true,,RECORD", "false,,POINTS RECORD"})
    void givenTeamCard_whenRendered_thenItsFiguresStandSideBySideInsideTheFrame(boolean bracket, Integer seed, String labels) throws Exception {
        // given
        var context = new Context();
        context.setVariable("fontBase64", font());
        for (var color : List.of("primaryColor", "secondaryColor", "accentColor", "gradientColor", "accentVisColor", "onPrimaryColor")) context.setVariable(color, "#336699");
        context.setVariable("teamName", "Test Card Team");
        context.setVariable("shortName", "T-CRD");
        context.setVariable("points", 21);
        context.setVariable("record", "10 - 12 - 10");
        context.setVariable("bracket", bracket);
        context.setVariable("seed", seed);

        // when
        page.setViewportSize(1080, 1920);
        page.setContent(templateEngine.process("admin/team-card-render", context));
        page.evaluate("() => document.fonts.ready");

        // then
        assertThat(String.join(" ", page.locator(".stat-l").allInnerTexts())).isEqualTo(labels);
        assertThat(page.evaluate("""
                () => {
                    const [left, right] = ['.brk-l', '.brk-r'].map(name => document.querySelector(name).getBoundingClientRect());
                    const stats = [...document.querySelectorAll('.stat')].map(stat => stat.getBoundingClientRect());
                    return stats[0].left > left.left && stats.at(-1).right < right.right;
                }""")).as("between the brackets").isEqualTo(true);
        if (bracket) {
            assertThat(page.evaluate("() => new Set([...document.querySelectorAll('.stat-l')].map(label => label.getBoundingClientRect().top)).size"))
                    .as("heights of the labels").isEqualTo(1);
        }
    }

    private static String font() throws IOException {
        return "data:font/woff2;base64," + Base64.getEncoder().encodeToString(new ClassPathResource("static/admin/fonts/ConthraxSb.woff2").getContentAsByteArray());
    }

    private static MatchdayGraphicData.MatchGraphicRow row(int homeSeed, int awaySeed) {
        return new MatchdayGraphicData.MatchGraphicRow("Test Home", "T-HOM", null, "#336699", "#112233", "#ffffff", homeSeed, null,
                "Test Away", "T-AWY", null, "#993366", "#112233", "#ffffff", awaySeed, null, null, null, null, UUID.randomUUID());
    }

    /** The template skips a missing value only when the map knows its key. */
    private static final class EmptyValues extends HashMap<String, Object> {
        @Override
        public boolean containsKey(Object key) { return true; }
    }
}
