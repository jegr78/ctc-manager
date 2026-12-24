package org.ctc.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.IntStream;
import org.ctc.admin.dto.MatchdayGraphicData;
import org.ctc.admin.dto.MatchdayGraphicData.MatchGraphicRow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

@Tag("e2e")
class ScheduleGraphicLayoutE2ETest extends PlaywrightConfig {

    @Autowired private TemplateEngine templateEngine;

    @BeforeEach
    void setUp() { setupPage(); }

    @AfterEach
    void tearDown() { teardownPage(); }

    @ParameterizedTest
    @ValueSource(strings = {"admin/matchday-schedule-render", "admin/playoff-round-schedule-render"})
    void givenLongTimesAndTeamNames_whenRendered_thenEveryTimeIsFullyVisible(String template) throws Exception {
        // given
        var font = "data:font/woff2;base64," + java.util.Base64.getEncoder()
                .encodeToString(new ClassPathResource("static/admin/fonts/ConthraxSb.woff2").getContentAsByteArray());
        var rows = IntStream.range(0, 8).mapToObj(index -> row(index % 2 == 0 ? "Wed, 28 May. 20:00 GMT+01:00" : null)).toList();
        var context = new Context();
        context.setVariable("data", new MatchdayGraphicData("MD 1", "Season", "2023", null, font, rows));

        // when
        page.setViewportSize(1920, 1080);
        page.setContent(templateEngine.process(template, context));
        page.evaluate("() => document.fonts.ready");

        // then
        assertThat((List<?>) page.evaluate("""
                () => [...document.querySelectorAll('.match-row')].filter(row => {
                    const time = row.querySelector('.schedule-time');
                    const range = document.createRange();
                    range.selectNodeContents(time);
                    const text = range.getBoundingClientRect();
                    const home = row.querySelector('.team-bar.home').getBoundingClientRect();
                    const away = row.querySelector('.team-bar.away').getBoundingClientRect();
                    return text.left < 0 || text.right > home.left || away.right > 1920 || home.width !== away.width
                        || row.getBoundingClientRect().bottom > 1080;
                }).map(row => row.innerText)""")).as("rows with a covered time or a broken layout").isEmpty();
    }

    private static MatchGraphicRow row(String time) {
        var name = "Test Very Long Community Racing Team Name That Must Shrink";
        return new MatchGraphicRow(name, "THM", null, "#f00", "#000", "#fff", 1, "0-0-0",
                name, "TAW", null, "#00f", "#000", "#fff", 2, "0-0-0", time, null, null, null, "Group 1");
    }
}
