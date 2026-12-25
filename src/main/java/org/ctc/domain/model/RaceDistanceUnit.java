package org.ctc.domain.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** How a season states the race distance. {@code RaceSettings.numberOfLaps} holds the number in either unit. */
@Getter
@RequiredArgsConstructor
public enum RaceDistanceUnit {
    LAPS("Laps", "Number of Laps", "Practice / Qualifier / Race"),
    MINUTES("Race time", "Race Duration (minutes)", "Practice / Qualifier / Endurance Race");

    private final String label;
    private final String fieldLabel;
    /** The GT7 room mode that races over this distance. */
    private final String roomMode;

    /** The number below {@link #getLabel()}, such as "12" or "25 min". */
    public String value(Integer distance) {
        if (distance == null) return null;
        return this == MINUTES ? distance + " min" : distance.toString();
    }

    /** The number with its unit, such as "12 Laps" or "25 min". */
    public String display(Integer distance) {
        return distance != null && this == LAPS ? distance + " Laps" : value(distance);
    }
}
