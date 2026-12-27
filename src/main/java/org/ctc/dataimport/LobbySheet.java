package org.ctc.dataimport;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.ctc.domain.model.PickTyre;
import org.ctc.domain.model.RaceSlipstream;
import org.ctc.domain.model.RaceStartType;

/** One race tab of a lobby settings spreadsheet. Every value the tab leaves out or spells in an unknown way is null. */
public record LobbySheet(String tab, Room room, String roomName, String track, Integer laps, Integer minutes, String weather,
                         String timeOfDay, Boolean equalConditions, Integer timeMultiplier, RaceStartType startType,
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
    private static final Pattern ROOM = Pattern.compile("CTC\\s+[-–]\\s+(\\d{4})\\s+[-–]\\s+(.+?)\\s+[-–]\\s+(.+?)\\s+vs\\.?\\s+(.+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMBER = Pattern.compile("(\\d{1,4})\\s*(x|laps?|litres?/sec|minute\\(s\\)|minutes?)?", Pattern.CASE_INSENSITIVE);

    /** Null when the tab holds no lobby settings. */
    public static LobbySheet parse(String tab, List<List<Object>> rows) {
        var values = new HashMap<String, String>();
        String section = "";
        for (var row : rows) {
            String label = key(cell(row, 0));
            String value = cell(row, 1);
            if (SECTIONS.contains(label) && value.isEmpty()) section = label;
            else if (!value.isEmpty() && !value.matches("[-–]+")) values.putIfAbsent(section + "/" + label, value);
        }
        String roomName = values.get(GENERAL + "/roomname");
        if (roomName == null || values.keySet().stream().noneMatch(name -> name.startsWith(TRACK))) return null;
        String equal = values.get(TIME_WEATHER + "/equalconditionsmode");
        return new LobbySheet(tab, room(roomName), roomName, values.get(TRACK + "/track"),
                number(values.get(TRACK + "/nooflaps")), number(values.get(TRACK + "/timelimit")), weather(values),
                values.getOrDefault(TIME_WEATHER + "/timeottheday", values.get(TIME_WEATHER + "/timeoftheday")),
                equal == null ? null : equal.equalsIgnoreCase("On"), number(values.get(TIME_WEATHER + "/variabletimespeedrate")),
                startType(values.get(RACE + "/starttype")), slipstream(values.get(RACE + "/slipstreamstrength")),
                number(values.get(RACE + "/tyrewearrate")), number(values.get(RACE + "/fuelconsumptionrate")),
                number(values.get(RACE + "/refuellingspeed")), values.get(RACE + "/initialfuel"),
                number(values.get(RACE + "/minimumnoofpitstops")), availableTyres(values), mandatoryTyres(values));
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

    private static Room room(String name) {
        var match = ROOM.matcher(name.strip());
        return match.matches() ? new Room(Integer.parseInt(match.group(1)), match.group(2), match.group(3), match.group(4)) : null;
    }

    private static Integer number(String text) {
        var match = NUMBER.matcher(text == null ? "" : text);
        return match.matches() ? Integer.valueOf(match.group(1)) : null;
    }

    /** Written like a confirmed pick, "Preset S06" or "Custom ...", with the text of the sheet. */
    private static String weather(Map<String, String> values) {
        String method = key(values.get(TIME_WEATHER + "/weatherselectionmethod"));
        String preset = values.get(TIME_WEATHER + "/presetweather");
        String custom = values.get(TIME_WEATHER + "/customweather");
        if (method.equals("presetweather") && preset != null) return "Preset " + preset;
        return method.equals("customweather") && custom != null ? "Custom " + custom : null;
    }

    private static RaceStartType startType(String text) {
        for (var type : RaceStartType.values()) if (type.getLabel().equalsIgnoreCase(text)) return type;
        return null;
    }

    private static RaceSlipstream slipstream(String text) {
        for (var strength : RaceSlipstream.values()) if (strength.getLabel().equalsIgnoreCase(text)) return strength;
        return null;
    }

    private static String availableTyres(Map<String, String> values) {
        String types = values.get(REGULATION + "/usabletyretypes");
        return types != null && types.equalsIgnoreCase("All") && racing(values) ? "RS, RM, RH, I, W" : tyres(values, types);
    }

    /** Older sheets have only the row for a type change, where "None" is the league's note for no mandatory tyre. */
    private static String mandatoryTyres(Map<String, String> values) {
        String types = values.getOrDefault(REGULATION + "/requiredtyretype", values.get(REGULATION + "/requiredtyretypechange"));
        return "None".equalsIgnoreCase(types) ? "None" : tyres(values, types);
    }

    private static boolean racing(Map<String, String> values) {
        return "Racing".equalsIgnoreCase(values.get(REGULATION + "/usagetyres"));
    }

    private static String tyres(Map<String, String> values, String types) {
        if (types == null || !racing(values)) return null;
        var codes = new java.util.ArrayList<String>();
        for (String type : types.split(",")) {
            var tyre = switch (key(type)) {
                case "soft" -> PickTyre.RS;
                case "medium" -> PickTyre.RM;
                case "hard" -> PickTyre.RH;
                case "intermediate" -> PickTyre.I;
                case "wet" -> PickTyre.W;
                default -> null;
            };
            if (tyre == null) return null;
            codes.add(tyre.name());
        }
        return String.join(", ", codes);
    }
}
