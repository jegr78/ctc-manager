package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class SignupTextTest {

    @Test
    void givenUnevenSpacesAndDecomposedLetters_whenNormalised_thenOneFormRemains() {
        // when / then
        assertThat(SignupText.normalized("  Team\u00A0 \u3000Mu\u0308ller ")).isEqualTo("Team M\u00FCller");
        assertThat(SignupText.normalized("Team \uD83C\uDFCE\uFE0F")).isEqualTo("Team \uD83C\uDFCE\uFE0F");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "\u00A0", "\u3164", "\u2800", "\u1160\uFFA0"})
    void givenOnlyBlankLookingCharacters_whenNormalised_thenNothingRemains(String text) {
        // when / then
        assertThat(SignupText.normalized(text)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\u200B", "Team\nTwo", "Team\tTwo", "Team\u202Eowt", "Team\u2028Two", "Team\u2029Two", "Team\u0000", "Team\uFEFF", "Team\uD83C"})
    void givenControlFormatOrBrokenCharacter_whenChecked_thenItIsFound(String text) {
        // when / then
        assertThat(SignupText.hasForbiddenCharacter(text)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"M\u00FCller", "Team \uD83C\uDFCE\uFE0F", "\u30C1\u30FC\u30E0", "#1", "O'Neil-Smith"})
    void givenOrdinaryName_whenChecked_thenItIsAccepted(String text) {
        // when / then
        assertThat(SignupText.hasForbiddenCharacter(text)).isFalse();
        assertThat(SignupText.hasLetterOrDigit(text)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"---", "\uD83C\uDFCE\uFE0F", "."})
    void givenNameWithoutLetterOrDigit_whenChecked_thenItHasNone(String text) {
        // when / then
        assertThat(SignupText.hasLetterOrDigit(text)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Team\uFE0F", "Te\uFE00am", "Te\u034Fam"})
    void givenInvisibleMark_whenCompared_thenOnlyTheKeyIgnoresIt(String text) {
        // when / then
        assertThat(SignupText.key(text)).isEqualTo(SignupText.key("Team"));
        assertThat(SignupText.normalized(text)).isEqualTo(text);
    }

    @ParameterizedTest
    @CsvSource({"Stra\u00DFe,STRASSE", "\uFF34\uFF25\uFF21\uFF2D,team", "\uFB01n,FIN", "\u039F\u0394\u039F\u03A3,\u03BF\u03B4\u03BF\u03C3"})
    void givenNamesThatDifferInCaseOrWidth_whenCompared_thenTheirKeysAreEqual(String first, String second) {
        // when / then
        assertThat(SignupText.key(first)).isEqualTo(SignupText.key(second));
        assertThat(SignupText.key(first)).isNotEqualTo(SignupText.key(second + "2"));
    }
}
