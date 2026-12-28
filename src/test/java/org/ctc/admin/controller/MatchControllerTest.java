package org.ctc.admin.controller;

import org.ctc.TestHelper;
import org.ctc.TestHelper.SeasonFixture;
import org.ctc.domain.model.Match;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.RaceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
class MatchControllerTest {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private TestHelper testHelper;

	@Autowired
	private MatchRepository matchRepository;

	@Autowired
	private RaceRepository raceRepository;

	@Autowired
	private jakarta.persistence.EntityManager entityManager;

	private SeasonFixture fixture;

	@BeforeEach
	void setUp() {
		fixture = testHelper.createFullSeasonFixture("Test_Match");
	}

	@Test
	void givenOverlongStreamer_whenSaveEdit_thenFieldErrorAndEnteredTeaserRemainVisible() throws Exception {
		// when / then
		mockMvc.perform(post("/admin/matches/" + fixture.match().getId() + "/save-edit")
				.param("id", fixture.match().getId().toString())
				.param("discordTeaser", "Test preview retained after validation")
				.param("streamer", "x".repeat(101)))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/match-form-edit"))
				.andExpect(model().attributeHasFieldErrors("matchForm", "streamer"))
				.andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"streamer-error\"")))
				.andExpect(content().string(org.hamcrest.Matchers.containsString("Test preview retained after validation")));
	}

	@Test
	void givenAMatch_whenHomeAndAwayAreSwappedOnItsPage_thenThePageShowsTheNewHomeTeam() throws Exception {
		// given
		var id = fixture.match().getId();
		mockMvc.perform(get("/admin/matches/" + id)).andExpect(status().isOk())
				.andExpect(content().string(org.hamcrest.Matchers.containsString("/admin/matches/" + id + "/swap-home")))
				.andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"expectedHome\" value=\"" + fixture.homeTeam().getId())))
				.andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("keep-home"))))
				.andExpect(content().string(org.hamcrest.Matchers.containsString(fixture.homeTeam().getShortName() + " is at home.")));

		// when
		mockMvc.perform(post("/admin/matches/" + id + "/swap-home").param("expectedHome", fixture.homeTeam().getId().toString())).andExpect(redirectedUrl("/admin/matches/" + id))
				.andExpect(flash().attribute("successMessage", org.hamcrest.Matchers.startsWith(fixture.awayTeam().getShortName() + " is at home now.")));

		// then
		mockMvc.perform(get("/admin/matches/" + id))
				.andExpect(content().string(org.hamcrest.Matchers.containsString(fixture.awayTeam().getShortName() + " is at home.")));
	}

	@Test
	void givenOpenPicks_whenHomeAndAwayAreSwapped_thenTheReasonIsShown() throws Exception {
		// given
		fixture.matchday().setPicksOpen(true);
		entityManager.flush();

		// when / then
		mockMvc.perform(post("/admin/matches/" + fixture.match().getId() + "/swap-home").param("expectedHome", fixture.homeTeam().getId().toString()))
				.andExpect(redirectedUrl("/admin/matches/" + fixture.match().getId()))
				.andExpect(flash().attribute("errorMessage", org.hamcrest.Matchers.startsWith("Picks are open")));
	}

	@Test
	void givenMatchday_whenGetNewMatchForm_thenReturnsMatchForm() throws Exception {
		// given
		// fixture provides matchday

		// when
		mockMvc.perform(get("/admin/matches/new")
						.param("matchdayId", fixture.matchday().getId().toString()))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/match-form"))
				.andExpect(model().attributeExists("matchday", "teams"));
	}

	@Test
	void givenTwoTeams_whenSaveMatch_thenRedirectsAndCreatesMatchWithRace() throws Exception {
		// given
		var newHome = testHelper.createTeam("Test_Match Save Home", "Test_MSH");
		var newAway = testHelper.createTeam("Test_Match Save Away", "Test_MSA");
		fixture.season().addTeam(newHome);
		fixture.season().addTeam(newAway);

		// when
		mockMvc.perform(post("/admin/matches/save")
						.param("matchdayId", fixture.matchday().getId().toString())
						.param("homeTeamId", newHome.getId().toString())
						.param("awayTeamId", newAway.getId().toString()))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/matchdays/" + fixture.matchday().getId()))
				.andExpect(flash().attributeExists("successMessage"));

		// then
		var matches = matchRepository.findByMatchdayId(fixture.matchday().getId());
		var created = matches.stream()
				.filter(m -> m.getHomeTeam().getId().equals(newHome.getId()))
				.findFirst();
		assertTrue(created.isPresent());

		// Auto-created race should exist
		var races = raceRepository.findAll().stream()
				.filter(r -> r.getMatch() != null && r.getMatch().getId().equals(created.get().getId()))
				.toList();
		assertEquals(1, races.size());
	}

	@Test
	void givenMatchSavedWithoutAwayTeam_whenOpeningItsPages_thenTheOpenPairingIsShown() throws Exception {
		// given
		var home = testHelper.createTeam("Test_Match Lone Home", "Test_MLH");
		fixture.season().addTeam(home);
		mockMvc.perform(post("/admin/matches/save")
						.param("matchdayId", fixture.matchday().getId().toString())
						.param("homeTeamId", home.getId().toString()))
				.andExpect(redirectedUrl("/admin/matchdays/" + fixture.matchday().getId()));
		entityManager.flush();
		entityManager.clear();
		var match = matchRepository.findByMatchdayId(fixture.matchday().getId()).stream()
				.filter(m -> m.getHomeTeam().getId().equals(home.getId())).findFirst().orElseThrow();

		// when
		var matchdayPage = page("/admin/matchdays/" + fixture.matchday().getId());
		var swissPage = page("/admin/seasons/" + fixture.season().getId() + "/swiss");
		var matchPage = page("/admin/matches/" + match.getId());
		page("/admin/matches/" + match.getId() + "/edit");

		// then
		assertEquals("TBD", matchdayPage.select(".match-row[data-teams~=Test_MLH] .match-team-name").last().text(),
				"the matchday page names the missing opponent");
		var pairing = swissPage.select(".swiss-matchup:contains(Test_MLH)");
		assertTrue(pairing.text().contains("TBD"), "the Swiss page names the missing opponent");
		assertTrue(pairing.select(".quick-score-form").isEmpty(), "a pairing without an opponent takes no score");
		assertEquals("Test_MLH vs TBD", matchPage.select("h1").text(), "the match page does not call it a bye");
		var race = match.getRaces().getFirst();
		for (String path : new String[]{"", "/results", "/lineup"}) {
			var heading = page("/admin/races/" + race.getId() + path).select("h1").text();
			assertTrue(heading.endsWith("Test_MLH vs TBD"), "the race page " + path + " does not call it a bye: " + heading);
		}
		assertTrue(page("/admin/races/" + race.getId()).title().contains("Test_MLH vs TBD"), "nor does its page title");
		assertTrue(org.ctc.discord.service.DiscordPostListService.matchLabels(java.util.List.of(match)).get(match.getId())
				.endsWith("Test_MLH vs. TBD"), "nor does the Discord post list");
	}

	@Test
	void givenMatchWithoutOpponent_whenPostingAScore_thenRedirectsWithReason() throws Exception {
		// given
		var match = testHelper.createMatch(fixture.matchday(), fixture.homeTeam(), null);
		var race = testHelper.createRace(fixture.matchday(), match);

		// when / then
		mockMvc.perform(post("/admin/races/" + race.getId() + "/results"))
				.andExpect(redirectedUrl("/admin/races/" + race.getId() + "/results"))
				.andExpect(flash().attribute("errorMessage", "Set both teams before entering a score"));
		mockMvc.perform(post("/admin/races/" + race.getId() + "/quick-score").param("expectedHome", fixture.homeTeam().getId().toString()).param("homeScore", "10").param("awayScore", "5"))
				.andExpect(flash().attribute("errorMessage", "Set both teams before entering a score"));
	}

	@Test
	void givenAQuickScoreFormOpenedBeforeASwap_whenSubmitted_thenNoPointsAreWritten() throws Exception {
		// given
		entityManager.flush();
		entityManager.clear();
		var form = page("/admin/seasons/" + fixture.season().getId() + "/swiss").selectFirst(".quick-score-form");
		var shown = form.select("input[name=expectedHome]").val();
		assertThat(shown).as("the form names the labelled home team").isEqualTo(fixture.homeTeam().getId().toString());
		mockMvc.perform(post("/admin/matches/" + fixture.match().getId() + "/swap-home").param("expectedHome", shown));

		// when
		mockMvc.perform(post(form.attr("action")).param("expectedHome", shown).param("homeScore", "90").param("awayScore", "10"))
				.andExpect(flash().attribute("errorMessage", "Nothing was changed, because the sides have changed since this page was opened. "
						+ fixture.awayTeam().getShortName() + " is at home now"));

		// then
		entityManager.flush();
		entityManager.clear();
		var stored = entityManager.find(org.ctc.domain.model.Match.class, fixture.match().getId());
		assertThat(stored.getHomeScore()).isNull();
		assertThat(stored.getAwayScore()).isNull();
	}

	private org.jsoup.nodes.Document page(String path) throws Exception {
		return org.jsoup.Jsoup.parse(mockMvc.perform(get(path)).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString());
	}

	@Test
	void givenMatchWithoutOpponent_whenRefreshingTeamCards_thenRedirectsWithReason() throws Exception {
		// given
		var match = testHelper.createMatch(fixture.matchday(), fixture.homeTeam(), null);

		// when / then
		mockMvc.perform(post("/admin/matches/" + match.getId() + "/refresh-team-cards"))
				.andExpect(redirectedUrl("/admin/matches/" + match.getId()))
				.andExpect(flash().attributeExists("errorMessage"));
	}

	@Test
	void givenByeTeam_whenSaveByeMatch_thenRedirectsAndCreatesByeMatch() throws Exception {
		// given
		var byeTeam = testHelper.createTeam("Test_Match Bye Team", "Test_MBT");
		fixture.season().addTeam(byeTeam);

		// when
		mockMvc.perform(post("/admin/matches/save")
						.param("matchdayId", fixture.matchday().getId().toString())
						.param("homeTeamId", byeTeam.getId().toString())
						.param("bye", "true"))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attributeExists("successMessage"));

		// then
		var matches = matchRepository.findByMatchdayId(fixture.matchday().getId());
		var byeMatch = matches.stream()
				.filter(m -> m.getHomeTeam().getId().equals(byeTeam.getId()) && m.isBye())
				.findFirst();
		assertTrue(byeMatch.isPresent());
	}

	@Test
	void givenExistingMatch_whenDeleteMatch_thenRedirectsAndRemoves() throws Exception {
		// given
		var matchId = fixture.match().getId();
		var matchdayId = fixture.matchday().getId();

		// when
		mockMvc.perform(post("/admin/matches/" + matchId + "/delete"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/matchdays/" + matchdayId))
				.andExpect(flash().attributeExists("successMessage"));

		// then
		assertFalse(matchRepository.findById(matchId).isPresent());
	}

	@Test
	void givenExistingMatch_whenSaveDuplicateMatch_thenRedirectsWithError() throws Exception {
		// given
		// Fixture already has a match homeTeam vs awayTeam — creating the same should fail

		// when
		mockMvc.perform(post("/admin/matches/save")
						.param("matchdayId", fixture.matchday().getId().toString())
						.param("homeTeamId", fixture.homeTeam().getId().toString())
						.param("awayTeamId", fixture.awayTeam().getId().toString()))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attributeExists("errorMessage"));
	}

	@Test
	void givenMatchEditForm_whenSaveEditWithWalkoverTeam_thenWalkoverPersisted() throws Exception {
		// given
		var matchId = fixture.match().getId();
		var awayId = fixture.awayTeam().getId();

		// when
		mockMvc.perform(post("/admin/matches/" + matchId + "/save-edit")
						.param("id", matchId.toString())
						.param("walkoverTeamId", awayId.toString()))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/matches/" + matchId))
				.andExpect(flash().attributeExists("successMessage"));

		// then
		var reloaded = matchRepository.findById(matchId).orElseThrow();
		assertNotNull(reloaded.getWalkoverTeam());
		assertEquals(awayId, reloaded.getWalkoverTeam().getId());
	}

	@Test
	void givenScoredMatch_whenSaveEditWithWalkoverTeam_thenScoresCleared() throws Exception {
		// given — a match that already carries an aggregated scoreline
		var match = fixture.match();
		match.setHomeScore(70);
		match.setAwayScore(46);
		matchRepository.save(match);
		var matchId = match.getId();
		var awayId = fixture.awayTeam().getId();

		// when
		mockMvc.perform(post("/admin/matches/" + matchId + "/save-edit")
						.param("id", matchId.toString())
						.param("walkoverTeamId", awayId.toString()))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attributeExists("successMessage"));

		// then — walkover semantics: no stored scoreline next to the "w/o" marker
		var reloaded = matchRepository.findById(matchId).orElseThrow();
		assertNotNull(reloaded.getWalkoverTeam());
		assertNull(reloaded.getHomeScore());
		assertNull(reloaded.getAwayScore());
	}

	@Test
	void givenByeMatch_whenSaveEditWithWalkoverTeam_thenErrorFlash() throws Exception {
		// given — a bye match (no away team) cannot become a walkover
		var byeMatch = new Match(fixture.matchday(), fixture.homeTeam(), null);
		byeMatch.setBye(true);
		var byeId = matchRepository.save(byeMatch).getId();

		// when
		mockMvc.perform(post("/admin/matches/" + byeId + "/save-edit")
						.param("id", byeId.toString())
						.param("walkoverTeamId", fixture.homeTeam().getId().toString()))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attributeExists("errorMessage"));

		// then
		var reloaded = matchRepository.findById(byeId).orElseThrow();
		assertNull(reloaded.getWalkoverTeam());
	}

	@Test
	void givenWalkoverMatch_whenSaveEditWithNullWalkoverTeam_thenWalkoverCleared() throws Exception {
		// given — a match already marked as a walkover
		var matchId = fixture.match().getId();
		mockMvc.perform(post("/admin/matches/" + matchId + "/save-edit")
						.param("id", matchId.toString())
						.param("walkoverTeamId", fixture.awayTeam().getId().toString()))
				.andExpect(flash().attributeExists("successMessage"));
		assertNotNull(matchRepository.findById(matchId).orElseThrow().getWalkoverTeam());

		// when — clear it
		mockMvc.perform(post("/admin/matches/" + matchId + "/save-edit")
						.param("id", matchId.toString())
						.param("walkoverTeamId", ""))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attributeExists("successMessage"));

		// then
		assertNull(matchRepository.findById(matchId).orElseThrow().getWalkoverTeam());
	}

	@Test
	void givenMatchEditFormWithUnrelatedTeam_whenSaveEditWithWalkoverTeam_thenErrorFlash() throws Exception {
		// given — a third team that is neither home nor away of this match
		var matchId = fixture.match().getId();
		var unrelated = testHelper.createTeam("Test_Match Unrelated", "Test_MUR");
		fixture.season().addTeam(unrelated);

		// when
		mockMvc.perform(post("/admin/matches/" + matchId + "/save-edit")
						.param("id", matchId.toString())
						.param("walkoverTeamId", unrelated.getId().toString()))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attributeExists("errorMessage"));

		// then
		var reloaded = matchRepository.findById(matchId).orElseThrow();
		assertNull(reloaded.getWalkoverTeam());
	}

	@Test
	void givenPlayedMatch_whenDetailShown_thenTheMatchResultKitAppears() throws Exception {
		// given
		var match = fixture.match();
		match.setHomeScore(52);
		match.setAwayScore(38);

		// when / then
		mockMvc.perform(get("/admin/matches/" + match.getId()))
				.andExpect(status().isOk())
				.andExpect(content().string(org.hamcrest.Matchers.containsString("Social media: Match result")))
				.andExpect(content().string(org.hamcrest.Matchers.containsString(
						"/admin/matchdays/" + fixture.matchday().getId() + "/matches/" + match.getId() + "/download-match-results")))
				.andExpect(content().string(org.hamcrest.Matchers.containsString("Test_Match_HOM beat Test_Match_AWY 52:38 in")));
	}

	@Test
	void givenUnplayedMatch_whenDetailShown_thenNoMatchResultKit() throws Exception {
		// when / then
		mockMvc.perform(get("/admin/matches/" + fixture.match().getId()))
				.andExpect(status().isOk())
				.andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Social media: Match result"))));
	}
}
