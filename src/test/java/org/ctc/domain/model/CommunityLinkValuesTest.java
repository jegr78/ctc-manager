package org.ctc.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.ctc.domain.exception.CommunityLinkException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class CommunityLinkValuesTest {

    @Test
    void givenTypedValues_whenChecking_thenTheStoredFormHasNoOuterSpacesAndAnAsciiAddress() {
        // when
        var values = CommunityLinkValues.of("  Test\n  Racing\u0000 YT ", " https://m\u00FCller.example/\u00E4 ");

        // then
        assertThat(values).isEqualTo(new CommunityLinkValues("Test Racing YT", "https://xn--mller-kva.example/%C3%A4"));
        assertThat(CommunityLinkValues.of(values.name(), values.url())).as("checking again changes nothing").isEqualTo(values);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  ", "javascript:alert(1)", "ftp://example.test/a", "example.test", "https://", "https://user:secret@example.test/", "https://stra\u00DFe.example/"})
    void givenNoPlainWebAddress_whenChecking_thenOnlyTheAddressIsRefused(String url) {
        // when / then
        assertThatThrownBy(() -> CommunityLinkValues.of("Test", url)).isInstanceOfSatisfying(CommunityLinkException.class,
                refused -> assertThat(refused.getErrors()).containsOnlyKeys("url"));
    }

    @Test
    void givenTooLongValues_whenChecking_thenBothFieldsNameTheirLimit() {
        // given
        String url = "https://example.test/";

        // when / then
        assertThat(CommunityLinkValues.of("x".repeat(80), url + "x".repeat(500 - url.length())).url()).hasSize(500);
        assertThatThrownBy(() -> CommunityLinkValues.of("x".repeat(81), url + "x".repeat(501 - url.length())))
                .isInstanceOfSatisfying(CommunityLinkException.class, refused -> {
                    assertThat(refused.getErrors().get("name")).contains("80");
                    assertThat(refused.getErrors().get("url")).contains("500");
                });
    }

    @Test
    void givenNameWithDirectionMarks_whenChecking_thenTheyAreRemovedAndAJoinedEmojiStays() {
        // when / then
        assertThat(CommunityLinkValues.of("\u202ETest\u2066 \u200FRacing\u2069\u061C\u202C", "https://example.test/").name()).isEqualTo("Test Racing");
        String family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67";
        assertThat(CommunityLinkValues.of(family, "https://example.test/").name()).isEqualTo(family);
    }

    @ParameterizedTest
    @ValueSource(strings = {" \u0001 ", "\u200B", "\u200D", "\u202E\u202C", "\u00A0", "\u3164", "\u2800", "\uFEFF\u2060", "\uFE0F"})
    void givenNameWithoutAVisibleCharacter_whenChecking_thenTheNameIsRefused(String name) {
        // when / then
        assertThatThrownBy(() -> CommunityLinkValues.of(name, "https://example.test/")).isInstanceOfSatisfying(CommunityLinkException.class,
                refused -> assertThat(refused.getErrors()).containsOnlyKeys("name"));
    }
}
