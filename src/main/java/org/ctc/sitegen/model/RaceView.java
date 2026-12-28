package org.ctc.sitegen.model;

import java.util.List;
import org.ctc.domain.model.Broadcast;
import org.ctc.domain.model.RaceOutcome;

public record RaceView(String homeTeamShortName, String awayTeamShortName, String track, String car, int homeTotal,
                       int awayTotal, boolean hasResults,
                       boolean homeTeamWon, boolean awayTeamWon,
                       List<ResultView> results, String poolEntryLabel, org.ctc.domain.model.RacePenaltyTotals penaltyTotals,
                       boolean tieBreak, boolean scoreOnly, String groupName, String raceNumber, Details details) {

    public RaceView(String homeTeamShortName, String awayTeamShortName, String track, String car, int homeTotal,
                    int awayTotal, boolean hasResults, boolean homeTeamWon, boolean awayTeamWon,
                    List<ResultView> results, String poolEntryLabel, org.ctc.domain.model.RacePenaltyTotals penaltyTotals) {
        this(homeTeamShortName, awayTeamShortName, track, car, homeTotal, awayTotal, hasResults, homeTeamWon, awayTeamWon,
                results, poolEntryLabel, penaltyTotals, false, false, null, null, Details.NONE);
    }

    public RaceView inGroup(String group) {
        return new RaceView(homeTeamShortName, awayTeamShortName, track, car, homeTotal, awayTotal, hasResults, homeTeamWon, awayTeamWon,
                results, poolEntryLabel, penaltyTotals, tieBreak, scoreOnly, group, raceNumber, details);
    }

    public RaceView numbered(String number) {
        return new RaceView(homeTeamShortName, awayTeamShortName, track, car, homeTotal, awayTotal, hasResults, homeTeamWon, awayTeamWon,
                results, poolEntryLabel, penaltyTotals, tieBreak, scoreOnly, groupName, number, details);
    }

    public RaceView detailed(Details added) {
        return new RaceView(homeTeamShortName, awayTeamShortName, track, car, homeTotal, awayTotal, hasResults, homeTeamWon, awayTeamWon,
                results, poolEntryLabel, penaltyTotals, tieBreak, scoreOnly, groupName, raceNumber, added);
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

    public String homeOutcome() { return outcome(homeTeamWon, awayTeamWon); }

    public String awayOutcome() { return outcome(awayTeamWon, homeTeamWon); }

    private static String outcome(boolean won, boolean lost) { return won ? "match-team-winner" : lost ? "match-team-beaten" : ""; }

    /** Whether the card shows a score, which a match without driver results has after a quick score. */
    public boolean isScored() { return hasResults || scoreOnly; }

    /** Whether the score belongs to several races, not to this one alone. */
    public boolean isMatchScore() { return scoreOnly && raceNumber != null; }

    public boolean isTeamOnlyResult() { return hasResults && results.isEmpty(); }

	public String getScore() {
		return homeTotal + " : " + awayTotal;
	}

    /** What the card shows around the result: anchor, start, pages and looks of both teams, other races of the match and its broadcast or null. */
    public record Details(String anchor, SiteTime start, String homeTeamUrl, String awayTeamUrl, TeamLook home, TeamLook away,
                          List<RaceLink> otherRaces, Broadcast broadcast) {
        static final Details NONE = new Details(null, null, null, null, TeamLook.UNKNOWN, TeamLook.UNKNOWN, List.of(), null);

        public Details {
            otherRaces = List.copyOf(otherRaces);
        }

        public String getStyle() {
            return "--home:" + home.color() + ";--away:" + away.color();
        }
    }

    public record RaceLink(String label, String url) {
    }

	public record ResultView(String driverPsnId, String teamShortName, String scoringTeamShortName,
	                         int position, int qualiPosition,
	                         boolean fastestLap, int pointsTotal, String driverProfileUrl, RaceOutcome outcome, int recordedPosition, String teamUrl) {
        public ResultView(String driverPsnId, String teamShortName, String scoringTeamShortName, int position, int qualiPosition,
                          boolean fastestLap, int pointsTotal, String driverProfileUrl) {
            this(driverPsnId, teamShortName, scoringTeamShortName, position, qualiPosition, fastestLap, pointsTotal, driverProfileUrl, RaceOutcome.FINISHED, position, null);
        }
        public String getClassificationLabel() { return outcome == RaceOutcome.FINISHED ? Integer.toString(position) : outcome.name(); }
        public String getQualiLabel() { return qualiPosition > 0 ? Integer.toString(qualiPosition) : "–"; }
	}
}
