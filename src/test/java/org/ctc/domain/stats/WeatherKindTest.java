package org.ctc.domain.stats;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class WeatherKindTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"Sunny|SUNNY", "cloudy|CLOUDY", " Rain |RAIN", "Preset S01|SUNNY", "Preset C06|CLOUDY", "R08|RAIN",
            "Custom S01, S14, S03|SUNNY", "Custom S02 - S04 - S06|SUNNY", "Custom C06,C02,C04|CLOUDY", "Custom R07, R06, R07 R07|RAIN",
            "Custom S01; C02; S03|CHANGING", "Custom S01,C06|CHANGING", "Custom R05 - S06 - R07|CHANGING", "Custom R08 R05 S01|CHANGING",
            "Custom S01; ?; S01|CHANGING", "Custom S01, Random, S01|CHANGING", "Custom All Random|CHANGING", "clear|CHANGING"})
    void givenStoredWeather_whenRead_thenItsKindIsNamed(String stored, WeatherKind kind) {
        assertThat(WeatherKind.of(stored)).isEqualTo(kind);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    void givenNoWeather_whenRead_thenItHasNoKind(String stored) {
        assertThat(WeatherKind.of(stored)).isNull();
    }
}
