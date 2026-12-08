package org.ctc.racecast;

import java.util.Arrays;
import java.util.Optional;

/** The broadcast graphics the league service offers per leg, named as racecast's graphic slots. */
public enum RacecastGraphics {
    OVERLAY("Overlay", "overlay"),
    LINEUPS("Lineups", "lineups"),
    RACE_INFO("Race Info", "race-info"),
    LOBBY_SETTINGS("Lobby Settings", "lobby-settings"),
    MATCHUPS("Matchups", "matchups"),
    SCHEDULE("Schedule", "schedule"),
    POWER_RANKINGS("Power Rankings", "power-rankings"),
    STANDINGS("Standings", "standings");

    private final String displayName;
    private final String slug;

    RacecastGraphics(String displayName, String slug) {
        this.displayName = displayName;
        this.slug = slug;
    }

    public String displayName() {
        return displayName;
    }

    public String slug() {
        return slug;
    }

    public static Optional<RacecastGraphics> bySlug(String slug) {
        return Arrays.stream(values()).filter(graphic -> graphic.slug.equals(slug)).findFirst();
    }
}
