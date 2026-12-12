package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.ctc.domain.exception.ValidationException;
import org.ctc.domain.model.InfoGraphicContent;

/** Prewipe checks for info graphics: schema 30 or later, an archived season, valid texts, unique slugs and Discord post references. */
public final class InfoGraphicBackupValidator {
    public static final int INFO_GRAPHIC_VERSION = 30;
    private static final int BUDGET = 100_000;
    private final int version;
    private final Set<String> seasons = new HashSet<>();
    private final Set<UUID> ids = new HashSet<>();
    private final Set<String> slugs = new HashSet<>();

    public InfoGraphicBackupValidator(int version) {
        this.version = version;
    }

    public void accept(String table, JsonNode row) {
        switch (table) {
            case "seasons" -> seasons.add(text(row, "id"));
            case "info_graphics" -> graphic(row);
            case "discord_post" -> post(row);
            default -> { }
        }
    }

    public void validate() {
        // Seasons precede info graphics and Discord posts follow them in export order, so every check runs per row.
    }

    private void graphic(JsonNode row) {
        if (version < INFO_GRAPHIC_VERSION) {
            throw new IllegalArgumentException("Info graphics require backup schema " + INFO_GRAPHIC_VERSION);
        }
        UUID id = uuid(text(row, "id"), "Invalid info graphic id");
        if (!ids.add(id)) throw new IllegalArgumentException("Info graphic " + id + " appears twice");
        if (ids.size() > BUDGET) throw new IllegalArgumentException("Info graphic validation exceeds the " + BUDGET + "-row budget");
        String season = text(row, "season");
        if (season == null || !seasons.contains(season)) {
            throw new IllegalArgumentException("Info graphic " + id + " belongs to a season missing from the archive");
        }
        String slug = text(row, "slug");
        if (slug == null || slug.length() > InfoGraphicContent.MAX_SLUG || !slug.matches("[a-z0-9]+(-[a-z0-9]+)*")) {
            throw new IllegalArgumentException("Info graphic " + id + " has an invalid slug");
        }
        if (!slugs.add(season + "/" + slug)) {
            throw new IllegalArgumentException("Info graphic slug " + slug + " appears twice in one season");
        }
        var sortIndex = row.get("sortIndex");
        var stream = row.get("showInStream");
        if (sortIndex == null || !sortIndex.canConvertToInt() || !sortIndex.isIntegralNumber()
                || stream == null || !stream.isBoolean()) {
            throw new IllegalArgumentException("Info graphic " + id + " has an invalid sort index or stream flag");
        }
        try {
            var content = InfoGraphicContent.of(text(row, "titleLine1"), text(row, "titleLine2"), text(row, "footer"), text(row, "bullets"));
            if (!content.bulletText().equals(text(row, "bullets"))) throw new ValidationException("Bullets are not normalized.");
        } catch (ValidationException invalid) {
            throw new IllegalArgumentException("Info graphic " + id + ": " + invalid.getMessage());
        }
        time(row, "createdAt");
        time(row, "updatedAt");
    }

    private void post(JsonNode row) {
        String graphic = text(row, "infoGraphicId");
        if (graphic == null) return;
        if (!ids.contains(uuid(graphic, "Invalid info graphic reference"))) {
            throw new IllegalArgumentException("A Discord post references an info graphic missing from the archive");
        }
    }

    private static UUID uuid(String value, String message) {
        try {
            return UUID.fromString(value);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException(message);
        }
    }

    private static void time(JsonNode row, String field) {
        String value = text(row, field);
        try {
            LocalDateTime.parse(value == null ? "" : value);
        } catch (DateTimeException invalid) {
            throw new IllegalArgumentException("Invalid info graphic timestamp " + field);
        }
    }

    private static String text(JsonNode row, String field) {
        var value = row.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
