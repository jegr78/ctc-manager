package org.ctc.sitegen;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.Matchday;
import org.springframework.stereotype.Service;

/** Absolute links to generated pages; every method returns null when no public base URL is configured or an ID is missing. */
@Service
@RequiredArgsConstructor
public class SiteProfileLinks {
    private final SiteProperties properties;

    public String team(UUID teamId, UUID seasonId) {
        return teamId == null || seasonId == null ? null : link(SiteAddresses.inSeason(seasonId, SiteAddresses.team(teamId)));
    }

    public String driver(UUID driverId, UUID seasonId) {
        return driverId == null || seasonId == null ? null : link(SiteAddresses.inSeason(seasonId, SiteAddresses.driver(driverId)));
    }

    /** The alltime career page of a team. */
    public String teamCareer(UUID teamId) { return teamId == null ? null : link(SiteAddresses.teamCareer(teamId)); }

    /** The alltime career page of a driver. */
    public String driverCareer(UUID driverId) { return driverId == null ? null : link(SiteAddresses.driverCareer(driverId)); }

    public String matchday(Matchday matchday) {
        return link(SiteAddresses.inSeason(matchday.getSeason().getId(), SiteAddresses.matchday(matchday.getId())));
    }

    /** The regular-season standings of a season. */
    public String standings(UUID seasonId) { return link(SiteAddresses.season(seasonId).standings()); }

    private String link(String page) {
        String root = properties.publicRoot();
        return root == null ? null : root + "/" + page;
    }
}
