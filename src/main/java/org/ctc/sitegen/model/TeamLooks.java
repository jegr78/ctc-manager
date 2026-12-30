package org.ctc.sitegen.model;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;

/**
 * Logos and colors of teams, taken from their season entries, whose overrides come before the team's own values, and
 * from the team itself without an entry. {@code logos} finds the logo of the site for a stored logo URL, null without one.
 */
public final class TeamLooks {

    private final Map<UUID, SeasonTeam> entries = new HashMap<>();
    private final Map<UUID, String> logoUrls = new HashMap<>();
    private final Map<UUID, TeamLook> looks = new HashMap<>();
    private final Function<String, SiteLogo> logos;

    /** A later entry of a team replaces an earlier one, but a logo stays while the later entries have none. */
    public TeamLooks(Collection<SeasonTeam> entries, Function<String, SiteLogo> logos) {
        entries.forEach(entry -> {
            this.entries.put(entry.getTeam().getId(), entry);
            if (entry.getEffectiveLogoUrl() != null) logoUrls.put(entry.getTeam().getId(), entry.getEffectiveLogoUrl());
        });
        this.logos = logos;
    }

    public static TeamLooks withoutLogos() {
        return new TeamLooks(List.of(), url -> null);
    }

    public TeamLook of(Team team) {
        if (team == null) return TeamLook.UNKNOWN;
        return looks.computeIfAbsent(team.getId(), id -> {
            var entry = entries.get(id);
            return entry == null
                    ? look(team.getLogoUrl(), team.getPrimaryColor(), team.getSecondaryColor(), team.getAccentColor())
                    : look(logoUrls.get(id), entry.getEffectivePrimaryColor(), entry.getEffectiveSecondaryColor(), entry.getEffectiveAccentColor());
        });
    }

    /** The looks by team ID; a lookup with null finds nothing. */
    public Map<UUID, TeamLook> of(Collection<Team> teams) {
        var found = new HashMap<UUID, TeamLook>();
        teams.forEach(team -> found.put(team.getId(), of(team)));
        return found;
    }

    private TeamLook look(String logoUrl, String primary, String secondary, String accent) {
        var logo = logoUrl == null ? null : logos.apply(logoUrl);
        return new TeamLook(logo == null ? null : logo.path(), logo != null && logo.outlined(), TeamColor.visible(primary, secondary, accent));
    }
}
