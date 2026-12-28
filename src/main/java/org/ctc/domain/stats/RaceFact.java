package org.ctc.domain.stats;

import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.CarCategory;

/**
 * One race with a result as the public statistics count it. {@code car}, {@code track}, {@code laps}, {@code weather},
 * {@code timeOfDay} and {@code mandatoryTyres} are null when the race does not state them; {@code mandatoryTyres} is
 * empty when none are mandatory. {@code sides} is empty unless both teams are known.
 */
public record RaceFact(UUID raceId, UUID seasonId, UUID matchdayId, String matchday, String pairing, Car car, Track track, Integer laps,
                       WeatherKind weather, String timeOfDay, String mandatoryTyres, List<Side> sides, List<Start> starts) {

    public RaceFact {
        sides = List.copyOf(sides);
        starts = List.copyOf(starts);
    }

    public CarCategory category() { return car == null ? null : car.category(); }

    public record Car(UUID id, String name, String manufacturer, CarCategory category, String imageUrl) { }

    public record Track(UUID id, String name, String country, String imageUrl) { }

    /** A team of the race and the parent team it counts for over several seasons. */
    public record Side(UUID teamId, String team, UUID organisationId, String organisation, boolean won) { }

    /** A result that counts for the driver's figures. */
    public record Start(UUID driverId, String psnId, boolean won, boolean pole, boolean fastestLap, int points) { }
}
