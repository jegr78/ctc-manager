package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.ctc.domain.model.PowerRanking;

/** Prewipe checks for power rankings: schema 34 or later, an archived season and stand, one ranking per stand and valid team IDs. */
public final class PowerRankingBackupValidator {
    public static final int POWER_RANKING_VERSION = 34;
    private static final int BUDGET = 100_000;
    private final int version;
    private final Map<String, String> seasons = new HashMap<>();
    private final Set<UUID> ids = new HashSet<>();
    private final Set<String> stands = new HashSet<>();

    public PowerRankingBackupValidator(int version) {
        this.version = version;
    }

    /** Seasons, matchdays and rounds precede the rankings in export order, so every check runs per row. */
    public void accept(String table, JsonNode row) {
        switch (table) {
            case "seasons" -> belongs(row, text(row, "id"));
            case "season_phases" -> belongs(row, text(row, "season"));
            case "matchdays", "playoffs" -> belongs(row, seasons.get(text(row, "phase")));
            case "playoff_rounds" -> belongs(row, seasons.get(text(row, "playoff")));
            case "power_rankings" -> ranking(row);
            default -> { }
        }
    }

    private void belongs(JsonNode row, String season) {
        if (version < POWER_RANKING_VERSION || season == null) return;
        seasons.put(text(row, "id"), season);
        requireBudget(seasons.size());
    }

    private void ranking(JsonNode row) {
        if (version < POWER_RANKING_VERSION) {
            throw new IllegalArgumentException("Power rankings require backup schema " + POWER_RANKING_VERSION);
        }
        UUID id = uuid(text(row, "id"), "Invalid power ranking id");
        if (!ids.add(id)) throw new IllegalArgumentException("Power ranking " + id + " appears twice");
        requireBudget(ids.size());
        String season = text(row, "season");
        String matchday = text(row, "matchday");
        String round = text(row, "playoffRound");
        if (season == null || !season.equals(seasons.get(season)) || matchday != null && !season.equals(seasons.get(matchday))
                || round != null && !season.equals(seasons.get(round))) {
            throw new IllegalArgumentException("Power ranking " + id + " refers to a matchday or round outside its season");
        }
        if (matchday != null && round != null) {
            throw new IllegalArgumentException("Power ranking " + id + " names a matchday and a round");
        }
        if (!stands.add(matchday != null ? matchday : round != null ? round : season)) {
            throw new IllegalArgumentException("Power ranking " + id + " repeats a stand");
        }
        String subtitle = text(row, "subtitle");
        if (subtitle != null && (subtitle.isBlank() || subtitle.length() > PowerRanking.MAX_SUBTITLE)) {
            throw new IllegalArgumentException("Power ranking " + id + " has an invalid subtitle");
        }
        var teams = new HashSet<UUID>();
        for (var entry : entries(id, text(row, "teams"))) {
            if (!teams.add(entry.teamId())) throw new IllegalArgumentException("Power ranking " + id + " names a team twice");
            if (entry.rated() == (matchday == null && round == null)) {
                throw new IllegalArgumentException("Power ranking " + id + " must rate its teams unless it is the pre-season");
            }
            if (entry.rating() != null && (entry.rating() < 0 || entry.rating() > PowerRanking.MAX_RATING)) {
                throw new IllegalArgumentException("Power ranking " + id + " has an invalid rating");
            }
        }
        time(row, "createdAt");
        time(row, "updatedAt");
    }

    private static List<PowerRanking.Entry> entries(UUID id, String teams) {
        try {
            if (teams != null && teams.length() <= PowerRanking.MAX_TEAMS_LENGTH) return PowerRanking.parsed(teams);
        } catch (IllegalArgumentException invalid) {
            // reported below like every other unreadable text
        }
        throw new IllegalArgumentException("Power ranking " + id + " has invalid teams");
    }

    private static void requireBudget(int size) {
        if (size > BUDGET) throw new IllegalArgumentException("Power ranking validation exceeds the " + BUDGET + "-row budget");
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
            throw new IllegalArgumentException("Invalid power ranking timestamp " + field);
        }
    }

    private static String text(JsonNode row, String field) {
        var value = row.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
