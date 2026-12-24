package org.ctc.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PickSetupSnapshotTest {

    @Test
    void givenOnlyTheDefaultPitStops_whenAskingForASetup_thenThereIsNone() {
        // given
        var settings = new RaceSettings();
        settings.setNumberOfRequiredPitStops(0);

        // when / then
        assertThat(snapshot(settings).configured()).isFalse();
        settings.setNumberOfRequiredPitStops(1);
        assertThat(snapshot(settings).configured()).as("a chosen pit stop").isTrue();
        settings.setNumberOfRequiredPitStops(0);
        settings.setNumberOfLaps(12);
        assertThat(snapshot(settings).configured()).as("laps beside the default").isTrue();
    }

    private static PickSetupSnapshot snapshot(RaceSettings settings) {
        return new PickSetupSnapshot(null, null, null, RaceSettingsValues.from(settings));
    }
}
