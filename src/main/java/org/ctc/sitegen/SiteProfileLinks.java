package org.ctc.sitegen;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.SiteSlug;
import org.ctc.domain.model.SiteSlugKind;
import org.ctc.domain.repository.SiteSlugRepository;
import org.ctc.sitegen.model.SiteSlugs;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Absolute links to generated profile pages, built from driver IDs and the stored team slugs without allocating new ones.
 * Every method returns null when no public base URL is configured or a team has no stored slug.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class SiteProfileLinks {
    private final SiteProperties properties;
    private final SiteSlugRepository slugs;
    private final SiteSlugger slugger;

    public String team(UUID teamId, String seasonLabel) { return page(seasonLabel, "team", teamSlug(teamId)); }

    public String driver(UUID driverId, String seasonLabel) { return page(seasonLabel, "driver", driverSlug(driverId)); }

    /** The alltime career page of a team, {@code team/<slug>.html}. */
    public String teamCareer(UUID teamId) { return page("", "team", teamSlug(teamId)); }

    /** The alltime career page of a driver, {@code driver/<id>.html}. */
    public String driverCareer(UUID driverId) { return page("", "driver", driverSlug(driverId)); }

    /** The generated page of a matchday, {@code season/<season>/matchday/<matchday>.html}. */
    public String matchday(String seasonLabel, org.ctc.domain.model.Matchday matchday) {
        return seasonPage(seasonLabel, "matchday/" + slugger.matchdayFile(matchday));
    }

    /** The generated regular-season standings of a season, {@code season/<season>/standings.html}. */
    public String standings(String seasonLabel) {
        return seasonPage(seasonLabel, "standings.html");
    }

    private String seasonPage(String seasonLabel, String page) {
        String base = properties.publicRoot();
        return base == null ? null : base + "/season/" + slugger.slugify(seasonLabel) + "/" + page;
    }

    private String page(String seasonLabel, String folder, String slug) {
        String base = properties.publicRoot();
        if (base == null || slug == null || seasonLabel == null) return null;
        String season = seasonLabel.isEmpty() ? "" : "season/" + slugger.slugify(seasonLabel) + "/";
        return base + "/" + season + folder + "/" + slug + ".html";
    }

    private static String driverSlug(UUID driverId) {
        return driverId == null ? null : SiteSlugs.driver(driverId);
    }

    private String teamSlug(UUID teamId) {
        return teamId == null ? null : slugs.findFirstByKindAndEntityId(SiteSlugKind.TEAM, teamId).map(SiteSlug::getSlug).orElse(null);
    }
}
