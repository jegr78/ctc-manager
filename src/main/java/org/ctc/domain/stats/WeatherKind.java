package org.ctc.domain.stats;

import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** The four kinds of weather the public statistics tell apart. */
public enum WeatherKind {
    SUNNY("Sunny"), CLOUDY("Cloudy"), RAIN("Rain"), CHANGING("Changing");

    private static final Pattern CODE = Pattern.compile("\\b([SCR])\\d\\d");

    private final String label;

    WeatherKind(String label) { this.label = label; }

    public String getLabel() { return label; }

    /**
     * The kind of a stored weather text, null without one. Codes of a single kind name it; several kinds, unknown or
     * random slots and a text without any code are changing weather.
     */
    public static WeatherKind of(String stored) {
        if (stored == null || stored.isBlank()) return null;
        String text = stored.strip();
        for (var kind : values()) if (kind.label.equalsIgnoreCase(text)) return kind;
        if (text.contains("?") || text.toLowerCase(Locale.ROOT).contains("random")) return CHANGING;
        var kinds = CODE.matcher(text).results().map(match -> match.group(1)).collect(Collectors.toSet());
        if (kinds.size() != 1) return CHANGING;
        return switch (kinds.iterator().next()) {
            case "S" -> SUNNY;
            case "C" -> CLOUDY;
            default -> RAIN;
        };
    }
}
