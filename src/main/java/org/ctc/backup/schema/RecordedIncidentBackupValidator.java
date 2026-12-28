package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.ctc.domain.exception.RecordedIncidentException;
import org.ctc.domain.incidents.RecordedIncidentValues;

/** Prewipe checks for recorded incidents: schema 40 or later, an archived race and team, unique numbers and references, valid values. */
public final class RecordedIncidentBackupValidator {
    private static final int BUDGET = 100_000;
    private final int version;
    private final Set<UUID> races = new HashSet<>();
    private final Set<UUID> teams = new HashSet<>();
    private final Set<UUID> ids = new HashSet<>();
    private final Set<String> numbers = new HashSet<>();
    private final Set<String> references = new HashSet<>();

    public RecordedIncidentBackupValidator(int version) {
        this.version = version;
    }

    /** Teams and races precede the incidents in export order, so every check runs per row. */
    public void accept(String table, JsonNode row) {
        switch (table) {
            case "races" -> keep(races, row);
            case "teams" -> keep(teams, row);
            case "recorded_incidents" -> incident(row);
            default -> { }
        }
    }

    private void keep(Set<UUID> known, JsonNode row) {
        if (version < BackupSchema.RECORDED_INCIDENTS_VERSION) return;
        known.add(uuid(text(row, "id"), "Invalid " + (known == races ? "race" : "team") + " id"));
        requireBudget();
    }

    private void incident(JsonNode row) {
        if (version < BackupSchema.RECORDED_INCIDENTS_VERSION) {
            throw new IllegalArgumentException("Recorded incidents require backup schema " + BackupSchema.RECORDED_INCIDENTS_VERSION);
        }
        UUID id = uuid(text(row, "id"), "Invalid recorded incident id");
        if (!ids.add(id)) throw invalid(id, "appears twice");
        requireBudget();
        UUID race = uuid(text(row, "race"), "Recorded incident " + id + " has no valid race");
        if (!races.contains(race)) throw invalid(id, "refers to a race outside the archive");
        String team = text(row, "reportingTeam");
        if (team != null && !teams.contains(uuid(team, "Recorded incident " + id + " has an invalid team"))) {
            throw invalid(id, "refers to a team outside the archive");
        }
        var number = row.get("caseNumber");
        if (number == null || !number.isInt() || number.intValue() < 1 || number.intValue() > RecordedIncidentValues.MAX_NUMBER) throw invalid(id, "has an invalid number");
        if (!numbers.add(race + ":" + number.intValue())) throw invalid(id, "repeats a number of its race");
        String reference = text(row, "externalReference");
        if (reference != null) {
            if (!RecordedIncidentValues.isReference(reference)) throw invalid(id, "has an invalid reference");
            if (!references.add(reference.toLowerCase(Locale.ROOT))) throw invalid(id, "repeats a reference");
        }
        values(id, row);
        time(id, row, "createdAt");
        time(id, row, "updatedAt");
    }

    /** The restore writes the archived texts, so they must already have the form the app stores. */
    private static void values(UUID id, JsonNode row) {
        String location = text(row, "location"), drivers = text(row, "involvedDrivers"), description = text(row, "description");
        String analysis = text(row, "analysis"), decision = text(row, "decision"), links = text(row, "evidenceLinks"), source = text(row, "sourceUrl");
        RecordedIncidentValues checked;
        try {
            String date = text(row, "decisionDate");
            checked = RecordedIncidentValues.of(location, drivers, description, analysis, decision, date == null ? null : LocalDate.parse(date), links, source);
        } catch (RecordedIncidentException refused) {
            throw invalid(id, "has invalid values: " + String.join(", ", refused.getErrors().keySet().stream().sorted().toList()));
        } catch (DateTimeException unreadable) {
            throw invalid(id, "has an invalid decision date");
        }
        require(id, "location", location, checked.location());
        require(id, "involvedDrivers", drivers, checked.involvedDrivers());
        require(id, "description", description, checked.description());
        require(id, "analysis", analysis, checked.analysis());
        require(id, "decision", decision, checked.decision());
        require(id, "evidenceLinks", links, checked.evidenceLinks());
        require(id, "sourceUrl", source, checked.sourceUrl());
    }

    private static void require(UUID id, String field, String archived, String checked) {
        if (!Objects.equals(archived, checked)) throw invalid(id, "has invalid values: " + field);
    }

    private void requireBudget() {
        if (races.size() + teams.size() + ids.size() > BUDGET) {
            throw new IllegalArgumentException("Recorded incident validation exceeds the " + BUDGET + "-row budget");
        }
    }

    private static UUID uuid(String value, String message) {
        try {
            return UUID.fromString(value);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException(message);
        }
    }

    private static void time(UUID id, JsonNode row, String field) {
        String value = text(row, field);
        try {
            LocalDateTime.parse(value == null ? "" : value);
        } catch (DateTimeException unreadable) {
            throw invalid(id, "has an invalid timestamp " + field);
        }
    }

    private static IllegalArgumentException invalid(UUID id, String problem) {
        return new IllegalArgumentException("Recorded incident " + id + " " + problem);
    }

    private static String text(JsonNode row, String field) {
        var value = row.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
