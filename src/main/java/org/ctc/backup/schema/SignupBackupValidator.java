package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.SignupWindow;
import org.ctc.domain.model.TeamRole;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.model.TeamSignupPerson;
import org.ctc.domain.service.SignupText;

/**
 * Prewipe checks for team signups, the people of season teams and the signup settings: schema 38 or later, archived
 * owners, valid values, the logo file in the archive and at most one season that accepts signups. Messages name rows by
 * ID and never quote a value, because names of people must not reach a log.
 */
public final class SignupBackupValidator {
    private static final int BUDGET = 100_000;
    private final int version;
    private final Set<String> archivedUploads;
    private final Instant now;
    private final Set<UUID> seasons = new HashSet<>();
    private final Map<UUID, UUID> seasonTeams = new HashMap<>();
    private final Map<UUID, BitSet> signupPositions = new HashMap<>();
    private final Map<UUID, BitSet> seasonTeamPositions = new HashMap<>();
    private boolean openSeasonSeen;

    /**
     * @param archivedUploads the archive entry names below {@code uploads/}
     * @param now the time that decides whether a season still accepts signups
     */
    public SignupBackupValidator(int version, Set<String> archivedUploads, Instant now) {
        this.version = version;
        this.archivedUploads = Set.copyOf(archivedUploads);
        this.now = now;
    }

    /** Owners precede their rows in export order, so every check runs per row. */
    public void accept(String table, JsonNode row) {
        switch (table) {
            case "seasons" -> season(row);
            case "discord_global_config" -> channel(row);
            case "season_teams" -> seasonTeam(row);
            case "team_signups" -> signup(row);
            case "team_signup_people" -> signupPerson(row);
            case "season_team_people" -> seasonTeamPerson(row);
            default -> { }
        }
    }

    private void season(JsonNode row) {
        if (isOlder()) {
            if (row.path("signupOpen").asBoolean(false) || row.hasNonNull("signupClosesAt")) throw requiresSchema("The signup settings of a season");
            return;
        }
        UUID id = uuid(row, "id", "Invalid season id");
        if (!seasons.add(id)) throw new IllegalArgumentException("Season " + id + " appears twice");
        requireBudget();
        var open = row.get("signupOpen");
        if (open == null || !open.isBoolean()) throw new IllegalArgumentException("Season " + id + " needs a valid signup switch");
        Instant closesAt = row.hasNonNull("signupClosesAt") ? instant(row, "signupClosesAt", "Season " + id) : null;
        if (!new SignupWindow(open.booleanValue(), closesAt).accepts(now)) return;
        if (openSeasonSeen) {
            throw new IllegalArgumentException("The backup contains more than one season that is open for team signups");
        }
        openSeasonSeen = true;
    }

    private void channel(JsonNode row) {
        if (!row.hasNonNull("signupChannelId")) return;
        if (isOlder()) throw requiresSchema("Settings of the signups and roster requests channel");
        if (!SignupText.isDiscordId(text(row, "signupChannelId"))) throw new IllegalArgumentException("Invalid signups and roster requests channel ID");
    }

    private void seasonTeam(JsonNode row) {
        if (isOlder()) return;
        seasonTeams.put(uuid(row, "id", "Invalid season team id"), uuid(row, "season", "Invalid season of a season team"));
        requireBudget();
    }

    private void signup(JsonNode row) {
        if (isOlder()) throw requiresSchema("Team signups");
        UUID id = uuid(row, "id", "Invalid team signup id");
        String subject = "Team signup " + id;
        if (signupPositions.putIfAbsent(id, new BitSet()) != null) throw new IllegalArgumentException(subject + " appears twice");
        requireBudget();
        UUID season = uuid(row, "season", subject + " has an invalid season");
        if (!seasons.contains(season)) throw new IllegalArgumentException(subject + " belongs to a season missing from the archive");
        if (row.hasNonNull("seasonTeam")
                && !season.equals(seasonTeams.get(uuid(row, "seasonTeam", subject + " has an invalid season team")))) {
            throw new IllegalArgumentException(subject + " refers to a season team outside its season");
        }
        if (!SignupText.isName(text(row, "name"), TeamSignup.MAX_NAME)) throw new IllegalArgumentException(subject + " has an invalid name");
        if (!SignupText.isName(text(row, "shortName"), TeamSignup.MAX_SHORT_NAME)) {
            throw new IllegalArgumentException(subject + " has an invalid short name");
        }
        for (String field : new String[] {"primaryColor", "secondaryColor", "accentColor"}) {
            if (row.hasNonNull(field) && !SignupText.isColor(text(row, field))) {
                throw new IllegalArgumentException(subject + " has an invalid " + field);
            }
        }
        if (row.hasNonNull("internalReason")) {
            String reason = text(row, "internalReason");
            if (reason == null || reason.length() > TeamSignup.MAX_REASON) throw new IllegalArgumentException(subject + " has an invalid internal reason");
        }
        if (row.hasNonNull("logoUrl")) logo(id, text(row, "logoUrl"));
        instant(row, "submittedAt", subject);
        var status = value(SignupStatus.class, row, "status", subject);
        // An approved signup may lack its season team, because that team can leave the season later.
        if (status != SignupStatus.OPEN || row.hasNonNull("decidedAt")) instant(row, "decidedAt", subject);
        rowTimes(row, subject);
    }

