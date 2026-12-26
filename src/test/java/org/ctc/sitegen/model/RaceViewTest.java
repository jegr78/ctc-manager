package org.ctc.sitegen.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RaceViewTest {

    @ParameterizedTest
    @CsvSource({",,", "Race 2,,Race 2", ",Group 1,Group 1", "Race 2,Group 1,Race 2 · Group 1"})
    void givenNumberAndGroup_whenHeading_thenOnlyWhatExistsIsNamed(String number, String group, String expected) {
        // given
        var race = new RaceView("T-H", "T-A", null, null, 0, 0, false, false, false, List.of(), null, null);

        // when / then
        assertThat(race.inGroup(group).numbered(number).getHeading()).isEqualTo(expected);
    }
}
