package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.ctc.domain.exception.CommunityLinkException;
import org.ctc.domain.model.CommunityLinkValues;

/** Prewipe checks for community links: schema 42 or later, each address once, names and addresses in the form the app stores. */
public final class CommunityLinkBackupValidator {
    private static final int BUDGET = 100_000;
    private final int version;
    private final Set<UUID> ids = new HashSet<>();
    private final Set<String> addresses = new HashSet<>();

    public CommunityLinkBackupValidator(int version) {
        this.version = version;
    }

    public void accept(String table, JsonNode row) {
        if (!table.equals("community_links")) return;
        if (version < BackupSchema.COMMUNITY_LINKS_VERSION) {
            throw new IllegalArgumentException("Community links require backup schema " + BackupSchema.COMMUNITY_LINKS_VERSION);
        }
        UUID id = id(row);
        if (!ids.add(id)) throw invalid(id, "appears twice");
        if (ids.size() > BUDGET) throw new IllegalArgumentException("Community link validation exceeds the " + BUDGET + "-row budget");
        values(id, row);
        if (!addresses.add(CommunityLinkValues.key(text(row, "url")))) throw invalid(id, "repeats an address");
        var position = row.get("sortIndex");
        if (position == null || !position.isInt() || !CommunityLinkValues.isSortIndex(position.intValue())) throw invalid(id, "has an invalid sortIndex");
        time(id, row, "createdAt");
        time(id, row, "updatedAt");
    }

    private static void values(UUID id, JsonNode row) {
        var archived = new CommunityLinkValues(text(row, "name"), text(row, "url"));
        try {
            if (!CommunityLinkValues.of(archived.name(), archived.url()).equals(archived)) throw invalid(id, "has a name or url the app does not store");
        } catch (CommunityLinkException refused) {
            throw invalid(id, "has invalid values: " + String.join(", ", refused.getErrors().keySet().stream().sorted().toList()));
        }
    }

    private static UUID id(JsonNode row) {
        try {
            return UUID.fromString(text(row, "id"));
        } catch (RuntimeException unreadable) {
            throw new IllegalArgumentException("Invalid community link id");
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
        return new IllegalArgumentException("Community link " + id + " " + problem);
    }

    private static String text(JsonNode row, String field) {
        var value = row.get(field);
        return value == null || !value.isTextual() ? null : value.textValue();
    }
}
