package org.ctc.dataimport;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.commons.text.similarity.LevenshteinDistance;
import org.ctc.domain.model.RaceSlipstream;
import org.ctc.domain.model.RaceStartType;

/**
 * One race tab of a lobby settings spreadsheet. Every value the tab leaves out or spells in an unknown way is null. The tyre texts
 * are what {@code PickTyreText} reads.
 */
public record LobbySheet(String tab, Room room, String roomName, String track, Integer laps, Integer minutes, String weather,
                         String weatherProblem, String timeOfDay, Boolean equalConditions, Integer timeMultiplier, RaceStartType startType,
                         RaceSlipstream slipstream, Integer tyreWear, Integer fuelConsumption, Integer refuelingSpeed,
                         String initialFuel, Integer requiredPitStops, String availableTyres, String mandatoryTyres) {

    /** What the room name states, for example "CTC - 2025 - MD1 - CLR vs. TCR". */
    public record Room(int year, String matchday, String home, String away) { }

    private static final String GENERAL = "general";
    private static final String TRACK = "tracksettings";
    private static final String TIME_WEATHER = "timeweathersettings";
    private static final String RACE = "racesettings";
    private static final String REGULATION = "regulationsettings";
    private static final Set<String> SECTIONS = Set.of(GENERAL, TRACK, TIME_WEATHER, RACE, REGULATION, "qualifiersettings",
            "penaltysettings", "drivingoptionslimitations");
    /** The name of a matchday can hold separators too, as in "Places 5-8 - Match 1 - Race 2"; the last one before the teams counts. */
    private static final Pattern ROOM = Pattern.compile("CTC\\s+[-–]\\s+(\\d{4})\\s+[-–]\\s+(.+)\\s+[-–]\\s+(.+?)\\s+vs\\.?\\s+(.+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMBER = Pattern.compile("(\\d{1,4})\\s*(x|laps?|litres?/sec|minute\\(s\\)|minutes?)?", Pattern.CASE_INSENSITIVE);

    /** The patterns below take far too long for a prepared cell of thousands of characters. */
    private static final int MAX_ROOM_NAME = 200;
    private static final Pattern RACE_AFTER_TEAMS = Pattern.compile("(.+) - ((?:Race|Leg) \\d)", Pattern.CASE_INSENSITIVE);
    private static final String PRESET_WEATHER = "presetweather";
    private static final String CUSTOM_WEATHER = "customweather";
    private static final LevenshteinDistance TYPOS = new LevenshteinDistance(2);

    /** Null when the tab holds no lobby settings. */
    public static LobbySheet parse(String tab, List<List<Object>> rows) {
        var values = new HashMap<String, String>();
        String section = "";
        for (var row : rows) {
            String label = key(cell(row, 0));
            String value = cell(row, 1);
            if (SECTIONS.contains(label) && value.isEmpty()) section = label;
            else if (!value.isEmpty()) values.putIfAbsent(section + "/" + label, value);
        }
        // Sheets before 2026 name the row of the mandatory compounds like the later switch under "Race Settings".
        String mandatoryTyres = tyres(values, values.containsKey(REGULATION + "/requiredtyretype") ? "/requiredtyretype" : "/requiredtyretypechange");
        values.values().removeIf(LobbySheet::isDash);
        String roomName = values.get(GENERAL + "/roomname");
        if (roomName == null || values.keySet().stream().noneMatch(name -> name.startsWith(TRACK))) return null;
        String equal = values.get(TIME_WEATHER + "/equalconditionsmode");
        return new LobbySheet(tab, room(roomName), roomName, values.get(TRACK + "/track"),
                number(values.get(TRACK + "/nooflaps")), number(values.get(TRACK + "/timelimit")), weather(values), weatherProblem(values),
                values.getOrDefault(TIME_WEATHER + "/timeottheday", values.get(TIME_WEATHER + "/timeoftheday")),
                equal == null ? null : equal.equalsIgnoreCase("On"), number(values.get(TIME_WEATHER + "/variabletimespeedrate")),
                startType(values.get(RACE + "/starttype")), slipstream(values.get(RACE + "/slipstreamstrength")),
                number(values.get(RACE + "/tyrewearrate")), number(values.get(RACE + "/fuelconsumptionrate")),
                number(values.get(RACE + "/refuellingspeed")), values.get(RACE + "/initialfuel"),
                number(values.get(RACE + "/minimumnoofpitstops")), tyres(values, "/usabletyretypes"), mandatoryTyres);
    }

    /** A race distance states laps or minutes; a tab with both or neither states none. */
    public boolean hasDistance() { return (laps == null) != (minutes == null); }

    /** Letters and digits in lower case, so spacing and punctuation of a name do not matter. */
    static String key(String text) {
        return java.text.Normalizer.normalize(text == null ? "" : text, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static String cell(List<Object> row, int index) {
        return index < row.size() && row.get(index) != null ? row.get(index).toString().strip() : "";
    }

    /** Also reads "MD5- A vs. B", which lacks a space, and "Final - A vs. B - Race 1", whose race belongs to the matchday. */
    private static Room room(String name) {
        if (name.length() > MAX_ROOM_NAME) return null;
        var match = ROOM.matcher(name.strip().replaceAll("\\s++[-–]\\s*+|[-–]\\s++", " - "));
        if (!match.matches()) return null;
        var numbered = RACE_AFTER_TEAMS.matcher(match.group(4));
        boolean raceLast = numbered.matches();
        return new Room(Integer.parseInt(match.group(1)), raceLast ? match.group(2) + " - " + numbered.group(2) : match.group(2),
                match.group(3), raceLast ? numbered.group(1) : match.group(4));
    }

    private static Integer number(String text) {
        var match = NUMBER.matcher(text == null ? "" : text);
        return match.matches() ? Integer.valueOf(match.group(1)) : null;
    }

    /** Written like a confirmed pick, "Preset S06" or "Custom ...", with the text of the sheet. */
    private static String weather(Map<String, String> values) {
        String method = weatherMethod(values);
        String text = method == null ? null : values.get(TIME_WEATHER + "/" + method);
        if (text == null) return null;
        return (method.equals(PRESET_WEATHER) ? "Preset " : "Custom ") + text;
    }

    /** Why the weather a sheet mentions cannot be read, or null when it was read or the sheet mentions none. */
    private static String weatherProblem(Map<String, String> values) {
        if (weather(values) != null) return null;
        String stated = values.get(TIME_WEATHER + "/weatherselectionmethod");
        if (stated != null) {
            return weatherMethod(values) == null ? "the sheet states the unknown selection method \"" + stated + "\""
                    : "the sheet states \"" + stated + "\" without its value";
        }
        String value = values.getOrDefault(TIME_WEATHER + "/" + PRESET_WEATHER, values.get(TIME_WEATHER + "/" + CUSTOM_WEATHER));
        return value == null ? null : "the sheet states \"" + value + "\" without a selection method";
    }

    /** The row that holds the weather. Two typos in the name of the method are fine, the two names differ by more. */
    private static String weatherMethod(Map<String, String> values) {
        String stated = key(values.get(TIME_WEATHER + "/weatherselectionmethod"));
        for (String method : List.of(PRESET_WEATHER, CUSTOM_WEATHER)) if (TYPOS.apply(stated, method) >= 0) return method;
        return null;
    }

    private static RaceStartType startType(String text) {
        for (var type : RaceStartType.values()) if (type.getLabel().equalsIgnoreCase(text)) return type;
        return null;
    }

    private static RaceSlipstream slipstream(String text) {
        for (var strength : RaceSlipstream.values()) if (strength.getLabel().equalsIgnoreCase(text)) return strength;
        return null;
    }

    private static String tyres(Map<String, String> values, String row) {
        String text = values.get(REGULATION + row);
        if (text == null) return null;
        return isDash(text) ? "None" : text.replaceAll("(?i)\\bIntermediate\\b", "I").replaceAll("(?i)\\bWet\\b", "W");
    }

    private static boolean isDash(String text) { return text.matches("[-–]+"); }
}
