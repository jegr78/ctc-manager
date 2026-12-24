package org.ctc.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RaceDistanceUnitTest {

    @Test
    void whenShowingADistance_thenEachUnitNamesItself() {
        assertThat(RaceDistanceUnit.LAPS.value(12)).isEqualTo("12");
        assertThat(RaceDistanceUnit.LAPS.display(12)).isEqualTo("12 Laps");
        assertThat(RaceDistanceUnit.MINUTES.value(25)).isEqualTo("25 min");
        assertThat(RaceDistanceUnit.MINUTES.display(25)).isEqualTo("25 min");
        assertThat(RaceDistanceUnit.LAPS.display(null)).isNull();
        assertThat(RaceDistanceUnit.MINUTES.display(null)).isNull();
    }
}
