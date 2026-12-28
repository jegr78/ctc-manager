package org.ctc.dataimport;

import java.util.regex.Pattern;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Race;

/** The usual names of bracket rounds in lobby rooms. They describe the round, so its stored name does not matter. */
final class LobbyRoomStage {

    private static final Pattern QUARTERFINAL = Pattern.compile("(?:qf|quarterfinals?)\\d?");
    private static final Pattern SEMIFINAL = Pattern.compile("(?:sf|semifinals?)\\d?");
    private static final Pattern FINAL = Pattern.compile("(?:grand)?final");
    private static final Pattern PLACE = Pattern.compile("(\\d{1,2})(?:st|nd|rd|th)place(?:final|match)?");
    private static final Pattern PLACEMENT = Pattern.compile("(?:pm|placement|placementmatch|placementmatches)\\d?");

    private LobbyRoomStage() {
    }

    /** Whether {@code stage}, a {@link LobbySheet#key}, names the round of the race. */
    static boolean names(String stage, Race race) {
        var round = race.getPlayoffMatchup() == null ? null : race.getPlayoffMatchup().getRound();
        boolean placementPhase = race.getMatchday().getPhase().getPhaseType() == PhaseType.PLACEMENT;
        if (PLACEMENT.matcher(stage).matches()) return placementPhase || round != null && round.getBestPlace() > 1;
        if (round == null) return false;
        int matchups = round.getMatchups().size();
        var place = PLACE.matcher(stage);
        if (place.matches()) return matchups == 1 && round.getBestPlace() == Integer.parseInt(place.group(1));
        if (placementPhase || round.getBestPlace() != 1) return false;
        return matchups == 4 && QUARTERFINAL.matcher(stage).matches() || matchups == 2 && SEMIFINAL.matcher(stage).matches()
                || matchups == 1 && FINAL.matcher(stage).matches();
    }
}
