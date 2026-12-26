package org.ctc.sitegen.model;

import java.util.List;
import org.ctc.domain.model.RaceOutcome;

public record RaceView(String homeTeamShortName, String awayTeamShortName, String track, String car, int homeTotal,
                       int awayTotal, boolean hasResults,
                       boolean homeTeamWon, boolean awayTeamWon,
                       List<ResultView> results, String poolEntryLabel, org.ctc.domain.model.RacePenaltyTotals penaltyTotals,
                       boolean tieBreak, String groupName, String raceNumber) {

    public RaceView(String homeTeamShortName, String awayTeamShortName, String track, String car, int homeTotal,
                    int awayTotal, boolean hasResults, boolean homeTeamWon, boolean awayTeamWon,
                    List<ResultView> results, String poolEntryLabel, org.ctc.domain.model.RacePenaltyTotals penaltyTotals) {
        this(homeTeamShortName, awayTeamShortName, track, car, homeTotal, awayTotal, hasResults, homeTeamWon, awayTeamWon,
                results, poolEntryLabel, penaltyTotals, false, null, null);
    }

    public RaceView inGroup(String group) {
        return new RaceView(homeTeamShortName, awayTeamShortName, track, car, homeTotal, awayTotal, hasResults, homeTeamWon, awayTeamWon,
                results, poolEntryLabel, penaltyTotals, tieBreak, group, raceNumber);
    }

    public RaceView numbered(String number) {
        return new RaceView(homeTeamShortName, awayTeamShortName, track, car, homeTotal, awayTotal, hasResults, homeTeamWon, awayTeamWon,
                results, poolEntryLabel, penaltyTotals, tieBreak, groupName, number);
    }

    /** "Race 2 · Group 1"; null for the only race of a pairing in a phase without groups. */
    public String getHeading() {
        if (raceNumber == null || groupName == null) return raceNumber == null ? groupName : raceNumber;
        return raceNumber + " · " + groupName;
    }

    /** Names the card for screen readers, because the only race of a pairing has no heading. */
    public String getAccessibleName() {
        return homeTeamShortName + " vs " + awayTeamShortName + (raceNumber == null ? "" : ", " + raceNumber);
    }

    public boolean isTeamOnlyResult() { return hasResults && results.isEmpty(); }

	public String getScore() {
		return homeTotal + " : " + awayTotal;
	}

	public record ResultView(String driverPsnId, String teamShortName, String scoringTeamShortName,
	                         int position, int qualiPosition,
	                         boolean fastestLap, int pointsTotal, String driverProfileUrl, RaceOutcome outcome, int recordedPosition) {
        public ResultView(String driverPsnId, String teamShortName, String scoringTeamShortName, int position, int qualiPosition,
                          boolean fastestLap, int pointsTotal, String driverProfileUrl) {
            this(driverPsnId, teamShortName, scoringTeamShortName, position, qualiPosition, fastestLap, pointsTotal, driverProfileUrl, RaceOutcome.FINISHED, position);
        }
        public String getClassificationLabel() { return outcome == RaceOutcome.FINISHED ? Integer.toString(position) : outcome.name(); }
        public String getQualiLabel() { return qualiPosition > 0 ? Integer.toString(qualiPosition) : "–"; }
	}
}
