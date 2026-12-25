package org.ctc.domain.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.LineupWindowKind;
import org.springframework.stereotype.Service;

/**
 * Lineup intake for one leg opens with its first confirmed settings publication or a management decision, and teams
 * may submit until one hour before the leg's start.
 */
@Service
@RequiredArgsConstructor
public class LineupWindowPolicy {
    public static final ZoneId ZONE = ZoneId.of("Europe/Berlin");
    public static final Duration LEAD = Duration.ofHours(1);
    private final Clock clock;

    public Decision assess(Context context) { return assessAt(context, clock.instant()); }

    public Decision assessAt(Context context, Instant at) {
        if (!context.targetValid()) return new Decision(false, "The race is not open for lineups", null);
        Instant deadline = deadline(context.start());
        if (context.override() == LineupWindowKind.CLOSE) return new Decision(false, "Management closed lineups for this race", deadline);
        if (context.override() == null && !context.settingsPublished()) {
            return new Decision(false, "Opens when the settings for this race are published", deadline);
        }
        if (deadline != null && !at.isBefore(deadline)) return new Decision(false, "The lineup deadline has passed", deadline);
        return new Decision(true, deadline == null ? "Open, no start time scheduled" : "Open until the deadline", deadline);
    }

    /** One elapsed hour before the start, or null without a start time. */
    public static Instant deadline(Instant start) {
        return start == null ? null : start.minus(LEAD);
    }

    public record Context(boolean targetValid, boolean settingsPublished, LineupWindowKind override, Instant start) { }
    public record Decision(boolean editable, String reason, Instant deadline) { }
}
