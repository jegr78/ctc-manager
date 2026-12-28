package org.ctc.admin.controller;

import org.ctc.TestHelper;
import org.ctc.admin.service.MatchResultsGraphicService;
import org.ctc.admin.service.MatchdayOverviewGraphicService;
import org.ctc.admin.service.MatchdayResultsGraphicService;
import org.ctc.admin.service.MatchdayScheduleGraphicService;
import org.ctc.admin.service.BroadcastGraphicStore;
import org.ctc.admin.service.MatchdayPairingsGraphicService;
import org.ctc.domain.exception.GraphicRenderException;
import org.ctc.domain.model.Match;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.MatchdayRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.hamcrest.Matchers.containsString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
class MatchdayControllerTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private MatchdayRepository matchdayRepository;
    @Autowired private MatchRepository matchRepository;
    @Autowired private TestHelper testHelper;
    @Autowired private org.ctc.domain.service.PlayoffService playoffService;
    @Autowired private org.ctc.domain.service.PlayoffSeedingService playoffSeedingService;

    @MockitoBean private MatchdayOverviewGraphicService overviewGraphicService;
    @MockitoBean private MatchdayScheduleGraphicService scheduleGraphicService;
    @MockitoBean private MatchdayResultsGraphicService resultsGraphicService;
    @MockitoBean private MatchResultsGraphicService matchResultsGraphicService;
    @MockitoBean private org.ctc.trailer.TrailerViewService trailerViews;
    @MockitoBean private MatchdayPairingsGraphicService pairingsGraphicService;
    @MockitoBean private BroadcastGraphicStore broadcastGraphicStore;

    @Test
    void givenOverlongWeekend_whenSavePairings_thenFieldErrorAndDeadlineRemainVisible() throws Exception {
        // given
        var fixture = testHelper.createFullSeasonFixture("Test Pairings Editor");
        // when / then
        mockMvc.perform(post("/admin/matchdays/" + fixture.matchday().getId() + "/save-pairings")
                        .param("id", fixture.matchday().getId().toString())
                        .param("pickDeadline", "2028-05-20T20:00")
                        .param("scheduledWeekend", "x".repeat(65)))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrors("form", "scheduledWeekend"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"scheduledWeekend-error\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("2028-05-20T20:00")));
    }

    @Test
    void givenExistingMatchday_whenGetMatchdayDetail_thenReturnsDetailView() throws Exception {
        // given
        var season = testHelper.createSeason("MD Detail Season");
        var matchday = testHelper.createMatchdayInRegularPhase(season, "Test Matchday", 1);

        // when
        mockMvc.perform(get("/admin/matchdays/" + matchday.getId()))
                // then
                .andExpect(status().isOk())
                .andExpect(view().name("admin/matchday-detail"))
                .andExpect(model().attributeExists("matchday"));
    }

    @Test
    void givenRaceWithoutLineup_whenGetMatchdayDetail_thenTheMatchLinksToItsLineupEditor() throws Exception {
        // given
        var fixture = testHelper.createFullSeasonFixture("Test_MDL");
        fixture.match().getRaces().add(fixture.race());
        fixture.matchday().getMatches().add(fixture.match());

        // when
        var page = org.jsoup.Jsoup.parse(mockMvc.perform(get("/admin/matchdays/" + fixture.matchday().getId()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());

        // then
        var lineups = page.select("[data-testid=match-lineups]");
        assertThat(lineups.text()).isEqualTo("Lineups 0/1");
        assertThat(lineups.attr("href")).isEqualTo("/admin/races/" + fixture.race().getId() + "/lineup");
        assertThat(page.select("#matchday-lineup, a[href='#matchday-lineup']")).as("the driver list is gone").isEmpty();
    }

    @Test
    void givenHalfScoredMatch_whenGetMatchdayDetail_thenRendersWithoutNpe() throws Exception {
        // given — exactly one of home/away score null must not NPE in the OGNL score comparison
        var season = testHelper.createSeason("MD Half Score Season");
        var matchday = testHelper.createMatchdayInRegularPhase(season, "Half Score MD", 1);
        var home = testHelper.createTeam("MD HS Home", "mdhsh");
        var away = testHelper.createTeam("MD HS Away", "mdhsa");
        Match match = testHelper.createMatch(matchday, home, away);
        match.setHomeScore(50);
        match.setAwayScore(null);
        matchRepository.save(match);
        matchday.getMatches().add(match);
        matchdayRepository.save(matchday);

        // when / then — renders without NPE and still shows the one known score
        mockMvc.perform(get("/admin/matchdays/" + matchday.getId()))
                .andExpect(status().isOk())
                .andExpect(view().name("admin/matchday-detail"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(">50<")));
    }

    @Test
    void whenGetMatchdays_thenReturnsMatchdaysView() throws Exception {
        // when
        mockMvc.perform(get("/admin/matchdays"))
                // then
                .andExpect(status().isOk())
                .andExpect(view().name("admin/matchdays"))
                .andExpect(model().attributeExists("matchdays", "seasons"));
    }

    @Test
    void givenSeasonId_whenGetMatchdaysBySeasonId_thenReturnsFilteredMatchdays() throws Exception {
        // given
        var season = testHelper.createSeason("MD List Season");
        testHelper.createMatchdayInRegularPhase(season, "List MD1", 1);

        // when
        mockMvc.perform(get("/admin/matchdays").param("seasonId", season.getId().toString()))
                // then
                .andExpect(status().isOk())
                .andExpect(view().name("admin/matchdays"))
                .andExpect(model().attributeExists("matchdays", "selectedSeasonId"));
    }

    @Test
    void givenKnockoutRace_whenListAndItsMatchdayShown_thenItShowsThePairingAndLeadsToThePlayoffs() throws Exception {
        // given
        var season = testHelper.createSeason("MD Knockout Season");
        var playoff = playoffService.createPlayoff(season.getId(), "MD Knockout", 2);
        var matchup = playoff.getRounds().getFirst().getMatchups().getFirst();
        playoffSeedingService.seedTeam(matchup.getId(), testHelper.createTeam("MD Knockout One", "T-KO1").getId(), 1);
        playoffSeedingService.seedTeam(matchup.getId(), testHelper.createTeam("MD Knockout Two", "T-KO2").getId(), 2);
        var matchday = playoffService.addRaceToMatchup(matchup.getId(), null, null, null).getMatchday();

        // when / then
        mockMvc.perform(get("/admin/matchdays").param("seasonId", season.getId().toString()))
                .andExpect(model().attribute("matchdays", org.hamcrest.Matchers.empty()))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Open them under")));
        var page = org.jsoup.Jsoup.parse(mockMvc.perform(get("/admin/matchdays/" + matchday.getId())).andReturn().getResponse().getContentAsString());
        assertThat(page.select(".back-link").attr("href")).isEqualTo("/admin/playoffs?seasonId=" + season.getId());
        assertThat(page.select(".workspace-summary")).as("the race would read as unscheduled").isEmpty();
        var row = page.select("[data-testid=knockout-race]");
        assertThat(row.select(".match-team-name").eachText()).containsExactly("T-KO1", "T-KO2");
        assertThat(row.select("a").eachAttr("href")).contains("/admin/playoffs/matchup/" + matchup.getId());
        mockMvc.perform(get("/admin/matchdays/" + matchday.getId() + "/edit"))
                .andExpect(model().attribute("returnUrl", "/admin/matchdays/" + matchday.getId()));
        assertThat(page.select("#matchday-picks")).hasSize(1);
        assertThat(page.select("#matchday-graphics, #matchday-trailer")).as("the bracket has the graphics of a round").isEmpty();
        mockMvc.perform(post("/admin/matchdays/" + matchday.getId() + "/delete"))
                .andExpect(redirectedUrl("/admin/playoffs?seasonId=" + season.getId()));
    }

    @Test
    void whenGetNewMatchdayForm_thenReturnsMatchdayForm() throws Exception {
        // when
        mockMvc.perform(get("/admin/matchdays/new"))
                // then
                .andExpect(status().isOk())
                .andExpect(view().name("admin/matchday-form"))
                .andExpect(model().attributeExists("form", "seasons"))
                .andExpect(model().attribute("pageTitle", "New Matchday"));
    }

    @Test
    void givenSeasonId_whenGetNewMatchdayFormWithSeasonId_thenReturnsPrefilledForm() throws Exception {
        // given
        var season = testHelper.createSeason("MD Create Season");

        // when
        mockMvc.perform(get("/admin/matchdays/new").param("seasonId", season.getId().toString()))
                // then
                .andExpect(status().isOk())
                .andExpect(view().name("admin/matchday-form"))
                .andExpect(model().attributeExists("form", "season", "seasons"))
                .andExpect(model().attribute("form", org.hamcrest.Matchers.hasProperty("seasonId", org.hamcrest.Matchers.equalTo(season.getId()))));
    }

    @Test
    void givenExistingMatchday_whenGetEditForm_thenReturnsMatchdayForm() throws Exception {
        // given
        var season = testHelper.createSeason("MD Edit Season");
        var matchday = testHelper.createMatchdayInRegularPhase(season, "Edit MD", 1);

        // when
        mockMvc.perform(get("/admin/matchdays/" + matchday.getId() + "/edit"))
                // then
                .andExpect(status().isOk())
                .andExpect(view().name("admin/matchday-form"))
                .andExpect(model().attributeExists("form", "season", "seasons"))
                .andExpect(model().attribute("pageTitle", "Edit Matchday"));
    }

    @Test
    void givenValidMatchdayForm_whenSaveNewMatchday_thenRedirectsWithSuccess() throws Exception {
        // given
        var season = testHelper.createSeason("MD Save Season");

        // when
        mockMvc.perform(post("/admin/matchdays/save")
                        .param("label", "New Test Matchday")
                        .param("sortIndex", "1")
                        .param("seasonId", season.getId().toString()))
                // then
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("successMessage"));
    }

    @Test
    void givenExistingMatchday_whenSaveUpdatedMatchday_thenRedirectsAndUpdates() throws Exception {
        // given
        var season = testHelper.createSeason("MD Update Season");
        var matchday = testHelper.createMatchdayInRegularPhase(season, "Original", 1);

        // when
        mockMvc.perform(post("/admin/matchdays/save")
                        .param("id", matchday.getId().toString())
                        .param("label", "Updated Label")
                        .param("sortIndex", "2")
                        .param("seasonId", season.getId().toString()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("successMessage"));

        // then
        var updated = matchdayRepository.findById(matchday.getId()).orElseThrow();
        assertEquals("Updated Label", updated.getLabel());
    }

    @Test
    void givenMatchdayOfAnotherSeason_whenSaved_thenConflictAndUnchanged() throws Exception {
        // given
        var season = testHelper.createSeason("Test_MD Target Season");
        var other = testHelper.createSeason("Test_MD Other Season");
        var matchday = testHelper.createMatchdayInRegularPhase(other, "Test_MD Foreign", 1);

        // when
        mockMvc.perform(post("/admin/matchdays/save")
                        .param("id", matchday.getId().toString())
                        .param("label", "Test_MD Moved")
                        .param("sortIndex", "2")
                        .param("seasonId", season.getId().toString()))
                // then
                .andExpect(status().isConflict())
                .andExpect(model().attribute("message", "A matchday cannot move to another season"));
        assertEquals("Test_MD Foreign", matchdayRepository.findById(matchday.getId()).orElseThrow().getLabel());
    }

    @Test
    void givenBlankLabel_whenSaveMatchday_thenReturnsFormWithErrors() throws Exception {
        // given
        var season = testHelper.createSeason("MD Validation Season");

        // when
        mockMvc.perform(post("/admin/matchdays/save")
                        .param("label", "")
                        .param("sortIndex", "1")
                        .param("seasonId", season.getId().toString()))
                // then
                .andExpect(status().isOk())
                .andExpect(view().name("admin/matchday-form"))
                .andExpect(model().attributeHasFieldErrors("form", "label"))
                .andExpect(model().attribute("pageTitle", "New Matchday"));
    }

    @Test
    void givenExistingMatchday_whenDeleteMatchday_thenRedirectsAndRemoves() throws Exception {
        // given
        var season = testHelper.createSeason("MD Delete Season");
        var matchday = testHelper.createMatchdayInRegularPhase(season, "Delete MD", 1);

        // when
        mockMvc.perform(post("/admin/matchdays/" + matchday.getId() + "/delete"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("successMessage"));

        // then
        assertFalse(matchdayRepository.findById(matchday.getId()).isPresent());
    }

    @Test
    void givenSeasonWithMatchday_whenGetMatchdaysBySeasonJson_thenReturnsJsonArray() throws Exception {
        // given
        var season = testHelper.createSeason("MD JSON Season");
        testHelper.createMatchdayInRegularPhase(season, "JSON MD1", 1);

        // when
        mockMvc.perform(get("/admin/matchdays/by-season")
                        .param("seasonId", season.getId().toString()))
                // then
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$[0].label").value("JSON MD1"));
    }

    @Test
    void givenUnknownSeasonId_whenGetMatchdaysBySeasonJson_thenReturnsEmptyArray() throws Exception {
        // when
        mockMvc.perform(get("/admin/matchdays/by-season")
                        .param("seasonId", java.util.UUID.randomUUID().toString()))
                // then
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void givenValidRequest_whenCreateInlineMatchday_thenReturnsCreatedJson() throws Exception {
        // given
        var season = testHelper.createSeason("MD Inline Season");

        // when
        mockMvc.perform(post("/admin/matchdays/create-inline")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"seasonId\":\"" + season.getId() + "\",\"label\":\"Inline MD\"}"))
                // then
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.label").value("Inline MD"));
    }


    @Test
    void givenMatchdayWithMatches_whenGetDetail_thenGraphicFlagsPresent() throws Exception {
        // given
        var fixture = testHelper.createFullSeasonFixture("GfxFlags");
        var matchday = fixture.matchday();

        // when
        mockMvc.perform(get("/admin/matchdays/" + matchday.getId()))
                // then
                .andExpect(status().isOk())
                .andExpect(model().attributeExists("hasMatches", "hasSchedule", "hasResults"));
    }

    @Test
    void givenMatchdayWithNoMatches_whenGetDetail_thenHasMatchesFalse() throws Exception {
        // given
        var season = testHelper.createSeason("GfxEmpty Season");
        var matchday = testHelper.createMatchdayInRegularPhase(season, "GfxEmpty MD", 1);

        // when
        mockMvc.perform(get("/admin/matchdays/" + matchday.getId()))
                // then
                .andExpect(status().isOk())
                .andExpect(model().attribute("hasMatches", false));
    }

    @Test
    void givenDuplicateLabel_whenCreateInlineMatchday_thenReturnsConflict() throws Exception {
        // given
        var season = testHelper.createSeason("MD Dup Inline Season");
        testHelper.createMatchdayInRegularPhase(season, "Existing MD", 1);

        // when
        mockMvc.perform(post("/admin/matchdays/create-inline")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"seasonId\":\"" + season.getId() + "\",\"label\":\"Existing MD\"}"))
                // then
                .andExpect(status().isConflict());
    }


    @Test
    void givenRuntimeException_whenGenerateOverviewGraphic_thenReturns500() throws Exception {
        // given
        var season = testHelper.createSeason("MD OvEx Season");
        var matchday = testHelper.createMatchdayInRegularPhase(season, "OvEx MD", 1);
        when(overviewGraphicService.generateOverview(any(), any())).thenThrow(new RuntimeException("Playwright failure"));

        // when
        mockMvc.perform(post("/admin/matchdays/" + matchday.getId() + "/download-overview"))
                // then
                .andExpect(status().isInternalServerError());
    }

    @Test
    void givenBrowserThatDrawsNothing_whenGenerateOverviewGraphic_thenThePageShowsTheMessage() throws Exception {
        // given
        var season = testHelper.createSeason("MD OvNd Season");
        var matchday = testHelper.createMatchdayInRegularPhase(season, "OvNd MD", 1);
        when(overviewGraphicService.generateOverview(any(), any())).thenThrow(new GraphicRenderException("The browser could not draw the graphic. Try again.", null));

        // when
        mockMvc.perform(post("/admin/matchdays/" + matchday.getId() + "/download-overview"))
                // then
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().string(containsString("Graphic not drawn")))
                .andExpect(content().string(containsString("The browser could not draw the graphic. Try again.")));
    }

    @Test
    void givenRuntimeException_whenGenerateScheduleGraphic_thenReturns500() throws Exception {
        // given
        var season = testHelper.createSeason("MD SchEx Season");
        var matchday = testHelper.createMatchdayInRegularPhase(season, "SchEx MD", 1);
        when(scheduleGraphicService.generateSchedule(any())).thenThrow(new RuntimeException("Playwright failure"));

        // when
        mockMvc.perform(post("/admin/matchdays/" + matchday.getId() + "/download-schedule"))
                // then
                .andExpect(status().isInternalServerError());
    }

    @Test
    void givenRuntimeException_whenGenerateResultsGraphic_thenReturns500() throws Exception {
        // given
        var season = testHelper.createSeason("MD ResEx Season");
        var matchday = testHelper.createMatchdayInRegularPhase(season, "ResEx MD", 1);
        when(resultsGraphicService.generateResults(any())).thenThrow(new RuntimeException("Playwright failure"));

        // when
        mockMvc.perform(post("/admin/matchdays/" + matchday.getId() + "/download-results"))
                // then
                .andExpect(status().isInternalServerError());
    }

    @Test
    void givenRuntimeException_whenGenerateMatchResultsGraphic_thenReturns500() throws Exception {
        // given
        var fixture = testHelper.createFullSeasonFixture("MdMREx");
        var matchday = fixture.matchday();
        var match = fixture.match();
        when(matchResultsGraphicService.generateMatchResults(any())).thenThrow(new RuntimeException("Playwright failure"));

        // when
        mockMvc.perform(post("/admin/matchdays/" + matchday.getId() + "/matches/" + match.getId() + "/download-match-results"))
                // then
                .andExpect(status().isInternalServerError());
    }

    @Test
    void givenMatchdayWithPairings_whenDetailShown_thenTheShareKitOffersGraphicsAndLabelledTexts() throws Exception {
        // given
        var fixture = testHelper.createFullSeasonFixture("MdSocial");
        var matchday = fixture.matchday();
        matchday.getMatches().add(fixture.match());

        // when
        mockMvc.perform(get("/admin/matchdays/" + matchday.getId()))
                // then
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Social media: Pairings")))
                .andExpect(content().string(containsString("data-src=\"/admin/matchdays/" + matchday.getId() + "/social/pairings.png?format=portrait\"")))
                .andExpect(content().string(containsString("<label for=\"social-pairings-instagram\">Text for Instagram</label>")))
                .andExpect(content().string(containsString("MdSocial MD1 pairings are set: MdSocial_HOM vs MdSocial_AWY")));
    }

    @Test
    void whenPortraitPreviewRequested_thenRendersItUncachedWithoutKeepingIt() throws Exception {
        // given
        var matchday = testHelper.createFullSeasonFixture("MdSocPrev").matchday();
        when(pairingsGraphicService.generatePairingsPortrait(any())).thenReturn(new byte[] {1, 2});

        // when
        mockMvc.perform(get("/admin/matchdays/" + matchday.getId() + "/social/pairings.png").param("format", "portrait"))
                // then
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_PNG))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().bytes(new byte[] {1, 2}));
        verifyNoInteractions(broadcastGraphicStore);
    }

    @Test
    void whenLandscapePreviewRequested_thenRacecastKeepsNoCopy() throws Exception {
        // given
        var matchday = testHelper.createFullSeasonFixture("MdSocLand").matchday();
        when(pairingsGraphicService.generatePairings(any())).thenReturn(new byte[] {3});

        // when
        mockMvc.perform(get("/admin/matchdays/" + matchday.getId() + "/social/pairings.png").param("format", "landscape"))
                // then
                .andExpect(status().isOk());
        verifyNoInteractions(broadcastGraphicStore);
    }

    @Test
    void whenPortraitDownloaded_thenItIsAnAttachmentNamedFor4x5() throws Exception {
        // given
        var matchday = testHelper.createFullSeasonFixture("MdSocDl").matchday();
        when(pairingsGraphicService.generatePairingsPortrait(any())).thenReturn(new byte[] {4});

        // when
        mockMvc.perform(post("/admin/matchdays/" + matchday.getId() + "/download-pairings").param("format", "portrait"))
                // then
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"mdsocdl-md1-pairings-4x5.png\""));
        verifyNoInteractions(broadcastGraphicStore);
    }

    @Test
    void whenLandscapeDownloaded_thenRacecastKeepsItAsTheMatchupsGraphic() throws Exception {
        // given
        var matchday = testHelper.createFullSeasonFixture("MdSocKeep").matchday();
        when(pairingsGraphicService.generatePairings(any())).thenReturn(new byte[] {5});

        // when
        mockMvc.perform(post("/admin/matchdays/" + matchday.getId() + "/download-pairings").param("format", "landscape"))
                // then
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"mdsockeep-md1-pairings.png\""));
        verify(broadcastGraphicStore).storeMatchday(matchday.getId(), BroadcastGraphicStore.Kind.MATCHUPS, new byte[] {5});
    }

    @Test
    void givenUnknownFormat_whenPreviewRequested_thenBadRequest() throws Exception {
        // given
        var matchday = testHelper.createFullSeasonFixture("MdSocBad").matchday();

        // when
        mockMvc.perform(get("/admin/matchdays/" + matchday.getId() + "/social/pairings.png").param("format", "square"))
                // then
                .andExpect(status().isBadRequest());
        verifyNoInteractions(pairingsGraphicService);
    }

    @Test
    void givenPlayedPairing_whenDetailShown_thenTheResultsKitAppears() throws Exception {
        // given
        var fixture = testHelper.createFullSeasonFixture("MdSocRes");
        var matchday = fixture.matchday();
        var match = fixture.match();
        match.setHomeScore(52);
        match.setAwayScore(38);
        matchday.getMatches().add(match);

        // when
        mockMvc.perform(get("/admin/matchdays/" + matchday.getId()))
                // then
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Social media: Results")))
                .andExpect(content().string(containsString("data-src=\"/admin/matchdays/" + matchday.getId() + "/social/results.png?format=portrait\"")))
                .andExpect(content().string(containsString("MdSocRes MD1 results: MdSocRes_HOM 52:38 MdSocRes_AWY")));
    }

    @Test
    void whenResultsPortraitPreviewed_thenItIsRenderedUncached() throws Exception {
        // given
        var matchday = testHelper.createFullSeasonFixture("MdSocResP").matchday();
        when(resultsGraphicService.generateResultsPortrait(any())).thenReturn(new byte[] {6});

        // when
        mockMvc.perform(get("/admin/matchdays/" + matchday.getId() + "/social/results.png").param("format", "portrait"))
                // then
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().bytes(new byte[] {6}));
    }

    @Test
    void whenResultsDownloadedWithoutFormat_thenTheLandscapeGraphicKeepsItsName() throws Exception {
        // given
        var matchday = testHelper.createFullSeasonFixture("MdSocResL").matchday();
        when(resultsGraphicService.generateResults(any())).thenReturn(new byte[] {7});

        // when
        mockMvc.perform(post("/admin/matchdays/" + matchday.getId() + "/download-results"))
                // then
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"mdsocresl-md1-results.png\""));
    }

    @Test
    void whenMatchResultPortraitDownloaded_thenItIsNamedForTheMatchAnd4x5() throws Exception {
        // given
        var fixture = testHelper.createFullSeasonFixture("MdSocMr");
        when(matchResultsGraphicService.generateMatchResultsPortrait(any())).thenReturn(new byte[] {8});

        // when
        mockMvc.perform(post("/admin/matchdays/" + fixture.matchday().getId() + "/matches/" + fixture.match().getId()
                        + "/download-match-results").param("format", "portrait"))
                // then
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"mdsocmr-hom-vs-mdsocmr-awy-match-results-4x5.png\""));
    }

    @Test
    void whenMatchResultPreviewed_thenItIsRenderedUncached() throws Exception {
        // given
        var fixture = testHelper.createFullSeasonFixture("MdSocMrP");
        when(matchResultsGraphicService.generateMatchResults(any())).thenReturn(new byte[] {9});

        // when
        mockMvc.perform(get("/admin/matchdays/" + fixture.matchday().getId() + "/matches/" + fixture.match().getId()
                        + "/social/match-results.png").param("format", "landscape"))
                // then
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().bytes(new byte[] {9}));
    }

    @Test
    void givenThreeMatchdays_whenOpeningANewOne_thenTheNextSortOrderIsProposed() throws Exception {
        // given
        var season = testHelper.createSeason("Test_MD Next Order");
        for (int index = 0; index < 3; index++) testHelper.createMatchdayInRegularPhase(season, "Test_MD " + index, index);

        // when / then
        mockMvc.perform(get("/admin/matchdays/new").param("seasonId", season.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(model().attribute("form", org.hamcrest.Matchers.hasProperty("sortIndex", org.hamcrest.Matchers.is(3))));
    }

    @Test
    void givenTakenSortOrder_whenSavingAnotherMatchday_thenItIsRejectedWithTheNextFreeNumber() throws Exception {
        // given
        var season = testHelper.createSeason("Test_MD Taken Order");
        testHelper.createMatchdayInRegularPhase(season, "Test_MD First", 0);

        // when
        mockMvc.perform(post("/admin/matchdays/save")
                        .param("label", "Test_MD Second").param("sortIndex", "0").param("seasonId", season.getId().toString()))
                // then
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrors("form", "sortIndex"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("The next free number is 1")));
    }

    @Test
    void givenHistoricSharedSortOrder_whenRenamingOneOfThem_thenItIsSaved() throws Exception {
        // given
        var season = testHelper.createSeason("Test_MD Shared Order");
        testHelper.createMatchdayInRegularPhase(season, "Test_MD First", 0);
        var second = testHelper.createMatchdayInRegularPhase(season, "Test_MD Second", 0);

        // when / then
        mockMvc.perform(post("/admin/matchdays/save").param("id", second.getId().toString())
                        .param("label", "Test_MD Renamed").param("sortIndex", "0").param("seasonId", season.getId().toString()))
                .andExpect(status().is3xxRedirection());
    }
}
