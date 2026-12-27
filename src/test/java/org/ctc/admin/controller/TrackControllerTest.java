package org.ctc.admin.controller;

import org.ctc.domain.model.*;
import org.ctc.domain.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
class TrackControllerTest {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private TrackRepository trackRepository;

	@Autowired
	private RaceRepository raceRepository;

	@Autowired
	private SeasonRepository seasonRepository;

	@Autowired
	private MatchdayRepository matchdayRepository;

	@Autowired
	private TeamRepository teamRepository;

	@Autowired
	private MatchRepository matchRepository;

	@Autowired
	private RaceScoringRepository raceScoringRepository;

	@Autowired
	private MatchScoringRepository matchScoringRepository;

	@Autowired
	private SeasonPhaseRepository seasonPhaseRepository;

	private Track track;

	@BeforeEach
	void setUp() {
		track = trackRepository.save(new Track("Tsukuba Circuit", "Japan"));
	}


	@Test
	void whenGetTracks_thenReturnsTracksView() throws Exception {
		mockMvc.perform(get("/admin/tracks"))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/tracks"))
				.andExpect(model().attributeExists("tracks"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("data-list-search")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("management-list.js")));
	}


	@Test
	void whenGetNewTrackForm_thenReturnsTrackForm() throws Exception {
		mockMvc.perform(get("/admin/tracks/new"))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/track-form"))
				.andExpect(model().attributeExists("trackForm"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("entity-editor-actions")));
	}


	@Test
	void givenExistingTrack_whenGetEditForm_thenReturnsTrackForm() throws Exception {
		mockMvc.perform(get("/admin/tracks/" + track.getId() + "/edit"))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/track-form"))
				.andExpect(model().attributeExists("trackForm"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("entity-editor-actions")));
	}


