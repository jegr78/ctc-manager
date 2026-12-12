package org.ctc.domain.service;

import java.util.List;
import org.ctc.domain.model.InfoGraphicContent;

/** Default info graphic sets an admin can add to a season: the 2026 Canva slides and their 2027 rulebook revision. */
public enum InfoGraphicDefaults {
    CTC_2026("2026 (Canva slides)", List.of(
            graphic("Quick", "Facts", "Game On!", true, """
                    14 Teams in total from 10 Communities
                    1 Common League for the Regular Season
                    8 Match Days for the Regular Season (Feb - Sep)
                    Top 8 advance to the Knockout Tournament (Oct - Dec)
                    Rest continues with Placement Matches (Oct - Dec)
                    Grand Final in December
                    1 Race per Match Day - 40 to 50 Minutes
                    Home Team decides the Match Day Settings (Car, Track, Weather, Multipliers for Fuel, Tyres & Refuel, Available & Mandatory Tyre Compounds)
                    Common Car Pool for all Teams for the Season"""),
            graphic("Lobby", "Host", "Cheat Sheet", false, """
                    Prepare and save lobby settings
                    Open lobby and share Room ID
                    Start qualifying after the race director's announcement
                    Start race after the race director's announcement
                    Save the replay after the race"""),
            graphic("Race", "Director", "Cheat Sheet", false, """
                    Check lobby settings
                    Announce the qualifying start and make sure everyone is ticked in
                    Take screenshots of the qualifying result
                    Announce the race start after the end of the qualifying session (max. 2 minutes break)
                    Save the replay after the race
                    Take screenshots of the race result
                    Share all screenshots in the Discord matchday channel
                    Share the replay"""))),
    CTC_2027("2027 (Rulebook 2027)", List.of(
            graphic("Quick", "Facts", "Game On!", true, """
                    Team vs. Team - 6 Drivers per Team in every Match
                    8 Match Days for the Regular Season (Mar - Nov, Summer Break in July)
                    League Format set after the Sign-up Deadline
                    Grand Final in December
                    1 Race per Match Day - 40 to 50 Minutes after 10 Minutes Qualifying
                    Home Team decides the Match Day Settings (Car, Track, Start Type, Slipstream, Time & Weather, Multipliers for Fuel, Tyres & Refuel, Tyre Family, Available & Mandatory Tyres, Pit Stops)
                    Common Car Pool of Categories & One-Makes - each Entry once per Team per Season"""),
            graphic("Lobby", "Host", "Cheat Sheet", false, """
                    Prepare and save the lobby settings (Rulebook §05)
                    Private room named "CTC - 2027 - MD# - Team A vs. Team B"
                    Open the lobby at the announced time and share the Room ID
                    Start qualifying after the race director's announcement
                    Start the race after the race director's announcement
                    Save the replay after the race"""),
            graphic("Race", "Director", "Cheat Sheet", false, """
                    Check the lobby settings against the published match settings
                    Announce the warm-up 5 minutes after the lobby opens (10 minutes practice)
                    Announce the qualifying start and make sure everyone is ticked in
                    Take screenshots of the qualifying result
                    Announce the race start after qualifying (max. 2 minutes break)
                    Save the replay and take screenshots of the race result
                    Share all screenshots and the replay in the Discord match channel""")));

    private final String label;
    private final List<Graphic> graphics;

    InfoGraphicDefaults(String label, List<Graphic> graphics) {
        this.label = label;
        this.graphics = graphics;
    }

    public String label() {
        return label;
    }

    public List<Graphic> graphics() {
        return List.copyOf(graphics);
    }

    private static Graphic graphic(String line1, String line2, String footer, boolean stream, String bullets) {
        return new Graphic(InfoGraphicContent.of(line1, line2, footer, bullets), stream);
    }

    public record Graphic(InfoGraphicContent content, boolean showInStream) {
    }
}
