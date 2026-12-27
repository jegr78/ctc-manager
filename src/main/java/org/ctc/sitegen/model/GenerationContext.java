package org.ctc.sitegen.model;

import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import org.ctc.domain.model.Season;

/**
 * Immutable per-season context passed to every page-generator helper.
 *
 * <p>Carries the output root path, the current Season, active season slug and name for nav
 * highlighting, playoff metadata for cross-links, the profile slugs of teams and the teams whose
 * page of this season exists.
 */
public record GenerationContext(
        Path outPath,
        Season season,
        String activeSeasonSlug,
        String activeSeasonName,
        boolean hasPlayoff,
        String playoffSeasonSlug,
        SiteSlugs slugs,
        Set<UUID> teamsWithPage
) {
    public GenerationContext {
        teamsWithPage = Set.copyOf(teamsWithPage);
    }

    public GenerationContext(Path outPath, Season season, String activeSeasonSlug, String activeSeasonName, boolean hasPlayoff,
                             String playoffSeasonSlug, SiteSlugs slugs) {
        this(outPath, season, activeSeasonSlug, activeSeasonName, hasPlayoff, playoffSeasonSlug, slugs, Set.of());
    }

    public GenerationContext withTeamPages(Set<UUID> teams) {
        return new GenerationContext(outPath, season, activeSeasonSlug, activeSeasonName, hasPlayoff, playoffSeasonSlug, slugs, teams);
    }

    /** The team's page below the season directory; null when the season has none for it. */
    public String teamPage(UUID teamId) {
        return teamId != null && teamsWithPage.contains(teamId) ? "team/" + slugs.team(teamId) + ".html" : null;
    }
}
