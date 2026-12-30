package org.ctc.domain.lineups;

import java.util.List;
import org.ctc.domain.model.LineupPayload;

/** What a team member may see for one target: the committed lineup, the drivers to choose from and the window. */
public record LineupView(LineupTarget target, int lineupSize, LineupPayload current, boolean applied,
                         List<LineupChoice> choices) {
    public LineupView { choices = List.copyOf(choices); }
}