    private void logo(UUID id, String url) {
        if (!TeamSignup.isOwnLogo(id, url) || !archivedUploads.contains(url.substring(1))) {
            throw new IllegalArgumentException("The logo of team signup " + id + " is outside its folder or missing from the archive");
        }
    }

    private void signupPerson(JsonNode row) {
        if (isOlder()) throw requiresSchema("The people of team signups");
        String subject = "Team signup person " + uuid(row, "id", "Invalid team signup person id");
        var taken = signupPositions.get(uuid(row, "signup", subject + " has an invalid signup"));
        if (taken == null) throw new IllegalArgumentException(subject + " belongs to a signup missing from the archive");
        person(row, subject, taken, TeamSignup.MAX_PEOPLE);
        if (row.hasNonNull("discordName") && !SignupText.isText(text(row, "discordName"), TeamSignupPerson.MAX_NAME)) {
            throw new IllegalArgumentException(subject + " has an invalid Discord name");
        }
    }

    private void seasonTeamPerson(JsonNode row) {
        if (isOlder()) throw requiresSchema("The people of season teams");
        String subject = "Season team person " + uuid(row, "id", "Invalid season team person id");
        UUID seasonTeam = uuid(row, "seasonTeam", subject + " has an invalid season team");
        if (!seasonTeams.containsKey(seasonTeam)) throw new IllegalArgumentException(subject + " belongs to a season team missing from the archive");
        person(row, subject, seasonTeamPositions.computeIfAbsent(seasonTeam, ignored -> new BitSet()), SeasonTeam.MAX_PEOPLE);
    }

    /** People are not counted as retained rows: each takes one of at most {@code limit} positions of an archived owner. */
    private static void person(JsonNode row, String subject, BitSet taken, int limit) {
        value(TeamRole.class, row, "role", subject);
        if (!SignupText.isName(text(row, "name"), TeamSignupPerson.MAX_NAME)) throw new IllegalArgumentException(subject + " has an invalid name");
        if (row.hasNonNull("discordUserId") && !SignupText.isDiscordId(text(row, "discordUserId"))) {
            throw new IllegalArgumentException(subject + " has an invalid Discord user ID");
        }
        var index = row.get("sortIndex");
        if (index == null || !index.isInt() || !TeamSignupPerson.isPosition(index.intValue(), limit) || taken.get(index.intValue())) {
            throw new IllegalArgumentException(subject + " needs its own position in the list, which holds at most " + limit + " people");
        }
        taken.set(index.intValue());
        rowTimes(row, subject);
    }

    private boolean isOlder() {
        return version < BackupSchema.TEAM_SIGNUPS_VERSION;
    }

    private static IllegalArgumentException requiresSchema(String what) {
        return new IllegalArgumentException(what + " require backup schema " + BackupSchema.TEAM_SIGNUPS_VERSION);
    }

    private void requireBudget() {
        if (seasons.size() + seasonTeams.size() + signupPositions.size() > BUDGET) throw new IllegalArgumentException("Signup validation exceeds the " + BUDGET + "-row budget");
    }

    private static <E extends Enum<E>> E value(Class<E> type, JsonNode row, String field, String subject) {
        String name = text(row, field);
        for (E constant : type.getEnumConstants()) if (constant.name().equals(name)) return constant;
        throw new IllegalArgumentException(subject + " has an unknown " + field);
    }

    private static Instant instant(JsonNode row, String field, String subject) {
        String value = text(row, field);
        try {
            var instant = Instant.parse(value == null ? "" : value);
            if (SignupWindow.isPlausible(instant)) return instant;
        } catch (DateTimeException invalid) {
            // reported below like an implausible time
        }
        throw new IllegalArgumentException(subject + " has an invalid " + field);
    }

    private static void rowTimes(JsonNode row, String subject) {
        for (String field : new String[] {"createdAt", "updatedAt"}) {
            String value = text(row, field);
            try {
                LocalDateTime.parse(value == null ? "" : value);
            } catch (DateTimeException invalid) {
                throw new IllegalArgumentException(subject + " has an invalid " + field);
            }
        }
    }

    private static UUID uuid(JsonNode row, String field, String message) {
        try {
            return UUID.fromString(text(row, field));
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException(message);
        }
    }

    /** The text of a field, or null when it is missing or no text. */
    private static String text(JsonNode row, String field) {
        var value = row.get(field);
        return value == null || !value.isTextual() ? null : value.textValue();
    }
}
