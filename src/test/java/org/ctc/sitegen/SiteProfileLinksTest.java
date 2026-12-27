package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.junit.jupiter.api.Test;

class SiteProfileLinksTest {
    final SiteProperties properties = new SiteProperties();
    final SiteProfileLinks links = new SiteProfileLinks(properties);
    final UUID id = UUID.randomUUID(), seasonId = UUID.randomUUID();

    @Test
    void givenBaseUrl_whenLinkingTeamAndDriver_thenTheAddressesConsistOfIds() {
        // given
        properties.setPublicBaseUrl("https://example.test/ctc");
        String season = "https://example.test/ctc/season/" + seasonId;
        // when / then
        assertThat(links.team(id, seasonId)).isEqualTo(season + "/team/" + id + ".html");
        assertThat(links.driver(id, seasonId)).isEqualTo(season + "/driver/" + id + ".html");
        assertThat(links.standings(seasonId)).isEqualTo(season + "/standings.html");
        assertThat(links.matchday(matchday())).isEqualTo(season + "/matchday/" + id + ".html");
    }

    @Test
    void givenBaseUrlWithTrailingSlash_whenLinkingCareers_thenBuildTheRootLevelPaths() {
        // given
        properties.setPublicBaseUrl("https://example.test/ctc/");
        // when / then
        assertThat(links.teamCareer(id)).isEqualTo("https://example.test/ctc/team/" + id + ".html");
        assertThat(links.driverCareer(id)).isEqualTo("https://example.test/ctc/driver/" + id + ".html");
        assertThat(links.driverCareer(null)).isNull();
        assertThat(links.team(id, null)).as("no season with a profile").isNull();
    }

    @Test
    void givenNoBaseUrl_whenLinking_thenReturnNoLink() {
        // given
        properties.setPublicBaseUrl(" ");
        // when / then
        assertThat(links.team(id, seasonId)).isNull();
        assertThat(links.driverCareer(id)).isNull();
        assertThat(links.matchday(matchday())).isNull();
        assertThat(links.standings(seasonId)).isNull();
    }

    private Matchday matchday() {
        var season = new Season();
        season.setId(seasonId);
        var matchday = new Matchday(new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.LEAGUE, 0), "Matchday 4", 4);
        matchday.setId(id);
        return matchday;
    }
}
