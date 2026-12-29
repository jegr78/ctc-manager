package org.ctc.sitegen;

import java.util.Map;

/** What a page shows, for search engines and shared links; the layout puts the title in front of it. */
final class SiteDescriptions {

    static final String HOME = "Community Team Cup, a Gran Turismo 7 team league. Standings, results, teams, drivers and statistics of every season.";

    private static final Map<String, String> BY_TEMPLATE = Map.ofEntries(
            Map.entry("site/index", HOME),
            Map.entry("site/calendar", "Upcoming events of the Community Team Cup in your timezone, with links to subscribe."),
            Map.entry("site/signup", "Sign up your team for the Community Team Cup, a Gran Turismo 7 team league."),
            Map.entry("site/teams", "All teams of the Community Team Cup with their results over all seasons."),
            Map.entry("site/drivers", "All drivers of the Community Team Cup with their results over all seasons."),
            Map.entry("site/alltime-standings", "All-time table of the Community Team Cup teams in Gran Turismo 7."),
            Map.entry("site/alltime-driver-ranking", "All-time points ranking of the Community Team Cup drivers in Gran Turismo 7."),
            Map.entry("site/statistics", "Cars, tracks, conditions and winners of the Community Team Cup races in Gran Turismo 7."),
            Map.entry("site/archive", "All seasons of the Community Team Cup with their champions."),
            Map.entry("site/links", "Channels and communities around the Community Team Cup."),
            Map.entry("site/standings", "Community Team Cup table with points, wins and score difference."),
            Map.entry("site/matchdays", "All matchdays of this Community Team Cup season with their matches."),
            Map.entry("site/matchday", "Matches, races and driver results of this Community Team Cup matchday."),
            Map.entry("site/driver-ranking", "Driver points of this Community Team Cup season in Gran Turismo 7."),
            Map.entry("site/playoff-bracket", "Bracket, results and final places of the Community Team Cup."),
            Map.entry("site/incidents", "Published incident reports and stewards' rulings of the Community Team Cup."),
            Map.entry("site/info", "Rules and facts about this Community Team Cup season."),
            Map.entry("site/team-profile", "Record, drivers and results of this team in the Community Team Cup."),
            Map.entry("site/driver-profile", "Results, points and race history of this driver in the Community Team Cup."),
            Map.entry("site/team-career", "Results of this team over all seasons of the Community Team Cup."),
            Map.entry("site/driver-career", "Results of this driver over all seasons of the Community Team Cup."));

    private SiteDescriptions() {
    }

    static String of(String template) {
        return BY_TEMPLATE.getOrDefault(template, HOME);
    }
}
