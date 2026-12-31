package org.ctc.domain.picks;

import java.util.List;
import org.ctc.domain.lineups.LineupChoice;
import org.ctc.domain.model.RosterRequest;

/** What a team manager sees of the roster; the driver of each request is loaded. */
public record RosterView(String team, String season, List<LineupChoice> active, List<LineupChoice> former,
                         List<RosterRequest> open, List<RosterRequest> rejected) {}
