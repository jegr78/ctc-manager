package org.ctc.live.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.ctc.TestHelper;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.RaceService;
import org.ctc.live.LiveShareService;
import org.ctc.live.LiveTelemetryMemory;
import org.ctc.racecast.RacecastReference;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@CtcDevSpringBootContext
@AutoConfigureMockMvc
@Tag("integration")
@Transactional
class LivePageControllerIT {

    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    @Autowired MockMvc mvc;
    @Autowired TestHelper helper;
    @Autowired RaceRepository races;
    @Autowired TeamRepository teams;
    @Autowired PlayoffMatchupRepository matchups;
    @Autowired RaceLineupRepository lineups;
    @Autowired RaceService raceService;
    @Autowired LiveTelemetryMemory telemetry;
    @Autowired LiveShareService shares;
    @PersistenceContext EntityManager entityManager;

    RacecastReference reference;
    UUID matchId;
    Race first;
    Race second;
    Driver home1;
    Driver away1;
    String homeShort;
    String awayShort;
    String title;

    @BeforeEach
    void pairing() {
        var prefix = "Test_LivePage" + UUID.randomUUID().toString().substring(0, 6);
        var fixture = helper.createFullSeasonFixture(prefix);
        matchId = fixture.match().getId();
        reference = RacecastReference.match(matchId);
        homeShort = fixture.homeTeam().getShortName();
        awayShort = fixture.awayTeam().getShortName();
        title = fixture.matchday().getLabel() + " · " + homeShort + " vs " + awayShort;
        fixture.homeTeam().setPrimaryColor("#123456");
        fixture.awayTeam().setPrimaryColor("red;a:b");
        teams.save(fixture.homeTeam());
        teams.save(fixture.awayTeam());
        first = fixture.race();
        first.setDateTime(Instant.parse("2026-12-01T20:00:00Z"));
        second = helper.createRace(fixture.matchday(), fixture.match());
        second.setHomeTeamOverride(fixture.awayTeam());
        second.setAwayTeamOverride(fixture.homeTeam());
        second.setDateTime(Instant.parse("2026-12-08T20:00:00Z"));
        races.save(first);
        races.save(second);
        fixture.match().getRaces().add(first);
        fixture.match().getRaces().add(second);
        home1 = helper.createDriver(prefix + "_H1", "H1");
        away1 = helper.createDriver(prefix + "_A1", "A1");
        for (var leg : List.of(first, second)) {
            lineups.save(new RaceLineup(leg, home1, fixture.homeTeam()));
            lineups.save(new RaceLineup(leg, away1, fixture.awayTeam()));
        }
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    void givenToken_whenOpeningPage_thenPositionsAndProvisionalScoreShown() throws Exception {
        // given
        var token = shares.issue(reference);
        telemetry.remember(first.getId(), Map.of(home1.getId(), 1, away1.getId(), 2), Set.of(), false, null);

        // when
        var html = mvc.perform(get("/live/" + token))
                .andExpect(status().isOk())
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andReturn().getResponse().getContentAsString();

        // then
        assertThat(html).as("title, drivers and the live leg score")
                .contains(title, home1.getPsnId(), away1.getPsnId(), ">20 : 17<", ">Live<", ">Upcoming<", "Provisional",
                        "Match total", "/live/" + token + "/state.json", "background-color:#123456");
        assertThat(html).as("an invalid team colour never reaches a style").doesNotContain("red;a:b");
        assertThat(html).as("the page names no internal id or reference")
                .doesNotContainPattern(UUID_TEXT).doesNotContain("match-", "playoff-");
        assertThat(html).as("the server render shows UTC").contains(" UTC");
        var upcoming = html.substring(html.indexOf(">Upcoming<"));
        assertThat(upcoming.substring(0, upcoming.indexOf("</li>")))
                .as("an upcoming leg has no score to call provisional").doesNotContain("Provisional");
    }

    @Test
    void givenToken_whenReadingState_thenDisplayDataWithoutIds() throws Exception {
        // given
        var token = shares.issue(reference);
        telemetry.remember(first.getId(), Map.of(home1.getId(), 1, away1.getId(), 2), Set.of(), true, away1.getId());

        // when
        var json = mvc.perform(get("/live/" + token + "/state.json"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.title").value(title))
                .andExpect(jsonPath("$.first.shortName").value(homeShort))
                .andExpect(jsonPath("$.first.color").value("#123456"))
                .andExpect(jsonPath("$.second.color").doesNotExist())
                .andExpect(jsonPath("$.legs[0].status").value("Live"))
                .andExpect(jsonPath("$.legs[0].provisional").value(true))
                .andExpect(jsonPath("$.legs[1].status").value("Upcoming"))
                .andExpect(jsonPath("$.legs[1].provisional").value(false))
                .andExpect(jsonPath("$.current.rows[0].position").value(1))
                .andExpect(jsonPath("$.current.rows[0].psnId").value(home1.getPsnId()))
                .andExpect(jsonPath("$.current.rows[0].team").value(homeShort))
                .andExpect(jsonPath("$.current.rows[1].fastestLap").value(true))
                .andExpect(jsonPath("$.current.points.first").value(20))
                .andExpect(jsonPath("$.current.points.second").value(19))
                .andExpect(jsonPath("$.totalProvisional").value(true))
                .andExpect(jsonPath("$.updatedAt").isString())
                .andReturn().getResponse().getContentAsString();

        // then
        assertThat(json).as("the JSON carries no driver, team or race id and no reference")
                .doesNotContainPattern(UUID_TEXT).doesNotContain("match-", "playoff-");
    }

    @Test
    void givenAllLegsSaved_whenReadingState_thenFinalScoreWithoutProvisional() throws Exception {
        // given
        var token = shares.issue(reference);
        raceService.saveResults(first.getId(), List.of(
                new RaceService.RaceResultData(home1.getId(), home1.getPsnId(), null, 1, 1, false),
                new RaceService.RaceResultData(away1.getId(), away1.getPsnId(), null, 2, 2, false)));
        raceService.saveResults(second.getId(), List.of(
                new RaceService.RaceResultData(away1.getId(), away1.getPsnId(), null, 1, 1, false),
                new RaceService.RaceResultData(home1.getId(), home1.getPsnId(), null, 2, 2, false)));
        entityManager.flush();
        entityManager.clear();

        // when / then
        mvc.perform(get("/live/" + token + "/state.json"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.legs[0].status").value("Final"))
                .andExpect(jsonPath("$.legs[1].status").value("Final"))
                .andExpect(jsonPath("$.legs[0].provisional").value(false))
                .andExpect(jsonPath("$.legs[1].provisional").value(false))
                .andExpect(jsonPath("$.current.provisional").value(false))
                .andExpect(jsonPath("$.totalProvisional").value(false))
                .andExpect(jsonPath("$.total.first").value(42))
                .andExpect(jsonPath("$.total.second").value(42));
        mvc.perform(get("/live/" + token))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("Provisional"))));
    }

    @Test
    void givenRevokedToken_whenOpeningPage_then404WithoutPairingName() throws Exception {
        // given
        var token = shares.issue(reference);
        shares.revoke(reference);

        // when / then
        mvc.perform(get("/live/" + token))
                .andExpect(status().isNotFound())
                .andExpect(content().string(not(containsString(homeShort))))
                .andExpect(content().string(not(containsString(title))));
        mvc.perform(get("/live/" + token + "/state.json"))
                .andExpect(status().isNotFound())
                .andExpect(content().string("Not found"));
    }

    @Test
    void givenUnknownPathBelowLive_whenRequesting_thenPlain404WithoutAdminPage() throws Exception {
        // when / then
        mvc.perform(get("/live/a/b"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                .andExpect(content().string(not(containsString("admin"))));
        for (var root : java.util.List.of("/live", "/live/")) {
            mvc.perform(get(root))
                    .andExpect(status().isNotFound())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                    .andExpect(content().string(not(containsString("admin"))))
                    .andExpect(content().string(not(containsString("CTC Admin"))));
        }
        mvc.perform(get("/live/short"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN));
    }

    @Test
    void whenRequestingPageAssets_thenServedFromBelowLive() throws Exception {
        // when / then
        mvc.perform(get("/live/live.js")).andExpect(status().isOk())
                .andExpect(content().string(containsString("live-board")));
        mvc.perform(get("/live/live.css")).andExpect(status().isOk());
        mvc.perform(get("/live/fonts/ConthraxSb.woff2")).andExpect(status().isOk());
    }

    @Test
    void givenMatchDetail_whenIssuingLink_thenPageShowsAbsoluteAndRelativeLink() throws Exception {
        // when
        mvc.perform(post("/admin/live-links/{ref}/issue", reference.value()))
                .andExpect(redirectedUrl("/admin/matches/" + matchId));

        // then
        var path = shares.link(reference).orElseThrow();
        mvc.perform(get("https://manager.example.test:443/admin/matches/{id}", matchId))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("value=\"https://manager.example.test" + path + "\"")))
                .andExpect(content().string(containsString(">" + path + "<")));
    }

    @Test
    void givenActiveLink_whenRevokingFromLivePage_thenBackOnLivePageWithoutLink() throws Exception {
        // given
        shares.issue(reference);

        // when
        mvc.perform(post("/admin/live-links/{ref}/revoke", reference.value()).param("raceId", first.getId().toString()))
                .andExpect(redirectedUrl("/admin/races/" + first.getId() + "/live"));

        // then
        assertThat(shares.link(reference)).isEmpty();
        mvc.perform(get("/admin/races/{id}/live", first.getId()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("No public link is active.")))
                .andExpect(content().string(containsString("Issue public link")));
    }

    @Test
    void givenUnknownPairing_whenIssuingLink_thenNotFoundAndNoToken() throws Exception {
        // given
        var unknown = RacecastReference.match(UUID.randomUUID());

        // when / then
        mvc.perform(post("/admin/live-links/{ref}/issue", unknown.value())).andExpect(status().isNotFound());
        assertThat(shares.link(unknown)).isEmpty();
    }

    @Test
    void givenPlayoffMatchup_whenIssuingLink_thenMatchupPageShowsTheLink() throws Exception {
        // given
        var fixture = helper.createFullSeasonFixture("Test_LivePagePo" + UUID.randomUUID().toString().substring(0, 6));
        var playoff = helper.createPlayoffInPhase(fixture.season(), "Test_LivePagePo Cup", 2);
        var matchup = playoff.getRounds().getFirst().getMatchups().getFirst();
        matchup.setTeam1(fixture.homeTeam());
        matchup.setTeam2(fixture.awayTeam());
        var leg = new Race();
        leg.setMatchday(fixture.matchday());
        leg.setPlayoffMatchup(matchup);
        leg = races.save(leg);
        matchup.getRaces().add(leg);
        matchups.save(matchup);
        entityManager.flush();
        var playoffReference = RacecastReference.playoff(matchup.getId());

        // when
        mvc.perform(post("/admin/live-links/{ref}/issue", playoffReference.value()))
                .andExpect(redirectedUrl("/admin/playoffs/matchup/" + matchup.getId()));

        // then
        var path = shares.link(playoffReference).orElseThrow();
        mvc.perform(get("/admin/playoffs/matchup/{id}", matchup.getId()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(">" + path + "<")))
                .andExpect(content().string(containsString("Revoke link")))
                .andExpect(content().string(containsString("href=\"/admin/races/" + leg.getId() + "/live\"")));
    }

    @Test
    void givenLegLinkedToMatchAndPlayoffMatchup_whenOpeningMatchDetail_thenPlayoffReferenceAndLinkShown() throws Exception {
        // given
        var fixture = helper.createFullSeasonFixture("Test_LivePageBoth" + UUID.randomUUID().toString().substring(0, 6));
        var playoff = helper.createPlayoffInPhase(fixture.season(), "Test_LivePageBoth Cup", 2);
        var matchup = playoff.getRounds().getFirst().getMatchups().getFirst();
        matchup.setTeam1(fixture.homeTeam());
        matchup.setTeam2(fixture.awayTeam());
        var leg = fixture.race();
        leg.setPlayoffMatchup(matchup);
        races.save(leg);
        matchup.getRaces().add(leg);
        matchups.save(matchup);
        entityManager.flush();
        entityManager.clear();
        var playoffReference = RacecastReference.playoff(matchup.getId());
        shares.issue(playoffReference);
        var path = shares.link(playoffReference).orElseThrow();

        // when / then
        mvc.perform(get("/admin/matches/{id}", fixture.match().getId()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(">" + playoffReference.value() + "<")))
                .andExpect(content().string(containsString(">" + path + "<")))
                .andExpect(content().string(containsString("href=\"/admin/races/" + leg.getId() + "/live\"")))
                .andExpect(content().string(not(containsString(RacecastReference.match(fixture.match().getId()).value()))));
    }
}
