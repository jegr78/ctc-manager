package org.ctc.sitegen;

import java.util.Locale;
import java.util.UUID;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PlayoffRound;
import org.ctc.domain.service.PlayoffBracketViewService;

/**
 * Every address of the public site, relative to its root unless said otherwise. Seasons, matchdays, groups, teams and
 * drivers appear by ID, so no rename changes an address; the words for page kinds and phase types are fixed.
 */
public final class SiteAddresses {

    public static final String STANDINGS = "standings";
    public static final String MATCHDAYS = "matchdays";
    public static final String DRIVER_RANKING = "driver-ranking";
    public static final String STATISTICS = "statistics.html";
    public static final String PLAYOFF = "playoff.html";

    private SiteAddresses() {
    }

    /** The pages every season has, for navigation. */
    public record SeasonPages(String standings, String matchdays, String incidents, String driverRanking, String info, String playoff,
                              String statistics) {
    }

    public static SeasonPages season(String seasonId) {
        String directory = seasonDirectory(seasonId) + "/";
        return new SeasonPages(directory + page(STANDINGS), directory + page(MATCHDAYS), directory + "incidents.html",
                directory + page(DRIVER_RANKING), directory + "info.html", directory + PLAYOFF, directory + STATISTICS);
    }

    public static SeasonPages season(UUID seasonId) {
        return season(seasonId.toString());
    }

    public static String seasonDirectory(UUID seasonId) {
        return seasonDirectory(seasonId.toString());
    }

    private static String seasonDirectory(String seasonId) {
        return "season/" + seasonId;
    }

    /** The file of a team, driver or matchday page in its folder. */
    public static String file(UUID id) {
        return id + ".html";
    }

    public static String page(String name) {
        return name + ".html";
    }

    public static String teamCareer(UUID teamId) {
        return "team/" + file(teamId);
    }

    public static String driverCareer(UUID driverId) {
        return "driver/" + file(driverId);
    }

    /** Below the season directory. */
    public static String team(UUID teamId) {
        return "team/" + file(teamId);
    }

    /** Below the season directory. */
    public static String driver(UUID driverId) {
        return "driver/" + file(driverId);
    }

    /** Below the season directory. */
    public static String matchday(UUID matchdayId) {
        return "matchday/" + file(matchdayId);
    }

    public static String inSeason(UUID seasonId, String page) {
        return seasonDirectory(seasonId) + "/" + page;
    }

    /** Below the season directory. */
    public static String playoffRound(PlayoffRound round) {
        return PLAYOFF + "#" + PlayoffBracketViewService.anchor(round);
    }

    /** The race on the page of its matchday, for regular and playoff races alike. */
    public static String race(UUID seasonId, UUID matchdayId, UUID raceId) {
        return inSeason(seasonId, matchday(matchdayId)) + "#" + raceAnchor(raceId);
    }

    public static String raceAnchor(UUID raceId) {
        return "race-" + raceId;
    }

    /** The name without extension of a page about one phase, such as {@code standings-regular}. */
    public static String ofPhase(String kind, PhaseType phase) {
        return kind + "-" + phase.name().toLowerCase(Locale.ENGLISH);
    }

    /** The name without extension of a page about one group of a phase. */
    public static String ofGroup(String kind, PhaseType phase, UUID groupId) {
        return ofPhase(kind, phase) + "-group-" + groupId;
    }

    /** The table of {@code base} after a matchday. */
    public static String after(String base, UUID matchdayId) {
        return base + "-after-" + file(matchdayId);
    }
}
