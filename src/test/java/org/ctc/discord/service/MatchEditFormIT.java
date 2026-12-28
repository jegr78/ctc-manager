package org.ctc.discord.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import jakarta.persistence.EntityManager;
import org.ctc.TestHelper;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.MatchRepository;
import org.junit.jupiter.api.Tag;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PlacementMatches;
import org.ctc.domain.service.PlayoffService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class MatchEditFormIT {

	@Autowired
	MockMvc mockMvc;

	@Autowired
	MatchRepository matchRepository;

	@Autowired
	TestHelper helper;

	@Autowired
	PlayoffService playoffs;

	@Autowired
	EntityManager entityManager;

	private Match seedMatch(String suffix) {
		Season season = helper.createSeason("Edit Season " + suffix);
		Matchday md = helper.createMatchdayInRegularPhase(season, "MD-1-" + suffix, 0);
		Team home = helper.createTeam("Home " + suffix, "h" + suffix);
		Team away = helper.createTeam("Away " + suffix, "a" + suffix);
		return helper.createMatch(md, home, away);
	}

	@Test
	void givenValidForm_whenPostSaveEdit_thenFlashSuccessAndFieldsPersisted() throws Exception {
		// given
		Match match = seedMatch("V");

		// when
		mockMvc.perform(post("/admin/matches/" + match.getId() + "/save-edit")
						.with(csrf())
						.param("id", match.getId().toString())
						.param("discordTeaser", "**MD1**: Home vs Away — Tuesday 20:00")
						.param("streamLink", "https://twitch.tv/ctc")
						.param("lobbyHost", "PSN_Host")
						.param("raceDirector", "PSN_RD")
						.param("streamer", "PSN_Streamer"))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attribute("successMessage", "Match details updated."));

		// then
		Match reloaded = matchRepository.findById(match.getId()).orElseThrow();
		assertThat(reloaded.getDiscordTeaser()).isEqualTo("**MD1**: Home vs Away — Tuesday 20:00");
		assertThat(reloaded.getStreamLink()).isEqualTo("https://twitch.tv/ctc");
		assertThat(reloaded.getLobbyHost()).isEqualTo("PSN_Host");
		assertThat(reloaded.getRaceDirector()).isEqualTo("PSN_RD");
		assertThat(reloaded.getStreamer()).isEqualTo("PSN_Streamer");
	}

	@Test
	void givenOversizedTeaser_whenPostSaveEdit_thenRendersFormWithFieldError() throws Exception {
		// given
		Match match = seedMatch("O");
		String oversized = "x".repeat(2001);

		// when / then
		mockMvc.perform(post("/admin/matches/" + match.getId() + "/save-edit")
						.with(csrf())
						.param("id", match.getId().toString())
						.param("discordTeaser", oversized))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/match-form-edit"))
				.andExpect(model().attributeHasFieldErrors("matchForm", "discordTeaser"))
				.andExpect(content().string(containsString("id=\"discordTeaser-error\"")))
				.andExpect(content().string(containsString("aria-invalid=\"true\"")));

		// and — field unchanged in DB
		Match reloaded = matchRepository.findById(match.getId()).orElseThrow();
		assertThat(reloaded.getDiscordTeaser()).isNull();
	}

	@Test
	void givenBlankForm_whenPostSaveEdit_thenAllFieldsClearedAndPersisted() throws Exception {
		// given — match starts populated
		Match match = seedMatch("B");
		match.setDiscordTeaser("Old");
		match.setStreamLink("https://old");
		match.setLobbyHost("OldHost");
		match.setRaceDirector("OldRD");
		match.setStreamer("OldStreamer");
		matchRepository.save(match);

		// when — blank submit
		mockMvc.perform(post("/admin/matches/" + match.getId() + "/save-edit")
						.with(csrf())
						.param("id", match.getId().toString())
						.param("discordTeaser", "")
						.param("streamLink", "")
						.param("lobbyHost", "")
						.param("raceDirector", "")
						.param("streamer", ""))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attribute("successMessage", "Match details updated."));

		// then — every field cleared
		Match reloaded = matchRepository.findById(match.getId()).orElseThrow();
		assertThat(reloaded.getDiscordTeaser()).isEmpty();
		assertThat(reloaded.getStreamLink()).isNull();
		assertThat(reloaded.getLobbyHost()).isEmpty();
		assertThat(reloaded.getRaceDirector()).isEmpty();
		assertThat(reloaded.getStreamer()).isNull();
	}

	@Test
	void givenTextThatIsNoWebAddress_whenPostSaveEdit_thenTheLinkFieldExplainsItAndNothingIsStored() throws Exception {
		// given
		Match match = seedMatch("L");

		// when / then
		mockMvc.perform(post("/admin/matches/" + match.getId() + "/save-edit").with(csrf())
						.param("id", match.getId().toString())
						.param("streamLink", "https://user@example.test/live")
						.param("streamer", "PSN_Streamer"))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/match-form-edit"))
				.andExpect(model().attributeHasFieldErrors("matchForm", "streamLink"))
				.andExpect(content().string(containsString("id=\"streamLink-error\"")));
		assertThat(matchRepository.findById(match.getId()).orElseThrow().getStreamer()).isNull();
	}

	@Test
	void givenAnUnusableStoredLink_whenAnotherFieldIsEdited_thenBothAreKept() throws Exception {
		// given
		Match match = seedMatch("K");
		match.setStreamLink("see Discord");
		matchRepository.save(match);

		// when
		mockMvc.perform(post("/admin/matches/" + match.getId() + "/save-edit").with(csrf())
						.param("id", match.getId().toString())
						.param("streamLink", "see Discord")
						.param("streamer", "PSN_Streamer"))
				.andExpect(status().is3xxRedirection());

		// then
		Match reloaded = matchRepository.findById(match.getId()).orElseThrow();
		assertThat(reloaded.getStreamLink()).isEqualTo("see Discord");
		assertThat(reloaded.getStreamer()).isEqualTo("PSN_Streamer");
	}

	@ParameterizedTest
	@EnumSource(value = PhaseType.class, names = {"PLAYOFF", "PLACEMENT"})
	void givenAnImportedKnockoutMatch_whenEdited_thenItsStreamFieldsBelongToTheMatchup(PhaseType type) throws Exception {
		// given
		var fixture = helper.createFullSeasonFixture("TMK");
		var matchup = playoffs.createBracket(fixture.season().getId(), new PlayoffService.BracketSetup(type, "Test Bracket", 2,
				type == PhaseType.PLAYOFF ? 1 : 9, PlacementMatches.NONE, 1, null, null, null, null, null, null, false)).getRounds().getFirst().getMatchups().getFirst();
		matchup.setStreamLink("https://example.test/matchup");
		matchup.setStreamer("Matchup streamer");
		fixture.race().setPlayoffMatchup(matchup);
		var match = fixture.match();
		match.setStreamLink("https://example.test/stored");
		match.setStreamer("Stored streamer");
		entityManager.flush();
		entityManager.clear();

		// when
		var page = mockMvc.perform(get("/admin/matches/" + match.getId() + "/edit")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

		// then
		assertThat(page).contains("/admin/playoffs/matchup/" + matchup.getId()).doesNotContain("name=\"streamLink\"", "name=\"streamer\"");
		mockMvc.perform(get("/admin/matches/" + match.getId())).andExpect(content().string(containsString("https://example.test/matchup")))
				.andExpect(content().string(containsString("Matchup streamer")));

		// when
		mockMvc.perform(post("/admin/matches/" + match.getId() + "/save-edit").with(csrf()).param("id", match.getId().toString()).param("lobbyHost", "PSN_Host")
						.param("streamLink", "no address"))
				.andExpect(status().is3xxRedirection());

		// then
		Match reloaded = matchRepository.findById(match.getId()).orElseThrow();
		assertThat(reloaded.getLobbyHost()).isEqualTo("PSN_Host");
		assertThat(reloaded.getStreamLink()).isEqualTo("https://example.test/stored");
		assertThat(reloaded.getStreamer()).isEqualTo("Stored streamer");
	}
}
