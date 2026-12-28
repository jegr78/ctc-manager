package org.ctc.admin.service;

import org.ctc.admin.service.TemplatePreviewService.TemplateSecurityException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.ClassPathResource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TemplatePreviewServiceTest {

    private TemplatePreviewService service;

    @BeforeEach
    void setUp() {
        service = new TemplatePreviewService(new TeamCardService(null, null, null, null, null, null, null, null, null, null, "uploads"));
    }

    @ParameterizedTest
    @CsvSource({
        "team-cards,team-card-render", "lineup,lineup-render", "settings,settings-render",
        "race-results,results-render", "match-results,match-results-render",
        "matchday-overview,matchday-overview-render", "matchday-schedule,matchday-schedule-render",
        "matchday-results,matchday-results-render", "overlay,overlay-render",
        "power-rankings,power-rankings-render", "lobby-settings,lobby-settings-render",
        "info-graphic,info-graphic-render"
    })
    void givenBundledTemplate_whenPreviewRendered_thenSampleDataMatchesTheGraphicContract(String type, String resource) throws Exception {
        var template = new ClassPathResource("templates/admin/" + resource + ".html")
                .getContentAsString(StandardCharsets.UTF_8);
        var html = service.renderPreview(type, template, false);
        assertThat(html).contains("<html");
        if (type.equals("lineup") || type.equals("race-results")) {
            assertThat(html).contains("Guest driver");
        }
        if (type.equals("lobby-settings")) {
            var row = org.jsoup.Jsoup.parse(html).select(".row").stream()
                    .filter(value -> value.select(".set-label").text().equals("Filter by Category")).findFirst().orElseThrow();
            assertThat(row.select(".set-value").text()).isEqualTo("Gr.3");
        }
        if (type.equals("info-graphic")) {
            var page = org.jsoup.Jsoup.parse(html);
            assertThat(page.select(".h-title").text()).isEqualTo("Quick");
            assertThat(page.select(".bullets li")).hasSize(7);
            assertThat(page.select(".bullets").attr("style")).startsWith("font-size: ");
        }
    }

    @Test
    void givenBundledTeamCard_whenPreviewedForABracket_thenTheSeedReplacesThePoints() throws Exception {
        // given
        var template = new ClassPathResource("templates/admin/team-card-render.html").getContentAsString(StandardCharsets.UTF_8);

        // when / then
        assertThat(org.jsoup.Jsoup.parse(service.renderPreview("team-cards", template, false)).select(".stat").eachText()).containsExactly("POINTS 42", "RECORD 3 - 1 - 0");
        assertThat(org.jsoup.Jsoup.parse(service.renderPreview("team-cards", template, true)).select(".stat").eachText()).containsExactly("SEED 9", "RECORD 3 - 1 - 0");
    }

    @Test
    void givenTeamCardTemplate_whenRenderPreview_thenHtmlContainsSampleData() {
        // given
        String template = """
                <html><body>
                <span th:text="${teamName}"></span>
                <span th:text="${rating}"></span>
                <span th:text="${points}"></span>
                <span th:text="${record}"></span>
                <span th:text="${primaryColor}"></span>
                </body></html>
                """;

        // when
        String html = service.renderPreview("team-cards", template, false);

        // then
        assertThat(html).contains("Team Alpha");
        assertThat(html).contains("85");
        assertThat(html).contains("42");
        assertThat(html).contains("3 - 1 - 0");
        assertThat(html).contains("#E63946");
    }

    @Test
    void givenTeamCardTemplate_whenRenderPreview_thenAppliesComputedAccentVisAndOnPrimaryColors() {
        // given — sample accent #457B9D is bright enough to keep; sample primary #E63946 yields white on-primary text
        String template = """
                <html><body>
                <span th:text="${accentVisColor}"></span>
                <span th:text="${onPrimaryColor}"></span>
                </body></html>
                """;

        // when
        String html = service.renderPreview("team-cards", template, false);

        // then — preview must apply the same color-robustness math as TeamCardService.generateCard()
        assertThat(html).contains("#457B9D");
        assertThat(html).contains("#ffffff");
    }

    @Test
    void givenTeamCardTemplate_whenRenderPreview_thenLogoBase64IsCtcLogo() {
        // given
        String template = "<html><body><img th:src=\"${logoBase64}\"/></body></html>";

        // when
        String html = service.renderPreview("team-cards", template, false);

        // then
        assertThat(html).contains("data:image/png;base64,");
    }

    @Test
    void givenTeamCardTemplate_whenRenderPreview_thenFontBase64IsLoaded() {
        // given
        String template = "<html><style th:inline=\"text\">font: [[${fontBase64}]]</style></html>";

        // when
        String html = service.renderPreview("team-cards", template, false);

        // then
        assertThat(html).contains("data:font/woff2;base64,");
    }

    @Test
    void givenLineupTemplate_whenRenderPreview_thenContainsPairings() {
        // given
        String template = """
                <html><body>
                <span th:text="${seasonYear}"></span>
                <span th:text="${matchdayName}"></span>
                <div th:each="p : ${pairings}">
                    <span th:text="${p.homeDriver}"></span> vs <span th:text="${p.awayDriver}"></span>
                </div>
                </body></html>
                """;

        // when
        String html = service.renderPreview("lineup", template, false);

        // then
        assertThat(html).contains("2026");
        assertThat(html).contains("MD 1");
        assertThat(html).contains("Player_One");
        assertThat(html).contains("Player_Six");
        assertThat(html).contains("Player_Seven");
        assertThat(html).contains("Player_Twelve");
    }

    @Test
    void givenSettingsTemplate_whenRenderPreview_thenContainsRaceSettings() {
        // given
        String template = """
                <html><body>
                <span th:text="${carName}"></span>
                <span th:text="${trackName}"></span>
                <span th:text="${numberOfLaps}"></span>
                <span th:text="${weather}"></span>
                </body></html>
                """;

        // when
        String html = service.renderPreview("settings", template, false);

        // then
        assertThat(html).contains("Mazda RX-Vision GT3");
        assertThat(html).contains("Nürburgring 24h");
        assertThat(html).contains("5");
        assertThat(html).contains("Clear");
    }

    @Test
    void givenSettingsPreview_whenRenderingOptionalPoolVariable_thenKeepConcreteCarAndShowExampleEntry() {
        // given
        String template = "<html><body><p th:text=\"${carName}\"></p><p th:text=\"${poolEntryLabel}\"></p></body></html>";
        // when
        var html = service.renderPreview("settings", template, false);
        // then
        assertThat(org.jsoup.Jsoup.parse(html).text()).contains("Mazda RX-Vision GT3", "Gr.3 MR + Gr.3 RR");
    }

    @Test
    void givenRaceResultsTemplate_whenRenderPreview_thenContainsResultRows() {
        // given
        String template = """
                <html><body>
                <span th:text="${homeTotal}"></span>
                <span th:text="${awayTotal}"></span>
                <span th:text="${homeIsWinner}"></span>
                <div th:each="row : ${resultRows}">
                    <span th:text="${row.homeDriver}"></span>: <span th:text="${row.homePoints}"></span>
                </div>
                </body></html>
                """;

        // when
        String html = service.renderPreview("race-results", template, false);

        // then
        assertThat(html).contains("Player_One");
        assertThat(html).contains("Player_Six");
        assertThat(html).contains("true"); // homeIsWinner
    }

    @Test
    void givenMatchdayOverviewTemplate_whenRenderPreview_thenContainsMatches() {
        // given
        String template = """
                <html><body>
                <span th:text="${data.matchdayLabel}"></span>
                <div th:each="m : ${data.matches}">
                    <span th:text="${m.homeTeamShortName}"></span> vs <span th:text="${m.awayTeamShortName}"></span>
                </div>
                </body></html>
                """;

        // when
        String html = service.renderPreview("matchday-overview", template, false);

        // then
        assertThat(html).contains("Match Day 3");
        assertThat(html).contains("ALF");
        assertThat(html).contains("BRV");
    }

    @Test
    void givenMatchdayScheduleTemplate_whenRenderPreview_thenContainsSchedule() {
        // given
        String template = """
                <html><body>
                <div th:each="m : ${data.matches}">
                    <span th:text="${m.scheduledDateTime}"></span>
                </div>
                </body></html>
                """;

        // when
        String html = service.renderPreview("matchday-schedule", template, false);

        // then
        assertThat(html).contains("Fri, 20 Mar. 19:30 GMT");
    }

    @Test
    void givenMatchdayResultsTemplate_whenRenderPreview_thenContainsScores() {
        // given
        String template = """
                <html><body>
                <div th:each="m : ${data.matches}">
                    <span th:text="${m.homeScore}"></span> - <span th:text="${m.awayScore}"></span>
                </div>
                </body></html>
                """;

        // when
        String html = service.renderPreview("matchday-results", template, false);

        // then
        assertThat(html).contains("54");
        assertThat(html).contains("42");
    }

    @Test
    void givenOverlayTemplate_whenRenderPreview_thenContainsTeamData() {
        // given
        String template = """
                <html><body>
                <span th:text="${homeTeamName}"></span>
                <span th:text="${awayTeamName}"></span>
                <span th:text="${homeRecord}"></span>
                <span th:text="${seasonYear}"></span>
                <span th:text="${matchdayName}"></span>
                </body></html>
                """;

        // when
        String html = service.renderPreview("overlay", template, false);

        // then
        assertThat(html).contains("Team Alpha");
        assertThat(html).contains("Team Bravo");
        assertThat(html).contains("3 - 1 - 0");
        assertThat(html).contains("2026");
        assertThat(html).contains("Match Day 3");
    }

    @Test
    void givenInvalidTemplateType_whenRenderPreview_thenThrowsException() {
        // when / then
        assertThatThrownBy(() -> service.renderPreview("invalid-type", "<html></html>", false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("invalid-type");
    }

    @ParameterizedTest
    @ValueSource(strings = {"team-cards", "lineup", "settings", "race-results",
            "matchday-overview", "matchday-schedule", "matchday-results", "overlay", "lobby-settings", "info-graphic"})
    void givenAnyTemplateType_whenRenderPreview_thenReturnsNonEmptyHtml(String templateType) {
        // given
        String template = "<html><body>Test</body></html>";

        // when
        String html = service.renderPreview(templateType, template, false);

        // then
        assertThat(html).isNotEmpty();
        assertThat(html).contains("Test");
    }

    @Test
    void givenLobbySettingsTemplate_whenRenderPreview_thenContainsWeatherVars() {
        // given
        String template = """
                <html><body>
                <span th:text="${v.weatherMethod}"></span>
                <span th:text="${v.weather}"></span>
                <span th:text="${v.customWeather}"></span>
                </body></html>
                """;

        // when
        String html = service.renderPreview("lobby-settings", template, false);

        // then
        assertThat(html).contains("Preset Weather");
        assertThat(html).contains("S01");
    }

    @Nested
    class TemplateSecurity {

        @ParameterizedTest
        @ValueSource(strings = {
                "<span th:text=\"${T(java.lang.Runtime).getRuntime()}\"></span>",
                "<span th:text=\"${T( java.lang.Runtime )}\"></span>"
        })
        void givenSpringElTypeAccess_whenValidate_thenRejectsTemplate(String template) {
            // when / then
            assertThatThrownBy(() -> service.validateTemplateContent(template))
                    .isInstanceOf(TemplateSecurityException.class);
        }

        @ParameterizedTest
        @ValueSource(strings = {
                "Runtime", "ProcessBuilder", "getClass(", "Class.forName",
                "ClassLoader", "URLClassLoader", "ScriptEngine",
                "javax.script", "java.lang.reflect"
        })
        void givenBlockedToken_whenValidate_thenRejectsTemplate(String token) {
            // given
            String template = "<span th:text=\"${" + token + "}\">";

            // when / then
            assertThatThrownBy(() -> service.validateTemplateContent(template))
                    .isInstanceOf(TemplateSecurityException.class);
        }

        @Test
        void givenOgnlStaticAccess_whenValidate_thenRejectsTemplate() {
            // given
            String template = "<span th:text=\"${@java.lang.System@getenv()}\">";

            // when / then
            assertThatThrownBy(() -> service.validateTemplateContent(template))
                    .isInstanceOf(TemplateSecurityException.class);
        }

        @Test
        void givenExpressionPreprocessing_whenValidate_thenRejectsTemplate() {
            // given
            String template = "<span th:text=\"__${malicious}__\">";

            // when / then
            assertThatThrownBy(() -> service.validateTemplateContent(template))
                    .isInstanceOf(TemplateSecurityException.class);
        }

        @Test
        void givenSafeTemplate_whenValidate_thenAcceptsTemplate() {
            // given
            String template = """
                    <html><body>
                    <span th:text="${teamName}"></span>
                    <div th:each="p : ${pairings}">
                        <span th:text="${p.homeDriver}"></span>
                    </div>
                    <style>@font-face { font-family: 'Test'; }</style>
                    </body></html>
                    """;

            // when / then (no exception)
            service.validateTemplateContent(template);
        }

        @Test
        void givenMaliciousTemplate_whenRenderPreview_thenThrowsSecurityException() {
            // given
            String template = "<span th:text=\"${T(java.lang.Runtime).getRuntime()}\"></span>";

            // when / then
            assertThatThrownBy(() -> service.renderPreview("team-cards", template, false))
                    .isInstanceOf(TemplateSecurityException.class);
        }

        @Test
        void givenCssTransformFunction_whenValidate_thenAcceptsTemplate() {
            // given
            String template = """
                    <html><head><style>
                    .element { transform: translateY(10px); }
                    .rotated { transform: rotateZ(45deg); }
                    .scaled { transform: scaleX(1.5); }
                    .transition { transition: all 0.3s ease; }
                    </style></head><body>
                    <span th:text="${teamName}">Team</span>
                    </body></html>
                    """;

            // when / then (no exception)
            service.validateTemplateContent(template);
        }

        @Test
        void givenTextWithParenthesisAfterT_whenValidate_thenAcceptsTemplate() {
            // given — team abbreviation patterns like "T (Alpha)" should not be blocked
            String template = """
                    <html><body>
                    <span>T (Alpha Team)</span>
                    <span>Team T (Home)</span>
                    </body></html>
                    """;

            // when / then (no exception)
            service.validateTemplateContent(template);
        }
    }
}