	@Test
	void givenValidTrackForm_whenSaveNewTrack_thenRedirectsAndPersists() throws Exception {
		mockMvc.perform(post("/admin/tracks/save")
						.param("name", "Suzuka Circuit")
						.param("country", "Japan"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/tracks"))
				.andExpect(flash().attributeExists("successMessage"));

		assertTrue(trackRepository.existsByName("Suzuka Circuit"));
	}

	@Test
	void givenExistingTrack_whenSaveUpdatedTrack_thenRedirectsAndUpdates() throws Exception {
		mockMvc.perform(post("/admin/tracks/save")
						.param("id", track.getId().toString())
						.param("name", "Tsukuba Circuit Updated")
						.param("country", "Japan"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/tracks"))
				.andExpect(flash().attributeExists("successMessage"));

		var updated = trackRepository.findById(track.getId()).orElseThrow();
		assertEquals("Tsukuba Circuit Updated", updated.getName());
	}

	@Test
	void givenShortName_whenSaveExistingTrack_thenStoresAndShowsItOnEdit() throws Exception {
		// when
		mockMvc.perform(post("/admin/tracks/save")
						.param("id", track.getId().toString())
						.param("name", "Tsukuba Circuit")
						.param("country", "Japan")
						.param("displayShortName", " TSUKUBA "))
				.andExpect(status().is3xxRedirection());

		// then
		assertEquals("TSUKUBA", trackRepository.findById(track.getId()).orElseThrow().getDisplayShortName());
		mockMvc.perform(get("/admin/tracks/" + track.getId() + "/edit"))
				.andExpect(status().isOk())
				.andExpect(content().string(org.hamcrest.Matchers.containsString("value=\"TSUKUBA\"")));
	}

	@Test
	void givenShortNameOver30Chars_whenSaveTrack_thenReturnsFormWithFieldError() throws Exception {
		// when / then
		mockMvc.perform(post("/admin/tracks/save")
						.param("name", "Long short name track")
						.param("displayShortName", "X".repeat(31)))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/track-form"))
				.andExpect(model().attributeHasFieldErrors("trackForm", "displayShortName"))
				.andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"displayShortName-error\"")));
	}

	@Test
	void givenBlankName_whenSaveTrack_thenReturnsFormWithErrors() throws Exception {
		mockMvc.perform(post("/admin/tracks/save")
						.param("name", "")
						.param("country", "Japan"))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/track-form"));
	}


	@Test
	void givenUnreferencedTrack_whenDeleteTrack_thenRedirectsAndRemoves() throws Exception {
		mockMvc.perform(post("/admin/tracks/" + track.getId() + "/delete"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/tracks"))
				.andExpect(flash().attributeExists("successMessage"));

		assertFalse(trackRepository.findById(track.getId()).isPresent());
	}

	@Test
	void givenTrackReferencedByRace_whenDeleteTrack_thenRedirectsWithErrorAndKeepsTrack() throws Exception {
		var rs = raceScoringRepository.save(new RaceScoring("TT RS " + java.util.UUID.randomUUID().toString().substring(0, 4), "20,17", null, 0));
		var ms = matchScoringRepository.save(new MatchScoring("TT MS " + java.util.UUID.randomUUID().toString().substring(0, 4), 3, 1, 0));
		var s = new Season("Track Test Season", 2026, 1);
		var season = seasonRepository.save(s);
		var regularPhase = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.LEAGUE, 0);
		regularPhase.setRaceScoring(rs);
		regularPhase.setMatchScoring(ms);
		regularPhase = seasonPhaseRepository.save(regularPhase);
		var matchday = matchdayRepository.save(new Matchday(regularPhase, "TT Matchday", 1));
		var home = teamRepository.save(new Team("Home Team", "HOM"));
		var away = teamRepository.save(new Team("Away Team", "AWY"));
		var match = matchRepository.save(new Match(matchday, home, away));
		var race = new Race();
		race.setMatchday(matchday);
		race.setMatch(match);
		race.setTrack(track);
		raceRepository.save(race);

		mockMvc.perform(post("/admin/tracks/" + track.getId() + "/delete"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/tracks"))
				.andExpect(flash().attributeExists("errorMessage"));

		assertTrue(trackRepository.findById(track.getId()).isPresent());
	}


	@Test
	void givenOversizedImage_whenUploadTrackImage_thenRedirectsWithReason() throws Exception {
		// given
		var imageFile = new org.springframework.mock.web.MockMultipartFile(
				"image", "big.png", "image/png", new byte[10 * 1024 * 1024 + 1]);

		// when / then
		mockMvc.perform(multipart("/admin/tracks/" + track.getId() + "/image").file(imageFile))
				.andExpect(redirectedUrl("/admin/tracks/" + track.getId() + "/edit"))
				.andExpect(flash().attribute("errorMessage", "File too large (max 10 MB)"));
	}

	@Test
	void givenImageFile_whenUploadTrackImage_thenRedirectsAndSetsImageUrl() throws Exception {
		var imageFile = new org.springframework.mock.web.MockMultipartFile(
				"image", "track.png", "image/png", org.ctc.testsupport.TestImages.png(64, 48));

		mockMvc.perform(multipart("/admin/tracks/" + track.getId() + "/image").file(imageFile))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/tracks/" + track.getId() + "/edit"))
				.andExpect(flash().attributeExists("successMessage"));

		var updated = trackRepository.findById(track.getId()).orElseThrow();
		assertNotNull(updated.getImageUrl());
		assertTrue(updated.getImageUrl().contains("track.png"));
	}

	@Test
	void givenTrackAssignedToSeasonPool_whenDeleteTrack_thenRedirectsWithErrorAndKeepsTrack() throws Exception {
		var rs = raceScoringRepository.save(new RaceScoring("TP RS " + java.util.UUID.randomUUID().toString().substring(0, 4), "20,17", null, 0));
		var ms = matchScoringRepository.save(new MatchScoring("TP MS " + java.util.UUID.randomUUID().toString().substring(0, 4), 3, 1, 0));
		var s = new Season("Pool Test Season", 2026, 1);
		var season = seasonRepository.save(s);
		season.getTracks().add(track);
		seasonRepository.save(season);

		mockMvc.perform(post("/admin/tracks/" + track.getId() + "/delete"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/tracks"))
				.andExpect(flash().attributeExists("errorMessage"));

		assertTrue(trackRepository.findById(track.getId()).isPresent());
	}

    @Test
    void givenEditedTrackWithImage_whenSaveBlankName_thenImageAndFieldErrorsRemainVisible() throws Exception {
        track.setImageUrl("/uploads/test-editor-image.png");
        trackRepository.save(track);
        mockMvc.perform(post("/admin/tracks/save")
                .param("id", track.getId().toString())
                .param("country", "Test Country")
                .param("name", ""))
                .andExpect(status().isOk())
                .andExpect(model().attributeExists("track"))
                .andExpect(model().attributeHasFieldErrors("trackForm", "name"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("test-editor-image.png")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("name-error")));
    }
}
