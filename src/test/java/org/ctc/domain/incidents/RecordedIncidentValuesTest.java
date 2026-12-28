package org.ctc.domain.incidents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.IntStream;
import org.ctc.domain.exception.RecordedIncidentException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RecordedIncidentValuesTest {

    @Test
    void givenTextsFromABrowser_whenChecking_thenLineBreaksAreOneCharacterAndBlanksAreAbsent() {
        // when
        var values = RecordedIncidentValues.of(" Lap 3,\r\n\r\nturn  1 ", "Alpha 1 · T-ALF\r\n\r\n Bravo 1 · T-BRV \r\nAlpha 1 · T-ALF",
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

    @Test
    void givenCheckedValues_whenCheckingThemAgain_thenNothingChanges() {
        // given
        var values = RecordedIncidentValues.of(" Lap\t3 \u0001 ", "\u0001 A \r\u0001\n B", "\u0001 x\r\r\n", " a \u2028 b", "\u0001 ok", LocalDate.of(2025, 3, 1),
                "https://example.test/\u00FC%20x", "https://example.test/%7e");

        // when / then
        assertThat(RecordedIncidentValues.of(values.location(), values.involvedDrivers(), values.description(), values.analysis(), values.decision(),
                values.decisionDate(), values.evidenceLinks(), values.sourceUrl())).isEqualTo(values);
    }

    @Test
    void givenTakenNumbers_whenAskingForTheNext_thenItNeverLeavesTheRange() {
        // given
        var all = IntStream.rangeClosed(1, 9999).boxed().toList();

        // when / then
        assertThat(RecordedIncidentValues.nextNumber(List.of())).isEqualTo(1);
        assertThat(RecordedIncidentValues.nextNumber(List.of(2, 5))).as("after the highest").isEqualTo(6);
        assertThat(RecordedIncidentValues.nextNumber(List.of(1, 2, 4, 9999))).as("the lowest free one").isEqualTo(3);
        assertThat(RecordedIncidentValues.nextNumber(all)).as("no number left").isNull();
    }

    @Test
    void givenOnlyControlCharactersAsDecision_whenChecking_thenThereIsNone() {
        // when / then
        assertThat(RecordedIncidentValues.of(null, null, "Report", null, "\u0001", null, null, null).decision()).isNull();
    }

    @ParameterizedTest
    @ValueSource(ints = {1999, 2100, 20255})
    void givenImplausibleYear_whenChecking_thenTheDateIsRefused(int year) {
        // when / then
        assertThatThrownBy(() -> RecordedIncidentValues.of(null, null, "Report", null, "Decision", LocalDate.of(year, 3, 1), null, null))
                .isInstanceOfSatisfying(RecordedIncidentException.class, refused -> assertThat(refused.getErrors()).containsOnlyKeys("decisionDate"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://example.test/a b", "https://example..test/", "https://example.test\\@other.test/"})
    void givenAddressThatIsNotValid_whenChecking_thenTheMessageSaysSo(String link) {
        // when / then
        assertThatThrownBy(() -> RecordedIncidentValues.of(null, null, "Report", null, null, null, link, link))
                .isInstanceOfSatisfying(RecordedIncidentException.class,
                        refused -> assertThat(refused.getErrors().values()).allSatisfy(message -> assertThat(message).contains("not a valid web address")));
    }

    @Test
    void givenAHostThatBrowsersReadDifferently_whenChecking_thenTheMessagesNameTheAsciiForm() {
        // given
        String link = "https://stra\u00DFe.example/a";

        // when / then
        assertThatThrownBy(() -> RecordedIncidentValues.of(null, null, "Report", null, null, null, link, link))
                .isInstanceOfSatisfying(RecordedIncidentException.class, refused -> assertThat(refused.getErrors()).containsOnlyKeys("evidenceLinks", "sourceUrl")
                        .allSatisfy((field, message) -> assertThat(message).contains("form that starts with xn--")));
    }

    @Test
    void givenValues_whenLoggingThem_thenNoTextAppears() {
        // when / then
        assertThat(description("Private report").toString()).doesNotContain("Private");
    }

    private static RecordedIncidentValues description(String text) {
        return RecordedIncidentValues.of(null, null, text, null, null, null, null, null);
    }
}
