package org.ctc.racecast;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/** The reference the match page shows for racecast: {@code match-<uuid>} or {@code playoff-<uuid>}. */
public record RacecastReference(Kind kind, UUID id) {

    private static final Pattern FORMAT = Pattern.compile(
            "(match|playoff)-([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})");

    public enum Kind { MATCH, PLAYOFF }

    public static RacecastReference match(UUID id) {
        return new RacecastReference(Kind.MATCH, id);
    }

    public static RacecastReference playoff(UUID id) {
        return new RacecastReference(Kind.PLAYOFF, id);
    }

    public static Optional<RacecastReference> parse(String text) {
        if (text == null) return Optional.empty();
        var matcher = FORMAT.matcher(text.strip().toLowerCase(Locale.ROOT));
        if (!matcher.matches()) return Optional.empty();
        var kind = matcher.group(1).equals("match") ? Kind.MATCH : Kind.PLAYOFF;
        return Optional.of(new RacecastReference(kind, UUID.fromString(matcher.group(2))));
    }

    public String value() {
        return kind.name().toLowerCase(Locale.ROOT) + "-" + id;
    }
}
