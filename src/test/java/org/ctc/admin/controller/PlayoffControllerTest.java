package org.ctc.admin.controller;

import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.*;
import org.ctc.domain.service.PlayoffSeedingService;
import org.ctc.domain.service.PlayoffService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
class PlayoffControllerTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private SeasonRepository seasonRepository;
    @Autowired private TeamRepository teamRepository;
    @Autowired private DriverRepository driverRepository;
    @Autowired private SeasonDriverRepository seasonDriverRepository;
    @Autowired private PlayoffRepository playoffRepository;
    @Autowired private PlayoffService playoffService;
    @Autowired private org.ctc.domain.repository.PlayoffMatchupRepository matchupRepository;
    @Autowired private PlayoffSeedingService playoffSeedingService;
    @Autowired private TestHelper testHelper;
    @Autowired private TrackRepository trackRepository;
    @Autowired private jakarta.persistence.EntityManager entityManager;
    @Autowired private org.ctc.domain.service.FileStorageService fileStorage;

    private Season season;

    @BeforeEach
    void setUp() {
        seasonRepository.findByActiveTrue().ifPresent(previous -> {
            previous.setActive(false);
            seasonRepository.saveAndFlush(previous);
        });
        season = testHelper.createSeason("Playoff Controller Test " + UUID.randomUUID().toString().substring(0, 8));
        season.setActive(true);

        String[] names = {"AA", "BB", "CC", "DD"};
        for (String name : names) {
            var team = teamRepository.save(new Team(name + " Racing", name));
            season.addTeam(team);
            var driver = driverRepository.save(new Driver(name.toLowerCase() + "_test", name + " Driver"));
            seasonDriverRepository.save(new SeasonDriver(season, driver, team));
        }
        season = seasonRepository.save(season);
    }

    @ParameterizedTest
    @EnumSource(value = PhaseType.class, names = {"PLAYOFF", "PLACEMENT"})
    void givenADecidedKnockoutMatch_whenItsBroadcastIsSaved_thenLinkAndStreamerAreStoredAndShownInTheForm(PhaseType type) throws Exception {
        // given
        var matchup = knockoutMatch(type);
        playoffService.declareWalkover(matchup.getId(), matchup.getTeam2().getId(), "Test no show");

        // when
        mockMvc.perform(post(broadcastUrl(matchup)).param("streamLink", " https://youtu.be/test-1 ").param("streamer", " Test streamer "))
                .andExpect(redirectedUrl("/admin/playoffs/matchup/" + matchup.getId())).andExpect(flash().attribute("successMessage", "Broadcast saved"));

        // then
        entityManager.flush();
        entityManager.clear();
        var stored = matchupRepository.findById(matchup.getId()).orElseThrow();
        assertEquals("https://youtu.be/test-1", stored.getStreamLink());
        assertEquals("Test streamer", stored.getStreamer());
        assertNotNull(stored.getWinner(), "the decision stays");
        mockMvc.perform(get("/admin/playoffs/matchup/" + matchup.getId())).andExpect(content().string(containsString("value=\"https://youtu.be/test-1\"")))
                .andExpect(content().string(containsString("value=\"Test streamer\"")));

        // when
        mockMvc.perform(post(broadcastUrl(matchup)).param("streamLink", "").param("streamer", ""));

        // then
        assertNull(stored(matchup).getStreamLink());
        assertNull(stored(matchup).getStreamer());
    }

    @ParameterizedTest
    @ValueSource(strings = {"javascript:alert(1)", "ftp://example.test/a", "https://user:secret@example.test/a", "twitch.tv/ctc"})
    void givenTextThatIsNoWebAddress_whenABroadcastIsSaved_thenTheFieldExplainsItAndNothingIsStored(String link) throws Exception {
        // given
        var matchup = knockoutMatch(PhaseType.PLAYOFF);

        // when / then
        mockMvc.perform(post(broadcastUrl(matchup)).param("streamLink", link).param("streamer", "Test streamer"))
                .andExpect(status().isOk()).andExpect(view().name("admin/playoff-matchup"))
                .andExpect(model().attributeHasFieldErrors("broadcastForm", "streamLink"))
                .andExpect(content().string(containsString("id=\"streamLink-error\""))).andExpect(content().string(containsString("value=\"Test streamer\"")));
        assertNull(stored(matchup).getStreamer());
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://stra\u00DFe.example/a", "https://\u03C3\u03BF\u03C6\u03CC\u03C2.example/a"})
    void givenAHostThatBrowsersReadDifferently_whenABroadcastIsSaved_thenTheMessageNamesTheAsciiForm(String link) throws Exception {
        // given
        var matchup = knockoutMatch(PhaseType.PLAYOFF);

        // when / then
        mockMvc.perform(post(broadcastUrl(matchup)).param("streamLink", link)).andExpect(content().string(containsString("form that starts with xn--")));
        assertNull(stored(matchup).getStreamLink());
    }

    @Test
    void givenAnUnusableStoredLink_whenOnlyTheStreamerChanges_thenBothAreKept() throws Exception {
        // given
        var matchup = knockoutMatch(PhaseType.PLAYOFF);
        matchup.setStreamLink("see Discord");
        matchupRepository.saveAndFlush(matchup);

        // when
        mockMvc.perform(post(broadcastUrl(matchup)).param("streamLink", "see Discord").param("streamer", "Test streamer"))
                .andExpect(status().is3xxRedirection());

        // then
        assertEquals("see Discord", stored(matchup).getStreamLink());
        assertEquals("Test streamer", stored(matchup).getStreamer());
    }

    private PlayoffMatchup knockoutMatch(PhaseType type) {
        var bracket = playoffService.createBracket(season.getId(), new PlayoffService.BracketSetup(type, "Test Broadcast", 2,
                type == PhaseType.PLAYOFF ? 1 : 9, PlacementMatches.NONE, 1, null, null, null, null, null, null, false));
        var matchup = bracket.getRounds().getFirst().getMatchups().getFirst();
        matchup.setTeam1(season.getSeasonTeams().get(0).getTeam());
        matchup.setTeam2(season.getSeasonTeams().get(1).getTeam());
        return matchupRepository.saveAndFlush(matchup);
    }

    private static String broadcastUrl(PlayoffMatchup matchup) {
        return "/admin/playoffs/matchup/" + matchup.getId() + "/broadcast";
    }

    private PlayoffMatchup stored(PlayoffMatchup matchup) {
        entityManager.flush();
        entityManager.clear();
        return matchupRepository.findById(matchup.getId()).orElseThrow();
    }

    @Test
    void givenAMatchup_whenHomeAndAwayAreSwappedOnItsPage_thenThePageNamesTheNewHomeTeamOfEachRace() throws Exception {
        // given
        var playoff = playoffService.createPlayoff(season.getId(), "Test Swap", 2);
        var matchup = playoff.getRounds().getFirst().getMatchups().getFirst();
        var url = "/admin/playoffs/matchup/" + matchup.getId();
        mockMvc.perform(get(url)).andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.not(containsString("swap-home"))));
        playoffSeedingService.seedTeam(matchup.getId(), season.getTeams().get(0).getId(), 1);
        playoffSeedingService.seedTeam(matchup.getId(), season.getTeams().get(1).getId(), 2);
        playoffService.addRaceToMatchup(matchup.getId(), null, null, null);
        mockMvc.perform(get(url)).andExpect(content().string(containsString("keep-home")));

        // when
        var first = season.getTeams().get(0).getId().toString();
        mockMvc.perform(post(url + "/keep-home").param("expectedHome", first)).andExpect(redirectedUrl(url))
                .andExpect(flash().attribute("successMessage", "AA stays at home, whatever the seeds say"));
        mockMvc.perform(get(url)).andExpect(content().string(containsString("AA is at home, set by hand.")))
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString("keep-home"))));
        mockMvc.perform(post(url + "/swap-home").param("expectedHome", first)).andExpect(redirectedUrl(url))
                .andExpect(flash().attribute("successMessage", containsString("BB is at home now.")));
        mockMvc.perform(post(url + "/swap-home").param("expectedHome", first)).andExpect(redirectedUrl(url))
                .andExpect(flash().attribute("errorMessage", containsString("BB is at home now")));

        // then
        mockMvc.perform(get(url)).andExpect(content().string(containsString("BB is at home, set by hand.")))
                .andExpect(content().string(containsString("<td>BB</td>")));
    }

    @Test
    void givenABye_whenHomeAndAwayAreSwapped_thenTheReasonIsShown() throws Exception {
        // given
        var playoff = playoffService.createPlayoff(season.getId(), "Test Swap Bye", 2);
        var url = "/admin/playoffs/matchup/" + playoff.getRounds().getFirst().getMatchups().getFirst().getId();

        // when / then
        mockMvc.perform(post(url + "/swap-home").param("expectedHome", java.util.UUID.randomUUID().toString())).andExpect(redirectedUrl(url))
                .andExpect(flash().attribute("errorMessage", "Home and away can only be swapped between two teams"));
    }

    @Test
    void givenDuplicateSeedNumber_whenSeedingSaved_thenTheFormReturnsWithTheSubmittedValues() throws Exception {
        // given
        var playoff = playoffService.createPlayoff(season.getId(), "Test Rejected Seeding", 2);
        var matchup = playoff.getRounds().getFirst().getMatchups().getFirst();
        var first = season.getTeams().get(0).getId().toString();
        var second = season.getTeams().get(1).getId().toString();

        // when
        var rejected = mockMvc.perform(post("/admin/playoffs/" + playoff.getId() + "/seed")
                        .param("seeds[0].matchupId", matchup.getId().toString()).param("seeds[0].slot", "1")
                        .param("seeds[0].teamId", first).param("seeds[0].seedNumber", "7")
                        .param("seeds[1].matchupId", matchup.getId().toString()).param("seeds[1].slot", "2")
                        .param("seeds[1].teamId", second).param("seeds[1].seedNumber", "7"))
                .andExpect(redirectedUrl("/admin/playoffs/" + playoff.getId() + "/seed")).andReturn();

        // then
        var page = org.jsoup.Jsoup.parse(mockMvc.perform(get("/admin/playoffs/" + playoff.getId() + "/seed")
                .flashAttrs(rejected.getFlashMap())).andReturn().getResponse().getContentAsString());
        assertTrue(page.text().contains("Seed number 7 is assigned to more than one team"), "the page names the duplicate");
        assertEquals(java.util.List.of(first, second), page.select(".seed-team-slot option[selected]").eachAttr("value"), "submitted teams");
        assertEquals(java.util.List.of("7", "7"), page.select(".seed-input").eachAttr("value"), "submitted seed numbers");
    }

    @ParameterizedTest
    @ValueSource(strings = {"99999999999", "200", "0", "-3"})
    void givenSeedNumberOutOfRange_whenSeedingSaved_thenTheFormReturnsWithTheTeamsAndAMessage(String number) throws Exception {
        // given
        var playoff = playoffService.createPlayoff(season.getId(), "Test Seed Range", 2);
        var matchup = playoff.getRounds().getFirst().getMatchups().getFirst();
        var team = season.getTeams().getFirst().getId().toString();

        // when
        var rejected = mockMvc.perform(post("/admin/playoffs/" + playoff.getId() + "/seed")
                        .param("seeds[0].matchupId", matchup.getId().toString()).param("seeds[0].slot", "1")
                        .param("seeds[0].teamId", team).param("seeds[0].seedNumber", number))
                .andExpect(redirectedUrl("/admin/playoffs/" + playoff.getId() + "/seed")).andReturn();

        // then
        var page = org.jsoup.Jsoup.parse(mockMvc.perform(get("/admin/playoffs/" + playoff.getId() + "/seed")
                .flashAttrs(rejected.getFlashMap())).andReturn().getResponse().getContentAsString());
        assertTrue(page.text().contains("Seed number " + number + " is not between 1 and 199"), "the page names the number");
        assertEquals(java.util.List.of(team), page.select(".seed-team-slot option[selected]").eachAttr("value"), "submitted team");
        assertEquals("199", page.select(".seed-input").first().attr("max"));
    }

    @Test
    void givenFormWithAnotherTeam_whenAResultFreezesTheSeeding_thenTheReturnedFormHoldsTheStoredTeams() throws Exception {
        // given
        var matchup = decidedMatchup("Frozen Return Test");
        var playoffId = matchup.getRound().getPlayoff().getId();
        var stored = java.util.List.of(matchup.getTeam1().getId().toString(), matchup.getTeam2().getId().toString());
        var other = season.getTeams().stream().map(team -> team.getId().toString()).filter(id -> !stored.contains(id)).findFirst().orElseThrow();

        // when
        var rejected = mockMvc.perform(post("/admin/playoffs/" + playoffId + "/seed")
                        .param("seeds[0].matchupId", matchup.getId().toString()).param("seeds[0].slot", "1")
                        .param("seeds[0].teamId", other).param("seeds[0].seedNumber", "7")
                        .param("seeds[1].matchupId", matchup.getId().toString()).param("seeds[1].slot", "2")
                        .param("seeds[1].teamId", stored.get(1)).param("seeds[1].seedNumber", "8")).andReturn();

        // then
        var page = org.jsoup.Jsoup.parse(mockMvc.perform(get("/admin/playoffs/" + playoffId + "/seed")
                .flashAttrs(rejected.getFlashMap())).andReturn().getResponse().getContentAsString());
        assertEquals(stored, page.select("input[name$=.teamId]").eachAttr("value").stream().filter(value -> !value.isEmpty()).toList(), "stored teams");
        assertEquals("8", page.select("#seed-number-1").attr("value"), "number entered for the team that stays");
        assertEquals("", page.select("#seed-number-0").attr("value"), "number entered for the other team");
    }

    @Test
    void givenStoredOverlayOfARace_whenSeedingSaved_thenPageAndMessageNameTheMatch() throws Exception {
        // given
        var playoff = playoffService.createPlayoff(season.getId(), "Test Stored Graphics", 2);
        var matchup = playoff.getRounds().getFirst().getMatchups().getFirst();
        playoffSeedingService.seedTeam(matchup.getId(), season.getTeams().get(0).getId(), 1);
        playoffSeedingService.seedTeam(matchup.getId(), season.getTeams().get(1).getId(), 2);
        var race = playoffService.addRaceToMatchup(matchup.getId(), null, null, null);
        entityManager.flush();
        entityManager.clear();
        var overlay = fileStorage.resolve("/uploads/races/" + race.getId() + "/overlay.png");
        java.nio.file.Files.createDirectories(overlay.getParent());
        try {
            java.nio.file.Files.write(overlay, new byte[] {1});

            // when / then
            mockMvc.perform(get("/admin/playoffs/" + playoff.getId() + "/seed")).andExpect(content().string(containsString("<li>Final (overlay)</li>")));
            mockMvc.perform(post("/admin/playoffs/" + playoff.getId() + "/seed")
                            .param("seeds[0].matchupId", matchup.getId().toString()).param("seeds[0].slot", "1")
                            .param("seeds[0].teamId", season.getTeams().get(0).getId().toString()).param("seeds[0].seedNumber", "2"))
                    .andExpect(flash().attribute("successMessage", "Seeding saved. These graphics keep the seeds they were generated with, "
                            + "so generate them again if a number changed: Final (overlay)"));
        } finally {
            java.nio.file.Files.deleteIfExists(overlay);
            java.nio.file.Files.deleteIfExists(overlay.getParent());
        }
    }

    @Test
    void givenATrackTheNewHomeAlreadyUsed_whenSeedingSaved_thenTheFormReturnsWithTheRejection() throws Exception {
        // given
        var playoff = playoffService.createPlayoff(season.getId(), "Test Track Seeding", 2);
        var matchup = playoff.getRounds().getFirst().getMatchups().getFirst();
        var home = season.getTeams().get(0);
        var other = season.getTeams().get(1);
        playoffSeedingService.seedTeam(matchup.getId(), other.getId(), 1);
        playoffSeedingService.seedTeam(matchup.getId(), season.getTeams().get(2).getId(), 2);
        var track = trackRepository.save(new Track("Test Seeding Track"));
        season.getTracks().add(track);
        var matchday = testHelper.createMatchdayInRegularPhase(season, "Test Seeding MD", 1);
        testHelper.createRace(matchday, testHelper.createMatch(matchday, home, other)).setTrack(track);
        playoffService.addRaceToMatchup(matchup.getId(), null, null, null).setTrack(track);

        // when
        var rejected = mockMvc.perform(post("/admin/playoffs/" + playoff.getId() + "/seed")
                        .param("seeds[0].matchupId", matchup.getId().toString()).param("seeds[0].slot", "1")
                        .param("seeds[0].teamId", home.getId().toString())
                        .param("seeds[1].matchupId", matchup.getId().toString()).param("seeds[1].slot", "2")
                        .param("seeds[1].teamId", other.getId().toString()))
                // then
                .andExpect(redirectedUrl("/admin/playoffs/" + playoff.getId() + "/seed"))
                .andExpect(flash().attribute("errorMessage", containsString("has already used Test Seeding Track")))
                .andReturn();
        assertTrue(rejected.getFlashMap().containsKey("seedForm"), "the submitted teams return");
    }

    @Test
    void whenGetPlayoffs_thenReturnsPlayoffBracketView() throws Exception {
        // when
        mockMvc.perform(get("/admin/playoffs"))
                // then
                .andExpect(status().isOk())
                .andExpect(view().name("admin/playoff-bracket"))
                .andExpect(model().attributeExists("seasons"));
    }

    @Test
    void givenSeasonId_whenGetPlayoffsForSeason_thenReturnsSelectedSeason() throws Exception {
        // when
        mockMvc.perform(get("/admin/playoffs").param("seasonId", season.getId().toString()))
                // then
                .andExpect(status().isOk())
                .andExpect(model().attribute("selectedSeasonId", season.getId()));
    }

    @Test
    void givenSeasonId_whenGetNewPlayoffForm_thenReturnsPlayoffForm() throws Exception {
        // when
        mockMvc.perform(get("/admin/playoffs/new").param("seasonId", season.getId().toString()))
                // then
                .andExpect(status().isOk())
                .andExpect(view().name("admin/playoff-form"))
                .andExpect(model().attributeExists("playoffForm", "seasons"));
    }

    @Test
    void givenValidPlayoffForm_whenSavePlayoff_thenRedirectsAndPersists() throws Exception {
        // when
        mockMvc.perform(post("/admin/playoffs/save")
                        .param("seasonId", season.getId().toString())
                        .param("name", "Test Playoffs")
                        .param("numberOfTeams", "4"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("successMessage"));

        // then
        var playoff = playoffRepository.findBySeasonId(season.getId());
        assertTrue(playoff.isPresent());
        assertEquals("Test Playoffs", playoff.get().getName());
    }

    @Test
    void givenExistingPlayoff_whenGetSeedingPage_thenReturnsSeedView() throws Exception {
        // given
        var playoff = playoffService.createPlayoff(season.getId(), "Seed Test", 4);

        // when
        mockMvc.perform(get("/admin/playoffs/" + playoff.getId() + "/seed"))
                // then
                .andExpect(status().isOk())
                .andExpect(view().name("admin/playoff-seed"))
                .andExpect(model().attributeExists("playoff", "bracket", "firstRound", "teams"));
    }

    @Test
    void givenSeasonWithPlayoff_whenGetPlayoffsForSeason_thenReturnsBracketInModel() throws Exception {
        // given
        playoffService.createPlayoff(season.getId(), "Bracket Test", 4);

        // when
        mockMvc.perform(get("/admin/playoffs").param("seasonId", season.getId().toString()))
                // then
                .andExpect(status().isOk())
                .andExpect(model().attributeExists("playoff", "bracket"));
    }

    @Test
    void givenExistingPlayoff_whenGetMatchupDetail_thenReturnsMatchupView() throws Exception {
        // given
        var playoff = playoffService.createPlayoff(season.getId(), "Matchup Test", 4);
        var matchupId = playoff.getRounds().get(0).getMatchups().get(0).getId();

        // when
        mockMvc.perform(get("/admin/playoffs/matchup/" + matchupId))
                // then
                .andExpect(status().isOk())
                .andExpect(view().name("admin/playoff-matchup"))
                .andExpect(model().attributeExists("matchup", "legs", "playoff"));
    }

    @Test
    void givenExistingPlayoff_whenSaveDuplicatePlayoff_thenRedirectsWithError() throws Exception {
        // given
        playoffService.createPlayoff(season.getId(), "First", 4);

        // when
        mockMvc.perform(post("/admin/playoffs/save")
                        .param("seasonId", season.getId().toString())
                        .param("name", "Second")
                        .param("numberOfTeams", "4"))
                // then
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("errorMessage"));
    }

    @Test
    void givenPlayoffRound_whenSetRoundLegs_thenRedirectsWithSuccess() throws Exception {
        // given
        var playoff = playoffService.createPlayoff(season.getId(), "Legs Test", 4);
        var roundId = playoff.getRounds().get(0).getId();

        // when
        mockMvc.perform(post("/admin/playoffs/round/" + roundId + "/set-legs")
                        .param("bestOfLegs", "3"))
                // then
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("successMessage"));
    }

    @Test
    void givenPlayoffMatchup_whenSaveSeedingForm_thenRedirectsWithSuccess() throws Exception {
        // given
        var playoff = playoffService.createPlayoff(season.getId(), "Seed Save Test", 4);
        var matchup = playoff.getRounds().get(0).getMatchups().get(0);
        var team = teamRepository.findAll().stream().findFirst().orElseThrow();

        // when
        mockMvc.perform(post("/admin/playoffs/" + playoff.getId() + "/seed")
                        .param("playoffId", playoff.getId().toString())
                        .param("seeds[0].matchupId", matchup.getId().toString())
                        .param("seeds[0].teamId", team.getId().toString())
                        .param("seeds[0].slot", "1"))
                // then
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("successMessage"));
    }


    @Test
    void givenMatchupWithBothTeamsSeeded_whenAddRaceToMatchup_thenRedirectsWithSuccess() throws Exception {
        // given
        var playoff = playoffService.createPlayoff(season.getId(), "AddRace Test", 4);
        var matchup = playoff.getRounds().get(0).getMatchups().get(0);

        // Seed both teams so matchup is ready
        var teams = season.getTeams();
        playoffSeedingService.seedTeam(matchup.getId(), teams.get(0).getId(), 1);
        playoffSeedingService.seedTeam(matchup.getId(), teams.get(1).getId(), 2);

        // when
        mockMvc.perform(post("/admin/playoffs/matchup/" + matchup.getId() + "/add-race"))
                // then
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/playoffs/matchup/" + matchup.getId()))
                .andExpect(flash().attribute("successMessage", "Race added"));
    }

    @Test
    void givenMatchupWithoutTeams_whenAddRaceToMatchup_thenRedirectsWithError() throws Exception {
        // given
        var playoff = playoffService.createPlayoff(season.getId(), "NoTeams Test", 4);
        var matchup = playoff.getRounds().get(0).getMatchups().get(0);

        // when
        mockMvc.perform(post("/admin/playoffs/matchup/" + matchup.getId() + "/add-race"))
                // then
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/playoffs/matchup/" + matchup.getId()))
                .andExpect(flash().attribute("errorMessage", "Both teams must be set"));
    }


    @Test
    void givenDecidedMatchup_whenReopenedWithAndWithoutReason_thenFlashesTheOutcome() throws Exception {
        // given
        var matchup = decidedMatchup("Reopen Test");

        // when / then
        mockMvc.perform(post("/admin/playoffs/matchup/" + matchup.getId() + "/reopen"))
                .andExpect(redirectedUrl("/admin/playoffs/matchup/" + matchup.getId()))
                .andExpect(flash().attribute("errorMessage", "Error: Reopening a matchup needs a reason"));
        mockMvc.perform(post("/admin/playoffs/matchup/" + matchup.getId() + "/reopen").param("reason", "Wrong result"))
                .andExpect(redirectedUrl("/admin/playoffs/matchup/" + matchup.getId()))
                .andExpect(flash().attribute("successMessage", "Matchup reopened for a new decision"));
    }

    @Test
    void givenDecidedMatchup_whenSeedingPageShown_thenOnlyTheNumbersCanBeSaved() throws Exception {
        // given
        var playoffId = decidedMatchup("Frozen Page Test").getRound().getPlayoff().getId();

        // when / then
        mockMvc.perform(get("/admin/playoffs/" + playoffId + "/seed"))
                .andExpect(model().attribute("seedingFrozen", true))
                .andExpect(content().string(containsString("data-testid=\"seeding-frozen\"")))
                .andExpect(content().string(containsString("Save Seed Numbers")))
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString("<select id=\"seed-team"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString("Auto-Seed by Number"))));
    }

    @Test
    void givenOpenPlayoff_whenSeedingPageShown_thenSaveAndAutoSeedAreOffered() throws Exception {
        // given
        var playoff = playoffService.createPlayoff(season.getId(), "Open Seed Page Test", 4);

        // when / then
        mockMvc.perform(get("/admin/playoffs/" + playoff.getId() + "/seed"))
                .andExpect(model().attribute("seedingFrozen", false))
                .andExpect(content().string(containsString("for=\"seed-team-0\"")))
                .andExpect(content().string(containsString("for=\"seed-number-0\"")))
                .andExpect(content().string(containsString("Save Seeding")))
                .andExpect(content().string(containsString("Auto-Seed by Number")));
    }

    @Test
    void givenBlankPlayoffName_whenSave_thenFieldErrorAndEnteredScheduleRemainVisible() throws Exception {
        // when / then
        mockMvc.perform(post("/admin/playoffs/save")
                        .param("seasonId", season.getId().toString())
                        .param("name", "")
                        .param("numberOfTeams", "4")
                        .param("startDate", "2028-01-01")
                        .param("endDate", "2028-06-30"))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrors("playoffForm", "name"))
                .andExpect(content().string(containsString("id=\"name-error\"")))
                .andExpect(content().string(containsString("value=\"2028-01-01\"")))
                .andExpect(content().string(containsString("value=\"2028-06-30\"")));
    }

    @Test
    void givenDecidedMatchup_whenSeedingSaved_thenErrorFlashOnTheSeedingPage() throws Exception {
        // given
        var matchup = decidedMatchup("Frozen Seed Test");
        var playoffId = matchup.getRound().getPlayoff().getId();

        // when / then
        mockMvc.perform(post("/admin/playoffs/" + playoffId + "/seed")
                        .param("seeds[0].matchupId", matchup.getId().toString())
                        .param("seeds[0].teamId", season.getTeams().get(2).getId().toString())
                        .param("seeds[0].slot", "1"))
                .andExpect(redirectedUrl("/admin/playoffs/" + playoffId + "/seed"))
                .andExpect(flash().attribute("errorMessage", "Seeding is frozen once a playoff matchup has results or a winner"));
    }

    @Test
    void givenMatchupWithOneSeededTeam_whenPageShownAndByeDeclared_thenTheCardLeadsToTheBye() throws Exception {
        // given
        var playoff = playoffService.createPlayoff(season.getId(), "Bye Test", 4);
        var matchup = playoff.getRounds().get(0).getMatchups().get(0);
        playoffSeedingService.seedTeam(matchup.getId(), season.getTeams().get(0).getId(), 1);

        // when / then
        mockMvc.perform(get("/admin/playoffs/matchup/" + matchup.getId()))
                .andExpect(model().attribute("byeAllowed", true))
                .andExpect(model().attribute("walkoverAllowed", false))
                .andExpect(content().string(containsString("Advance on a bye")));
        mockMvc.perform(post("/admin/playoffs/matchup/" + matchup.getId() + "/bye"))
                .andExpect(redirectedUrl("/admin/playoffs/matchup/" + matchup.getId()))
                .andExpect(flash().attribute("successMessage", "Matchup decided as a bye"));
        var bracket = org.jsoup.Jsoup.parse(mockMvc.perform(get("/admin/playoffs/" + playoff.getId())).andReturn().getResponse().getContentAsString());
        assertThat(bracket.selectFirst(".bracket-matchup").select(".bracket-team").eachText())
                .as("a bye shows no score and does not wait for an opponent")
                .containsExactly(season.getTeams().get(0).getShortName(), "Bye");
        assertThat(bracket.select(".bracket-team-score")).as("no score before a result").isEmpty();
        mockMvc.perform(post("/admin/playoffs/matchup/" + matchup.getId() + "/bye"))
                .andExpect(flash().attribute("errorMessage", "Error: The matchup is already decided. Reopen it first"));
    }

    @Test
    void givenMatchupWithBothTeams_whenWalkoverDeclared_thenANonParticipantIsRejectedAndAParticipantForfeits()
            throws Exception {
        // given
        var playoff = playoffService.createPlayoff(season.getId(), "Walkover Test", 4);
        var matchup = playoff.getRounds().get(0).getMatchups().get(0);
        var teams = season.getTeams();
        playoffSeedingService.seedTeam(matchup.getId(), teams.get(0).getId(), 1);
        playoffSeedingService.seedTeam(matchup.getId(), teams.get(1).getId(), 2);

        // when / then
        mockMvc.perform(get("/admin/playoffs/matchup/" + matchup.getId()))
                .andExpect(model().attribute("walkoverAllowed", true))
                .andExpect(model().attribute("byeAllowed", false));
        mockMvc.perform(post("/admin/playoffs/matchup/" + matchup.getId() + "/walkover")
                        .param("forfeitingTeamId", teams.get(2).getId().toString()))
                .andExpect(flash().attribute("errorMessage",
                        "Error: The forfeiting team must be one of the matchup participants"));
        mockMvc.perform(post("/admin/playoffs/matchup/" + matchup.getId() + "/walkover")
                        .param("forfeitingTeamId", teams.get(1).getId().toString()).param("reason", "No show"))
                .andExpect(redirectedUrl("/admin/playoffs/matchup/" + matchup.getId()))
                .andExpect(flash().attribute("successMessage", "Matchup decided by walkover"));
    }

    @Test
    void givenPlacementMatchWithBothTeams_whenMarkedAsNotPlayed_thenThePagesShowItAndOnlyReopeningIsLeft() throws Exception {
        // given
        var playoff = playoffService.createPlayoff(season.getId(), "Not Played Test", 4, org.ctc.domain.model.PlacementMatches.ALL,
                null, null, null, false);
        var matchup = playoff.getRounds().stream().filter(round -> round.getBestPlace() == 3).findFirst().orElseThrow().getMatchups().getFirst();
        matchup.setTeam1(season.getTeams().get(0));
        matchup.setTeam2(season.getTeams().get(1));
        String page = "/admin/playoffs/matchup/" + matchup.getId();
        mockMvc.perform(get(page)).andExpect(content().string(org.hamcrest.Matchers.containsString("Mark as not played")));

        // when
        mockMvc.perform(post(page + "/not-played").param("reason", "No date found"))
                .andExpect(redirectedUrl(page)).andExpect(flash().attributeExists("successMessage"));

        // then
        mockMvc.perform(get(page)).andExpect(model().attribute("matchupStatus", "Not played"))
                .andExpect(model().attribute("notPlayedAllowed", false)).andExpect(model().attribute("walkoverAllowed", false))
                .andExpect(content().string(org.hamcrest.Matchers.allOf(org.hamcrest.Matchers.containsString("Reason: No date found"),
                        org.hamcrest.Matchers.containsString("Reopen Matchup"), org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Add New Race")))));
        mockMvc.perform(get("/admin/playoffs/" + playoff.getId())).andExpect(content().string(org.hamcrest.Matchers.containsString("Not played")));
        mockMvc.perform(post(page + "/not-played")).andExpect(flash().attributeExists("errorMessage"));
    }

    @Test
    void givenUnplayedBracket_whenItsSizeIsChanged_thenThePageOffersItUntilAMatchIsDecided() throws Exception {
        // given
        var playoff = playoffService.createPlayoff(season.getId(), "Resize Test", 4);
        String page = "/admin/playoffs?seasonId=" + season.getId();
        mockMvc.perform(get(page)).andExpect(content().string(org.hamcrest.Matchers.containsString("Edit bracket")));

        // when
        mockMvc.perform(post("/admin/playoffs/" + playoff.getId() + "/size").param("numberOfTeams", "2").param("placementMatches", "NONE"))
                .andExpect(redirectedUrl(page)).andExpect(flash().attribute("successMessage", "Bracket changed"));

        // then
        var matchup = playoff.getRounds().getFirst().getMatchups().getFirst();
        assertThat(playoff.getRounds()).hasSize(1);
        mockMvc.perform(post("/admin/playoffs/" + playoff.getId() + "/size").param("numberOfTeams", "6").param("placementMatches", "NONE"))
                .andExpect(flash().attribute("errorMessage", "Number of teams must be 2, 4 or 8, got: 6"));
        matchup.setTeam1(season.getTeams().get(0));
        matchup.setTeam2(season.getTeams().get(1));
        playoffService.setWinnerManually(matchup.getId(), season.getTeams().get(0).getId(), "League record");
        mockMvc.perform(get(page)).andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Edit bracket"))));
    }

    private PlayoffMatchup decidedMatchup(String name) {
        var playoff = playoffService.createPlayoff(season.getId(), name, 4);
        var matchup = playoff.getRounds().get(0).getMatchups().get(0);
        var teams = season.getTeams();
        playoffSeedingService.seedTeam(matchup.getId(), teams.get(0).getId(), 1);
        playoffSeedingService.seedTeam(matchup.getId(), teams.get(1).getId(), 2);
        playoffService.addRaceToMatchup(matchup.getId(), null, null, null);
        playoffService.setWinnerManually(matchup.getId(), teams.get(0).getId(), "Opponent withdrew");
        return matchup;
    }

    @Test
    void givenMatchupWithSeededTeams_whenDetermineWinner_thenRedirects() throws Exception {
        // given
        var playoff = playoffService.createPlayoff(season.getId(), "Winner Test", 4);
        var matchup = playoff.getRounds().get(0).getMatchups().get(0);
        var teams = season.getTeams();
        playoffSeedingService.seedTeam(matchup.getId(), teams.get(0).getId(), 1);
        playoffSeedingService.seedTeam(matchup.getId(), teams.get(1).getId(), 2);

        // Add a race leg and give it a score so winner can be determined
        mockMvc.perform(post("/admin/playoffs/matchup/" + matchup.getId() + "/add-race"))
                .andExpect(status().is3xxRedirection());

        // when
        mockMvc.perform(post("/admin/playoffs/matchup/" + matchup.getId() + "/determine-winner"))
                // then
                .andExpect(status().is3xxRedirection());
        // Either success or error flash attribute should be present
    }


    @Test
    void givenUnknownRoundId_whenDownloadRoundOverview_thenReturns500() throws Exception {
        // when / then
        mockMvc.perform(post("/admin/playoffs/round/" + UUID.randomUUID() + "/download-overview"))
                .andExpect(status().isInternalServerError());
    }

    @Test
    void givenUnknownRoundId_whenDownloadRoundSchedule_thenReturns500() throws Exception {
        // when / then
        mockMvc.perform(post("/admin/playoffs/round/" + UUID.randomUUID() + "/download-schedule"))
                .andExpect(status().isInternalServerError());
    }

    @Test
    void givenUnknownRoundId_whenDownloadRoundResults_thenReturns500() throws Exception {
        // when / then
        mockMvc.perform(post("/admin/playoffs/round/" + UUID.randomUUID() + "/download-results"))
                .andExpect(status().isInternalServerError());
    }


    @Test
    void givenBlankName_whenSavePlayoff_thenReturnsFormViewWithErrors() throws Exception {
        // given — name is blank, seasonId is valid
        // when
        mockMvc.perform(post("/admin/playoffs/save")
                        .param("seasonId", season.getId().toString())
                        .param("name", "")
                        .param("numberOfTeams", "4"))
                // then
                .andExpect(status().isOk())
                .andExpect(view().name("admin/playoff-form"))
                .andExpect(model().attributeHasFieldErrors("playoffForm", "name"))
                .andExpect(model().attributeExists("seasons"));
    }

    @Test
    void givenMissingSeasonId_whenSavePlayoff_thenReturnsFormViewWithErrors() throws Exception {
        // given — seasonId is absent (null), name is valid
        // when
        mockMvc.perform(post("/admin/playoffs/save")
                        .param("name", "Valid Name")
                        .param("numberOfTeams", "4"))
                // then
                .andExpect(status().isOk())
                .andExpect(view().name("admin/playoff-form"))
                .andExpect(model().attributeHasFieldErrors("playoffForm", "seasonId"))
                .andExpect(model().attributeExists("seasons"));
    }


    @Test
    void givenPlayoff_whenGetBracket_thenAddSeasonButtonNotPresent() throws Exception {
        // given
        var playoff = playoffService.createPlayoff(season.getId(), "T-Phase60-NoAddSeason-Playoff", 4);

        // when
        var html = mockMvc.perform(get("/admin/playoffs/" + playoff.getId()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // then: D-43 removes Add/Remove Season UI from bracket page; backend endpoints stay functional
        org.assertj.core.api.Assertions.assertThat(html)
                .doesNotContain("/admin/playoffs/" + playoff.getId() + "/add-season");
        org.assertj.core.api.Assertions.assertThat(html)
                .doesNotContain("/admin/playoffs/" + playoff.getId() + "/remove-season");
    }

    // legacy endpoints removed (Tracked Behavior Change).
    // These tests guard against accidental re-introduction of the routes.

    @Test
    void givenLegacyAddSeasonEndpoint_whenPostRequest_thenReturns410GoneWithRetirementCopy() throws Exception {
        mockMvc.perform(post("/admin/playoffs/" + UUID.randomUUID() + "/add-season")
                        .param("seasonId", UUID.randomUUID().toString()))
                .andExpect(status().isGone())
                .andExpect(view().name("admin/error"))
                .andExpect(content().string(containsString("retired in v1.9")))
                .andExpect(content().string(containsString("Phase tabs")));
    }

    @Test
    void givenLegacyRemoveSeasonEndpoint_whenPostRequest_thenReturns410GoneWithRetirementCopy() throws Exception {
        mockMvc.perform(post("/admin/playoffs/" + UUID.randomUUID() + "/remove-season")
                        .param("seasonId", UUID.randomUUID().toString()))
                .andExpect(status().isGone())
                .andExpect(view().name("admin/error"))
                .andExpect(content().string(containsString("retired in v1.9")))
                .andExpect(content().string(containsString("Phase tabs")));
    }

    @Test
    void givenBracketWithoutPlacementMatches_whenAddedTwice_thenAddedOnceAndTheSecondIsRejected() throws Exception {
        // given
        var season = testHelper.createSeason("Test Placement Add");
        var playoff = testHelper.createPlayoffInPhase(season, "Test Placement Add", 4);
        var url = "/admin/playoffs/" + playoff.getId() + "/placement-matches";

        // when / then
        mockMvc.perform(post(url).param("placementMatches", "ALL"))
                .andExpect(redirectedUrl("/admin/playoffs?seasonId=" + season.getId()))
                .andExpect(flash().attribute("successMessage", "Placement matches added"));
        mockMvc.perform(post(url).param("placementMatches", "ALL"))
                .andExpect(flash().attribute("errorMessage", "The bracket already has these placement matches"));
    }

    @Test
    void givenAScheduledPlacementMatch_whenItsSemifinalIsReopened_thenItsPageStillOpensWithoutAWinnerChoice() throws Exception {
        // given
        var fixture = testHelper.createFullSeasonFixture("Test Reopened Feeder");
        var playoff = playoffService.createPlayoff(fixture.season().getId(), "Test Reopened Feeder", 4,
                org.ctc.domain.model.PlacementMatches.ALL, null, null, null, false);
        var semifinals = playoff.getRounds().getFirst().getMatchups();
        semifinals.get(0).setTeam1(fixture.homeTeam());
        semifinals.get(0).setTeam2(fixture.awayTeam());
        var third = testHelper.createTeam("Test Reopened Third", "T-ROT");
        var fourth = testHelper.createTeam("Test Reopened Fourth", "T-ROF");
        semifinals.get(1).setTeam1(third);
        semifinals.get(1).setTeam2(fourth);
        matchupRepository.saveAllAndFlush(semifinals);
        playoffService.setWinnerManually(semifinals.get(0).getId(), fixture.homeTeam().getId(), "League record");
        playoffService.setWinnerManually(semifinals.get(1).getId(), third.getId(), "League record");
        var placeMatch = playoff.getRounds().get(2).getMatchups().getFirst().getId();
        playoffService.addRaceToMatchup(placeMatch, null, null, null);

        playoffService.updateBroadcast(placeMatch, "https://example.test/place", null);

        // when
        mockMvc.perform(post("/admin/playoffs/matchup/" + semifinals.get(0).getId() + "/reopen").param("reason", "Wrong winner"))
                .andExpect(flash().attribute("successMessage", "Matchup reopened for a new decision. Stream link and streamer of the former teams removed: "
                        + playoff.getRounds().get(2).getLabel() + " " + fixture.awayTeam().getShortName() + " vs T-ROF"));

        // then
        assertNull(stored(playoff.getRounds().get(2).getMatchups().getFirst()).getStreamLink());
        var page = org.jsoup.Jsoup.parse(mockMvc.perform(get("/admin/playoffs/matchup/" + placeMatch))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        org.assertj.core.api.Assertions.assertThat(page.select("button[name=winnerTeamId]")).isEmpty();
    }
}
