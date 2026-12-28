package org.ctc.domain.incidents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import org.ctc.domain.exception.RecordedIncidentException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RecordedIncidentValuesTest {

    @Test
    void givenTextsFromABrowser_whenChecking_thenLineBreaksAreOneCharacterAndBlanksAreAbsent() {
        // when
        var values = RecordedIncidentValues.of(" Lap 3,\r\nturn 1 ", "Alpha 1 · T-ALF\r\n\r\n Bravo 1 · T-BRV \r\nAlpha 1 · T-ALF",
                "First line\r\n\r\n- second\u0000 line\t\uD83C\uDFC1", "  ", "\r\n", null, " ", "");

        // then
        assertThat(values).isEqualTo(new RecordedIncidentValues("Lap 3, turn 1", "Alpha 1 · T-ALF\nBravo 1 · T-BRV",
                "First line\n\n- second line\t\uD83C\uDFC1", null, null, null, null, null));
    }

    @Test
    void givenTextAtTheLimitWithBrowserLineBreaks_whenChecking_thenOnlyALongerOneIsRefused() {
        // given
        String full = "x\r\n".repeat(1999) + "xx";

        // when / then
        assertThat(description(full).description()).hasSize(4000);
        assertThatThrownBy(() -> description(full + "x")).isInstanceOfSatisfying(RecordedIncidentException.class,
                refused -> assertThat(refused.getErrors()).containsOnlyKeys("description"));
    }

    @Test
    void givenSeveralInvalidValues_whenChecking_thenEveryFieldIsNamedAtOnce() {
        // when / then
        assertThatThrownBy(() -> RecordedIncidentValues.of("x".repeat(201), "x".repeat(2001), " ", "x".repeat(4001), null,
                LocalDate.of(2025, 3, 1), "https://example.test/a\nnot a link", "http://example.test/source"))
                .isInstanceOfSatisfying(RecordedIncidentException.class, refused -> assertThat(refused.getErrors())
                        .containsOnlyKeys("location", "involvedDrivers", "description", "analysis", "decisionDate", "evidenceLinks", "sourceUrl"));
    }

    @Test
    void givenWebLinks_whenChecking_thenEachIsKeptOnceInAscii() {
        // when
        var values = RecordedIncidentValues.of(null, null, "Report", null, null, null,
                " http://example.test/a?t=10s \n\nhttps://example.test/ü\nhttp://example.test/a?t=10s", "https://example.test/source#2");

        // then
        assertThat(RecordedIncidentValues.split(values.evidenceLinks())).containsExactly("http://example.test/a?t=10s", "https://example.test/%C3%BC");
        assertThat(values.sourceUrl()).isEqualTo("https://example.test/source#2");
    }

    @ParameterizedTest
    @ValueSource(strings = {"javascript:alert(1)", "data:text/html,x", "https:///path", "https://user:secret@example.test/", "ftp://example.test/a", "/relative", "https://example.test/a b"})
    void givenNoPlainWebLink_whenChecking_thenItIsRefusedAsEvidenceAndSource(String link) {
        // when / then
        assertThatThrownBy(() -> RecordedIncidentValues.of(null, null, "Report", null, null, null, link, link))
                .isInstanceOfSatisfying(RecordedIncidentException.class,
                        refused -> assertThat(refused.getErrors()).containsOnlyKeys("evidenceLinks", "sourceUrl"));
    }

    private static RecordedIncidentValues description(String text) {
        return RecordedIncidentValues.of(null, null, text, null, null, null, null, null);
    }
}
