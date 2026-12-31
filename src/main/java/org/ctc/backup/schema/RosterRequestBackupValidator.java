package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.ctc.domain.model.RosterRequestKind;
import org.ctc.domain.model.RosterRequestStatus;
import org.ctc.domain.model.RosterRequestValues;
import org.ctc.domain.service.SignupText;

/**
 * Prewipe checks for roster requests and the Team Manager role: schema 44 or later, an archived season, team and driver, unique
 * positions in a batch and valid values. Messages name rows by ID and field and never quote a value.
 */
public final class RosterRequestBackupValidator {
    private static final int BUDGET = 100_000;
    private final int version;
    private final Set<UUID> seasons = new HashSet<>();
    private final Set<UUID> teams = new HashSet<>();
    private final Set<UUID> drivers = new HashSet<>();
    private final Set<UUID> ids = new HashSet<>();
    private final Set<Place> places = new HashSet<>();

    private record Place(UUID batch, int position) { }

    public RosterRequestBackupValidator(int version) {
        this.version = version;
    }

    /** Seasons, teams and drivers precede the requests in export order, so every check runs per row. */
    public void accept(String table, JsonNode row) {
        switch (table) {
            case "discord_global_config" -> role(row);
            case "seasons" -> keep(seasons, row, "season");
            case "teams" -> keep(teams, row, "team");
            case "drivers" -> keep(drivers, row, "driver");
            case "roster_requests" -> request(row);
            default -> { }
        }
    }

    private void role(JsonNode row) {
        if (!row.hasNonNull("teamManagerRoleId")) return;
        if (isOlder()) throw requiresSchema("The Team Manager role");
        if (!SignupText.isDiscordId(row.get("teamManagerRoleId").textValue())) throw new IllegalArgumentException("Invalid Team Manager role ID");
    }

    private void keep(Set<UUID> known, JsonNode row, String owner) {
        if (isOlder()) return;
        known.add(uuid(row, "id", "Invalid " + owner + " id"));
        requireBudget();
    }

    private void request(JsonNode row) {
        if (isOlder()) throw requiresSchema("A roster request");
        UUID id = uuid(row, "id", "Invalid roster request id");
        if (!ids.add(id)) throw invalid(id, "appears twice");
        requireBudget();
        requireArchived(id, row, "season", seasons);
        requireArchived(id, row, "team", teams);
        boolean hasDriver = row.hasNonNull("driver");
        if (hasDriver) requireArchived(id, row, "driver", drivers);
        var position = row.get("position");
        if (position == null || !position.isInt()) throw invalid(id, "has an invalid position");
        var problems = new RosterRequestValues(constant(id, row, "kind", RosterRequestKind.class), hasDriver, text(id, row, "psnId"),
                text(id, row, "displayName"), position.intValue(), text(id, row, "channelId"), text(id, row, "submittedBy"), instant(id, row, "submittedAt"),
                constant(id, row, "status", RosterRequestStatus.class), text(id, row, "decidedBy"), instant(id, row, "decidedAt"), text(id, row, "reason")).problems();
        if (!problems.isEmpty()) throw invalid(id, String.join("; it ", problems));
        if (!places.add(new Place(uuid(row, "batchId", "Roster request " + id + " has an invalid batchId"), position.intValue()))) {
            throw invalid(id, "repeats a position of its batch");
        }
        rowTime(id, row, "createdAt");
        rowTime(id, row, "updatedAt");
    }

    private static void requireArchived(UUID id, JsonNode row, String field, Set<UUID> archived) {
        if (!archived.contains(uuid(row, field, "Roster request " + id + " has an invalid " + field))) {
            throw invalid(id, "refers to a " + field + " outside the archive");
        }
    }

    private boolean isOlder() {
        return version < BackupSchema.ROSTER_REQUESTS_VERSION;
    }

    private static IllegalArgumentException requiresSchema(String what) {
        return new IllegalArgumentException(what + " requires backup schema " + BackupSchema.ROSTER_REQUESTS_VERSION);
    }

    private void requireBudget() {
        if (seasons.size() + teams.size() + drivers.size() + ids.size() > BUDGET) {
            throw new IllegalArgumentException("Roster request validation exceeds the " + BUDGET + "-row budget");
        }
    }

    private static <E extends Enum<E>> E constant(UUID id, JsonNode row, String field, Class<E> type) {
        String name = text(id, row, field);
        for (E constant : type.getEnumConstants()) if (constant.name().equals(name)) return constant;
        throw invalid(id, "has an unknown " + field);
    }

    private static Instant instant(UUID id, JsonNode row, String field) {
        String value = text(id, row, field);
        try {
            return value == null ? null : Instant.parse(value);
        } catch (DateTimeException unreadable) {
            throw invalid(id, "has an invalid " + field);
        }
    }

    private static void rowTime(UUID id, JsonNode row, String field) {
        String value = text(id, row, field);
        try {
            LocalDateTime.parse(value == null ? "" : value);
        } catch (DateTimeException unreadable) {
            throw invalid(id, "has an invalid " + field);
        }
    }

    private static UUID uuid(JsonNode row, String field, String message) {
        try {
            return UUID.fromString(row.path(field).textValue());
        } catch (RuntimeException unreadable) {
            throw new IllegalArgumentException(message);
        }
    }

    private static String text(UUID id, JsonNode row, String field) {
        if (!row.hasNonNull(field)) return null;
        if (!row.get(field).isTextual()) throw invalid(id, "has an invalid " + field);
        return row.get(field).textValue();
    }

    private static IllegalArgumentException invalid(UUID id, String problem) {
        return new IllegalArgumentException("Roster request " + id + " " + problem);
    }
}
