package org.ctc.racecast;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class RacecastReferenceTest {

    @Test
    void givenMatchReference_whenFormattingAndParsing_thenRoundTripKeepsKindAndId() {
        // given
        var id = UUID.randomUUID();

        // when
        var parsed = RacecastReference.parse(RacecastReference.match(id).value());

        // then
        assertThat(RacecastReference.match(id).value()).as("match references name their kind").isEqualTo("match-" + id);
        assertThat(parsed).contains(RacecastReference.match(id));
    }

    @Test
    void givenPlayoffReference_whenParsing_thenKindIsPlayoff() {
        // given
        var id = UUID.randomUUID();

        // when
        var parsed = RacecastReference.parse(" playoff-" + id.toString().toUpperCase() + " ");

        // then
        assertThat(parsed).as("a pasted reference tolerates surrounding spaces and upper case")
                .contains(RacecastReference.playoff(id));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"match-", "match-not-a-uuid", "series-00000000-0000-0000-0000-000000000001",
            "match00000000-0000-0000-0000-000000000001", "match-00000000-0000-0000-0000-000000000001-x"})
    void givenMalformedReference_whenParsing_thenEmpty(String text) {
        // when / then
        assertThat(RacecastReference.parse(text)).as("'%s' is no reference", text).isEmpty();
    }
}
