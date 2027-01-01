package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashSet;
import java.util.Set;
import org.ctc.domain.service.SignupText;

/** Prewipe checks for the Discord accounts of drivers. Messages name drivers by ID and never quote an account. */
public final class DriverAccountBackupValidator {
    private static final int BUDGET = 100_000;
    private final int version;
    private final Set<String> accounts = new HashSet<>();

    public DriverAccountBackupValidator(int version) {
        this.version = version;
    }

    public void accept(String table, JsonNode row) {
        if (!table.equals("drivers") || !row.hasNonNull("discordUserId")) return;
        if (version < BackupSchema.DRIVER_ACCOUNTS_VERSION) {
            throw new IllegalArgumentException("The Discord account of a driver requires backup schema " + BackupSchema.DRIVER_ACCOUNTS_VERSION);
        }
        String account = row.get("discordUserId").textValue();
        if (!SignupText.isDiscordId(account)) throw invalid(row, "has an invalid Discord account");
        if (row.path("notOnDiscord").booleanValue()) throw invalid(row, "has a Discord account and is marked as not on Discord");
        if (!accounts.add(account)) throw invalid(row, "repeats the Discord account of another driver");
        if (accounts.size() > BUDGET) throw new IllegalArgumentException("Driver validation exceeds the " + BUDGET + "-row budget");
    }

    private static IllegalArgumentException invalid(JsonNode row, String problem) {
        return new IllegalArgumentException("Driver " + row.path("id").asText() + " " + problem);
    }
}
