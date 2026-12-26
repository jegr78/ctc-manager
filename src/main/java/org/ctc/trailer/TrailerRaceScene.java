package org.ctc.trailer;

import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.PickPublicationContent;
import org.ctc.domain.model.RaceDistanceUnit;

/**
 * One track + car and settings scene; identical legs of a pairing share it. The only race of a pairing has no number. The group is null in a phase
 * without groups and in {@link TrailerPlanService#checklist}.
 */
public record TrailerRaceScene(UUID raceId, String pairingLabel, String homeTeam, String awayTeam, String homeLogo,
                               String awayLogo, List<Integer> legNumbers, PickPublicationContent content, UUID trackId,
                               String trackName, String trackShortName, UUID carId, String carName, String homeStanding,
                               String awayStanding, RaceDistanceUnit distanceUnit, String groupName) {

    public TrailerRaceScene {
        legNumbers = List.copyOf(legNumbers);
    }
}
