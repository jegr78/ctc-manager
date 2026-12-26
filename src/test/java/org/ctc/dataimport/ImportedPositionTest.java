package org.ctc.dataimport;

import org.ctc.domain.model.RaceOutcome;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class ImportedPositionTest {

    @ParameterizedTest
    @CsvSource({"5, 5, FINISHED", "2.0, 2.0, FINISHED", "DNS, 0, DNS", "dns, 0, DNS", "11 DNF, 11, DNF", "' 11  dnf ', 11, DNF",
            "DNF, DNF, FINISHED", "3 DSQ, 3 DSQ, FINISHED"})
    void givenPositionCell_whenParsing_thenSeparateTheOutcome(String cell, String position, RaceOutcome outcome) {
        // when
        var parsed = ImportedPosition.parse(cell);

        // then
        assertThat(parsed).as("anything unknown stays and fails as a number").isEqualTo(new ImportedPosition(position, outcome));
    }
}
