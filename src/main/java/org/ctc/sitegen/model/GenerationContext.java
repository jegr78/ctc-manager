package org.ctc.sitegen.model;

import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import org.ctc.domain.model.Season;
import org.ctc.sitegen.SiteAddresses;

/**
 * Immutable per-season context passed to every page-generator helper.
 *
 * <p>Carries the output root path, the current Season, active season ID and name for nav
 * highlighting, whether the season has a playoff, the logos and colors of its teams and the teams
 * whose page of this season exists.
 */
public record GenerationContext(
        Path outPath,
        Season season,
        String activeSeasonId,
        String activeSeasonName,
        boolean hasPlayoff,
        TeamLooks looks,
        Set<UUID> teamsWithPage
) {
    public GenerationContext {
        teamsWithPage = Set.copyOf(teamsWithPage);
    }

    public GenerationContext(Path outPath, Season season, String activeSeasonId, String activeSeasonName, boolean hasPlayoff) {
        this(outPath, season, activeSeasonId, activeSeasonName, hasPlayoff, TeamLooks.withoutLogos(), Set.of());
    }

    public GenerationContext withTeamPages(Set<UUID> teams) {
        return new GenerationContext(outPath, season, activeSeasonId, activeSeasonName, hasPlayoff, looks, teams);
    }

    public Path directory() {
        return outPath.resolve(SiteAddresses.seasonDirectory(season.getId()));
    }

    /** The team's page below the season directory; null when the season has none for it. */
    public String teamPage(UUID teamId) {
        return teamId != null && teamsWithPage.contains(teamId) ? SiteAddresses.team(teamId) : null;
    }
}
