package org.ctc.admin.controller;

import org.ctc.TestHelper;
import org.ctc.domain.model.Car;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.Track;
import org.ctc.domain.repository.CarRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonPhaseRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.repository.TrackRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.hasProperty;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
class SeasonControllerTest {

	@Autowired
	private MockMvc mockMvc;
	@Autowired
	private SeasonRepository seasonRepository;
	@Autowired
	private SeasonPhaseRepository seasonPhaseRepository;
	@Autowired
	private TeamRepository teamRepository;
	@Autowired
	private SeasonTeamRepository seasonTeamRepository;
	@Autowired
	private CarRepository carRepository;
	@Autowired
	private TrackRepository trackRepository;
	@Autowired
	private TestHelper testHelper;
	@Autowired
	private jakarta.persistence.EntityManager entityManager;

    @Test
    void givenRaceDistanceInMinutes_whenSavingSeason_thenItsRaceFormAsksForMinutes() throws Exception {
        // given
        var season = testHelper.createSeason("Test Race Distance Season");
        var matchday = testHelper.createMatchdayInRegularPhase(season, "Test Distance MD", 1);
        var home = testHelper.createTeam("Test Distance Home", "T-RDH");
        var race = testHelper.createRace(matchday, testHelper.createMatch(matchday, home, testHelper.createTeam("Test Distance Away", "T-RDA")));
        assertThat(season.getRaceDistanceUnit()).as("seasons race by laps unless told otherwise")
                .isEqualTo(org.ctc.domain.model.RaceDistanceUnit.LAPS);

        // when
        mockMvc.perform(post("/admin/seasons/save").param("id", season.getId().toString())
                        .param("name", season.getName()).param("year", "2023").param("number", "1").param("raceDistanceUnit", "MINUTES"))
                .andExpect(status().is3xxRedirection());

        // then
        mockMvc.perform(get("/admin/seasons/" + season.getId() + "/edit"))
                .andExpect(model().attribute("seasonForm", hasProperty("raceDistanceUnit", is(org.ctc.domain.model.RaceDistanceUnit.MINUTES))));
        mockMvc.perform(get("/admin/races/" + race.getId() + "/edit"))
                .andExpect(content().string(containsString("Race Duration (minutes)</label>")));
        mockMvc.perform(post("/admin/races/save").param("id", race.getId().toString()).param("matchdayId", matchday.getId().toString())
                        .param("homeTeamId", home.getId().toString()).param("awayTeamId", race.getAwayTeam().getId().toString())
                        .param("lobbyRulesProfile", "LEGACY").param("startType", "GRID_FALSE_START").param("slipstream", "REAL")
                        .param("numberOfLaps", "12").param("distanceUnit", "LAPS"))
                .andExpect(redirectedUrl("/admin/races/" + race.getId() + "/edit"))
                .andExpect(flash().attribute("errorMessage",
                        "This season states the race distance in another unit. Check the distance and save again"));
        mockMvc.perform(post("/admin/seasons/save").param("id", season.getId().toString())
                        .param("name", season.getName()).param("year", "2023").param("number", "1").param("raceDistanceUnit", "HOURS"))
                .andExpect(status().isOk()).andExpect(content().string(containsString("Choose laps or minutes.")));
        mockMvc.perform(post("/admin/seasons/save").param("id", season.getId().toString())
                        .param("name", season.getName()).param("year", "2023").param("number", "1"))
                .andExpect(status().is3xxRedirection());
        assertThat(seasonRepository.findById(season.getId()).orElseThrow().getRaceDistanceUnit())
                .as("a form without the field keeps the unit").isEqualTo(org.ctc.domain.model.RaceDistanceUnit.MINUTES);
    }

    @Test
    void whenOpeningAndSubmittingTheNewSeasonForm_thenTheSelectionLimitIsOn() throws Exception {
        // when / then
        var html = mockMvc.perform(get("/admin/seasons/new")).andReturn().getResponse().getContentAsString();
        assertThat(org.jsoup.Jsoup.parse(html).select("#homeSelectionsOnce[checked]")).hasSize(1);
        mockMvc.perform(post("/admin/seasons/save").param("name", "Test New Limit Season").param("year", "2094").param("number", "1")
                .param("homeSelectionsOnce", "true").param("_homeSelectionsOnce", "on")).andExpect(status().is3xxRedirection());
        assertThat(seasonRepository.findAll()).filteredOn(season -> season.getName().equals("Test New Limit Season")).singleElement()
                .satisfies(season -> assertThat(season.isHomeSelectionsOnce()).isTrue());
    }

    @Test
    void givenRepeatedHomeTrack_whenClearingTheLimitOfTheSeason_thenTheRaceFormOffersAndSavesItAgain() throws Exception {
        // given
        var season = testHelper.createSeason("Test Selection Limit Season");
        var track = trackRepository.save(new org.ctc.domain.model.Track("Test Limit Track"));
        season.getTracks().add(track);
        var matchday = testHelper.createMatchdayInRegularPhase(season, "Test Limit MD", 1);
        var home = testHelper.createTeam("Test Limit Home", "T-LIH");
        var match = testHelper.createMatch(matchday, home, testHelper.createTeam("Test Limit Away", "T-LIA"));
        testHelper.createRace(matchday, match).setTrack(track);
        var race = testHelper.createRace(matchday, match);
        entityManager.flush();
        var used = get("/admin/races/used-selections").param("seasonId", season.getId().toString())
                .param("homeTeamId", home.getId().toString()).param("excludeRaceId", race.getId().toString());
        mockMvc.perform(used).andExpect(content().string(containsString("\"usedTrackIds\":[\"" + track.getId())));
        mockMvc.perform(get("/admin/seasons/" + season.getId() + "/edit"))
                .andExpect(model().attribute("seasonForm", hasProperty("homeSelectionsOnce", is(true))));

        // when
        mockMvc.perform(post("/admin/seasons/save").param("id", season.getId().toString()).param("name", season.getName())
                .param("year", "2023").param("number", "1").param("_homeSelectionsOnce", "on")).andExpect(status().is3xxRedirection());
        mockMvc.perform(post("/admin/seasons/save").param("id", season.getId().toString()).param("name", season.getName())
                .param("year", "2023").param("number", "1")).andExpect(status().is3xxRedirection());

        // then
        assertThat(seasonRepository.findById(season.getId()).orElseThrow().isHomeSelectionsOnce())
                .as("cleared, and kept by a form without the field").isFalse();
        mockMvc.perform(used).andExpect(content().string(containsString("\"usedTrackIds\":[]")))
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString("Previously used"))));
        mockMvc.perform(post("/admin/races/save").param("id", race.getId().toString()).param("matchdayId", matchday.getId().toString())
                        .param("homeTeamId", home.getId().toString()).param("awayTeamId", race.getAwayTeam().getId().toString())
                        .param("trackId", track.getId().toString())
                        .param("lobbyRulesProfile", "LEGACY").param("startType", "GRID_FALSE_START").param("slipstream", "REAL"))
                .andExpect(flash().attributeExists("successMessage"));
    }

    @Test
    void givenLineupSize_whenSavingSeason_thenStoreItAndRejectOutOfRangeValues() throws Exception {
        // given
        var season = testHelper.createSeason("Test Lineup Size Season");
        // when
        mockMvc.perform(post("/admin/seasons/save").param("id", season.getId().toString())
                        .param("name", season.getName()).param("year", "2027").param("number", "1").param("lineupSize", "8"))
                .andExpect(status().is3xxRedirection());
        // then
        assertThat(seasonRepository.findById(season.getId()).orElseThrow().getLineupSize()).isEqualTo(8);
        mockMvc.perform(get("/admin/seasons/" + season.getId() + "/edit"))
                .andExpect(model().attribute("seasonForm", hasProperty("lineupSize", is(8))))
                .andExpect(content().string(containsString("Drivers per team")));
        mockMvc.perform(post("/admin/seasons/save").param("id", season.getId().toString())
                        .param("name", season.getName()).param("year", "2027").param("number", "1").param("lineupSize", "13"))
                .andExpect(status().isOk()).andExpect(model().attributeHasFieldErrors("seasonForm", "lineupSize"));
        assertThat(seasonRepository.findById(season.getId()).orElseThrow().getLineupSize()).as("an invalid size is not saved").isEqualTo(8);
    }

    @Test
    void nativeSeasonFormSavesOwnDocumentsAndRetainsSubmittedValuesOnFieldErrors() throws Exception {
        var first = testHelper.createSeason("Test Document Season A");
        var second = testHelper.createSeason("Test Document Season B");
        second.setRulebookUrl("https://example.org/archive/rules"); seasonRepository.saveAndFlush(second);
        mockMvc.perform(post("/admin/seasons/save").param("id", first.getId().toString())
                        .param("name", first.getName()).param("year", "2027").param("number", "1")
                        .param("rulebookUrl", "https://example.org/2027/rules")
                        .param("racingEtiquetteUrl", "https://example.org/2027/etiquette"))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/admin/seasons"));
        assertThat(seasonRepository.findById(first.getId()).orElseThrow().getRulebookUrl()).isEqualTo("https://example.org/2027/rules");
        mockMvc.perform(get("/admin/seasons/" + first.getId() + "/edit"))
                .andExpect(status().isOk())
                .andExpect(model().attribute("seasonForm", hasProperty("rulebookUrl", is("https://example.org/2027/rules"))))
                .andExpect(model().attribute("seasonForm", hasProperty("racingEtiquetteUrl", is("https://example.org/2027/etiquette"))));
        mockMvc.perform(post("/admin/seasons/save").param("id", first.getId().toString())
                        .param("name", first.getName()).param("year", "2027").param("number", "1")
                        .param("description", "Test retained description")
                        .param("rulebookUrl", "http://example.org/unsafe")
                        .param("racingEtiquetteUrl", "https://example.org/retained/etiquette"))
                .andExpect(status().isOk()).andExpect(view().name("admin/season-form"))
                .andExpect(model().attributeHasFieldErrors("seasonForm", "rulebookUrl"))
                .andExpect(model().attribute("seasonForm", hasProperty("racingEtiquetteUrl", is("https://example.org/retained/etiquette"))))
                .andExpect(content().string(containsString("rulebookUrl-error")))
                .andExpect(model().attributeExists("allTeams", "allCars", "allTracks", "lobbyRulesForm"));
        assertThat(seasonRepository.findById(first.getId()).orElseThrow().getRacingEtiquetteUrl()).isEqualTo("https://example.org/2027/etiquette");
        assertThat(seasonRepository.findById(second.getId()).orElseThrow().getRulebookUrl()).isEqualTo("https://example.org/archive/rules");
    }

    @Test
    void givenSeasonForm_whenSavingSignupSettings_thenTheClosingTimeIsUtcAndCanBeCleared() throws Exception {
        // given
        var season = testHelper.createSeason("Test Signup Form Season");
        var path = "/admin/seasons/" + season.getId() + "/edit";

        // when
        mockMvc.perform(saveSignups(season).param("signupOpen", "true").param("signupClosesAt", "2035-07-01T19:00"))
                .andExpect(status().is3xxRedirection());

        // then
        assertThat(season.isSignupOpen()).isTrue();
        assertThat(season.getSignupClosesAt()).isEqualTo(java.time.Instant.parse("2035-07-01T19:00:00Z"));
        var html = org.jsoup.Jsoup.parse(mockMvc.perform(get(path)).andReturn().getResponse().getContentAsString());
        assertThat(html.select("#signupOpen[checked]")).hasSize(1);
        assertThat(html.select("#signupClosesAt.utc-time-input[type=datetime-local]").attr("data-utc-time")).isEqualTo("2035-07-01T19:00:00Z");
        assertThat(html.select("#signupClosesAt").val()).isEqualTo("2035-07-01T19:00");

        // when
        mockMvc.perform(saveSignups(season).param("signupClosesAt", "")).andExpect(status().is3xxRedirection());

        // then
        assertThat(season.isSignupOpen()).isFalse();
        assertThat(season.getSignupClosesAt()).isNull();
    }

    @Test
    void givenUnreadableClosingTime_whenSaving_thenTheFormKeepsItAndNamesTheProblem() throws Exception {
        // given
        var season = testHelper.createSeason("Test Signup Error Season");

        // when
        var html = org.jsoup.Jsoup.parse(mockMvc.perform(saveSignups(season).param("signupOpen", "true").param("signupClosesAt", "soon"))
                .andExpect(status().isOk()).andExpect(model().attributeHasFieldErrors("seasonForm", "signupClosesAt"))
                .andReturn().getResponse().getContentAsString());

        // then
        assertThat(html.select("#signupClosesAt").val()).isEqualTo("soon");
        assertThat(html.select("#signupClosesAt-error").text()).isEqualTo("Enter a valid date and time.");
        assertThat(season.isSignupOpen()).isFalse();
    }

    @Test
    void givenImplausibleClosingYear_whenSaving_thenTheFormKeepsTheTimeAndNamesTheRange() throws Exception {
        // given
        var season = testHelper.createSeason("Test Signup Year Season");

        // when
        var html = org.jsoup.Jsoup.parse(mockMvc.perform(saveSignups(season).param("signupOpen", "true").param("signupClosesAt", "3035-07-01T19:00"))
                .andExpect(status().isOk()).andExpect(model().attributeHasFieldErrors("seasonForm", "signupClosesAt"))
                .andReturn().getResponse().getContentAsString());

        // then
        assertThat(html.select("#signupClosesAt-error").text()).isEqualTo("Enter a closing time between 2020 and 2099.");
        var input = html.select("#signupClosesAt[type=datetime-local][aria-invalid=true]");
        assertThat(input.val()).isEqualTo("3035-07-01T19:00");
        assertThat(input.attr("data-utc-time")).as("shown in the browser's time zone again").isEqualTo("3035-07-01T19:00:00Z");
        assertThat(season.isSignupOpen()).isFalse();
    }

    @Test
    void givenAnotherSeasonOpenForSignups_whenOpeningOne_thenTheFormKeepsTheInputAndNamesTheOpenSeasonAtTheSwitch() throws Exception {
        // given
        var open = testHelper.createSeason("Test Signup Open Season");
        open.setSignupOpen(true);
        seasonRepository.saveAndFlush(open);
        var season = testHelper.createSeason("Test Signup Second Season");

        // when
        var html = org.jsoup.Jsoup.parse(mockMvc.perform(saveSignups(season).param("signupOpen", "true")
                        .param("signupClosesAt", "2035-07-01T19:00").param("description", "Entered description"))
                .andExpect(status().isOk()).andExpect(view().name("admin/season-form"))
                .andExpect(model().attributeExists("season", "allTeams", "lobbyRulesForm"))
                .andReturn().getResponse().getContentAsString());

        // then
        assertThat(html.select("#signupOpen-error").text()).contains("Test Signup Open Season");
        assertThat(html.select("#signupOpen[checked][aria-invalid=true]")).hasSize(1);
        assertThat(html.select("#signupClosesAt").val()).isEqualTo("2035-07-01T19:00");
        assertThat(html.select("#description").val()).isEqualTo("Entered description");
        assertThat(season.isSignupOpen()).isFalse();
        mockMvc.perform(post("/admin/seasons/save").param("name", "Test Signup New Season").param("year", "2091").param("number", "1")
                        .param("signupOpen", "true"))
                .andExpect(status().isOk()).andExpect(model().attribute("pageTitle", "New Season"))
                .andExpect(model().attributeHasFieldErrors("seasonForm", "signupOpen"));
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder saveSignups(org.ctc.domain.model.Season season) {
        return post("/admin/seasons/save").param("id", season.getId().toString()).param("name", season.getName())
                .param("year", "2091").param("number", "1").param("_signupOpen", "on");
    }

    @Test
    void givenAnActiveSeason_whenSavingAnotherActiveSeason_thenReturnConflictWithoutCreatingIt() throws Exception {
        // given
        var active = seasonRepository.findByActiveTrue().orElseGet(() -> {
            var created = testHelper.createSeason("Test active conflict fixture");
            created.setActive(true);
            return seasonRepository.saveAndFlush(created);
        });
        long before = seasonRepository.count();
        // when / then
        mockMvc.perform(post("/admin/seasons/save").param("name", "Test second active rejected")
                        .param("year", "2031").param("number", "2").param("active", "true"))
                .andExpect(status().isConflict())
                .andExpect(content().string(containsString("Another season is active")));
        assertThat(seasonRepository.count()).isEqualTo(before);
        assertThat(seasonRepository.findByActiveTrue().orElseThrow().getId()).isEqualTo(active.getId());
    }

	@Test
	void givenInvalidRoundCount_whenGenerate_thenFormAndReturnContextRemainAvailable() throws Exception {
		// given
		var fixture = testHelper.createFullSeasonFixture("Test Generator Validation");
		// when / then
		mockMvc.perform(post("/admin/seasons/" + fixture.season().getId() + "/generate")
				.param("numberOfRounds", "0").param("homeAndAway", "true"))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/matchday-generator"))
				.andExpect(model().attributeHasFieldErrors("generatorForm", "numberOfRounds"))
				.andExpect(model().attributeExists("season", "phase"))
				.andExpect(content().string(containsString("id=\"numberOfRounds-error\"")));
	}

	@Test
	void whenGetSeasons_thenReturnsSeasonsView() throws Exception {
		// when
		mockMvc.perform(get("/admin/seasons"))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/seasons"))
				.andExpect(model().attributeExists("seasons"))
				.andExpect(content().string(containsString("data-admin-list")))
				.andExpect(content().string(containsString("data-list-search")))
				.andExpect(content().string(containsString("data-list-reset")))
				.andExpect(content().string(containsString("data-list-count")))
				.andExpect(content().string(containsString("data-list-entry")))
				.andExpect(content().string(containsString("data-list-status")));
	}

	@Test
	void whenGetNewSeasonForm_thenReturnsSeasonForm() throws Exception {
		// when
		mockMvc.perform(get("/admin/seasons/new"))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/season-form"))
				.andExpect(model().attributeExists("seasonForm"))
				.andExpect(model().attribute("pageTitle", "New Season"));
	}


	@Test
	void givenSlimForm_whenSaveSeason_thenRedirectsAndSeasonPersistedWithoutScoringFields() throws Exception {
        // given
        seasonRepository.findByActiveTrue().ifPresent(previous -> {
            previous.setActive(false);
            seasonRepository.saveAndFlush(previous);
        });
		// when
		mockMvc.perform(post("/admin/seasons/save")
						.param("name", "T-Phase60-Slim Save")
						.param("year", "2027")
						.param("number", "1")
						.param("description", "Slim test")
						.param("active", "true"))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/seasons"));

		var saved = seasonRepository.findAll().stream()
				.filter(s -> "T-Phase60-Slim Save".equals(s.getName())).findFirst().orElseThrow();
		assertThat(saved.getYear()).isEqualTo(2027);
	}

	@Test
	void whenGetNewSeasonForm_thenScoringListsAttributesAbsent() throws Exception {
		// The slim form does not need raceScorings/matchScorings model attributes (UI-01)
		mockMvc.perform(get("/admin/seasons/new"))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/season-form"))
				.andExpect(model().attributeDoesNotExist("raceScorings"))
				.andExpect(model().attributeDoesNotExist("matchScorings"));
	}

	@Test
	void givenBlankName_whenSaveSeason_thenReturnsFormWithErrors() throws Exception {
		// when: slim form — no scoring params needed
		mockMvc.perform(post("/admin/seasons/save")
						.param("name", ""))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/season-form"));
	}

	@Test
	void givenExistingSeason_whenGetEditForm_thenReturnsSeasonForm() throws Exception {
		// given
		var season = testHelper.createSeason("Edit Test");

		// when
		mockMvc.perform(get("/admin/seasons/" + season.getId() + "/edit"))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/season-form"))
				.andExpect(model().attribute("season", hasProperty("name", is("Edit Test"))))
				.andExpect(model().attribute("pageTitle", "Edit Season"));
	}

    @Test
    void givenExistingSeasonAndBlankName_whenSave_thenRelatedModelsAndSubmittedDetailsRemainAvailable() throws Exception {
        // given
        var season = testHelper.createSeason("Test Season Editor Validation");

        // when
        mockMvc.perform(post("/admin/seasons/save")
                .param("id", season.getId().toString())
                .param("name", "")
                .param("year", "2028")
                .param("number", "3")
                .param("description", "Updated details"))
                // then
                .andExpect(status().isOk())
                .andExpect(view().name("admin/season-form"))
                .andExpect(model().attributeHasFieldErrors("seasonForm", "name"))
                .andExpect(model().attributeExists("season", "allTeams", "allCars", "allTracks", "discordIntegrationActive"))
                .andExpect(model().attribute("pageTitle", "Edit Season"))
                .andExpect(model().attribute("seasonForm", hasProperty("description", is("Updated details"))));
    }

	@Test
	void givenExistingSeason_whenGetSeasonDetail_thenRedirectsToRegularPhaseTab() throws Exception {
		// given: season with auto-bootstrapped REGULAR phase (TestHelper)
		var season = testHelper.createSeason("Detail Test");

		// when / then: D-08 + D-03 redirect to REGULAR phase tab (3xx), NOT direct 200 render
		mockMvc.perform(get("/admin/seasons/" + season.getId()))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrlPattern("/admin/seasons/" + season.getId() + "/phases/*"));
	}

	@Test
	void givenExistingSeason_whenDeleteSeason_thenRedirectsAndRemoves() throws Exception {
		// given
		var season = testHelper.createSeason("Delete Test");

		// when
		mockMvc.perform(post("/admin/seasons/" + season.getId() + "/delete"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/seasons"));

		// then
		assertFalse(seasonRepository.findById(season.getId()).isPresent());
	}

	@Test
	void givenSeasonAndTeam_whenAddTeamToSeason_thenRedirectsWithSuccess() throws Exception {
		// given
		var season = testHelper.createSeason("Add Team Season");
		var team = teamRepository.save(new Team("Add Team Racing", "ATR"));

		// when
		mockMvc.perform(post("/admin/seasons/" + season.getId() + "/add-team")
						.param("teamId", team.getId().toString()))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/seasons/" + season.getId() + "/edit"))
				.andExpect(flash().attributeExists("successMessage"));
	}

	@Test
	void givenExistingSeason_whenSaveUpdatedSeason_thenRedirectsAndUpdates() throws Exception {
		// given
		var season = testHelper.createSeason("Update Test");

		// when: UI-01 slim form — no scoring params
		mockMvc.perform(post("/admin/seasons/save")
						.param("id", season.getId().toString())
						.param("name", "Updated Season Name")
						.param("active", "false"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/seasons"));

		// then
		var updated = seasonRepository.findById(season.getId()).orElseThrow();
		assertEquals("Updated Season Name", updated.getName());
	}


	@Test
	void givenSeasonWithTeam_whenRemoveTeamFromSeason_thenRedirectsWithSuccess() throws Exception {
		// given
		var season = testHelper.createSeason("Remove Team Season");
		var team = teamRepository.save(new Team("Remove Team Racing", "RTR"));
		season.addTeam(team);
		seasonRepository.save(season);

		// when
		mockMvc.perform(post("/admin/seasons/" + season.getId() + "/remove-team")
						.param("teamId", team.getId().toString()))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/seasons/" + season.getId() + "/edit"))
				.andExpect(flash().attributeExists("successMessage"));
	}


	@Test
	void givenSeasonAndCar_whenAddCarsToSeason_thenRedirectsWithSuccess() throws Exception {
		// given
		var season = testHelper.createSeason("Add Cars Season");
		var car = carRepository.save(new Car("Test Toyota", "GR86"));

		// when
		mockMvc.perform(post("/admin/seasons/" + season.getId() + "/cars/add")
						.param("carIds", car.getId().toString()))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrlPattern("/admin/seasons/" + season.getId() + "/edit*"))
				.andExpect(flash().attributeExists("successMessage"));
	}

	@Test
	void givenSeasonWithCar_whenRemoveCarsFromSeason_thenRedirectsWithSuccess() throws Exception {
		// given
		var season = testHelper.createSeason("Remove Cars Season");
		var car = carRepository.save(new Car("Test Honda", "NSX-R"));
		season.getCars().add(car);
		seasonRepository.save(season);

		// when
		mockMvc.perform(post("/admin/seasons/" + season.getId() + "/cars/remove")
						.param("carIds", car.getId().toString()))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrlPattern("/admin/seasons/" + season.getId() + "/edit*"))
				.andExpect(flash().attributeExists("successMessage"));
	}


	@Test
	void givenSeasonAndTrack_whenAddTracksToSeason_thenRedirectsWithSuccess() throws Exception {
		// given
		var season = testHelper.createSeason("Add Tracks Season");
		var track = trackRepository.save(new Track("Test Fuji Speedway", "JP"));

		// when
		mockMvc.perform(post("/admin/seasons/" + season.getId() + "/tracks/add")
						.param("trackIds", track.getId().toString()))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrlPattern("/admin/seasons/" + season.getId() + "/edit*"))
				.andExpect(flash().attributeExists("successMessage"));
	}

	@Test
	void givenSeasonWithTrack_whenRemoveTracksFromSeason_thenRedirectsWithSuccess() throws Exception {
		// given
		var season = testHelper.createSeason("Remove Tracks Season");
		var track = trackRepository.save(new Track("Test Autopolis", "JP"));
		season.getTracks().add(track);
		seasonRepository.save(season);

		// when
		mockMvc.perform(post("/admin/seasons/" + season.getId() + "/tracks/remove")
						.param("trackIds", track.getId().toString()))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrlPattern("/admin/seasons/" + season.getId() + "/edit*"))
				.andExpect(flash().attributeExists("successMessage"));
	}


	@Test
	void givenValidTeams_whenReplaceTeam_thenRedirectsWithSuccess() throws Exception {
		// given
		var season = testHelper.createSeason("Replace Test Season");
		var predecessor = teamRepository.save(new Team("Old Team", "OLD_" + java.util.UUID.randomUUID().toString().substring(0, 4)));
		var successor = teamRepository.save(new Team("New Team", "NEW_" + java.util.UUID.randomUUID().toString().substring(0, 4)));
		season.addTeam(predecessor);
		seasonRepository.save(season);

		// when
		mockMvc.perform(post("/admin/seasons/" + season.getId() + "/replace-team")
						.param("predecessorTeamId", predecessor.getId().toString())
						.param("successorTeamId", successor.getId().toString())
						.param("replacedAt", "2026-03-15"))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/seasons/" + season.getId()))
				.andExpect(flash().attributeExists("successMessage"));

		// Verify successor is in season and predecessor is replaced
		var updatedSeason = seasonRepository.findById(season.getId()).orElseThrow();
		assertTrue(updatedSeason.containsTeam(successor));
		var stOld = updatedSeason.findSeasonTeam(predecessor).orElseThrow();
		assertTrue(stOld.isReplaced());
	}


	@Test
	void givenTooManyPeopleInBothTeams_whenReplaceTeam_thenRedirectsWithReason() throws Exception {
		// given
		var season = testHelper.createSeason("Test Season Replace People");
		var place = seasonTeamPlace(season, "T-RPO");
		var successor = teamRepository.save(new Team("Test T-RPN", "T-RPN"));
		season.addTeam(successor);
		seasonRepository.saveAndFlush(season);
		for (int number = 0; number <= 200; number++) {
			var person = new org.ctc.domain.model.SeasonTeamPerson(number == 0 ? place : season.getSeasonTeams().getLast());
			person.setRole(org.ctc.domain.model.TeamRole.MANAGER);
			person.setName("Test Manager " + number);
			person.setSortIndex(Math.max(0, number - 1));
			entityManager.persist(person);
		}
		entityManager.flush();
		entityManager.clear();

		// when / then
		mockMvc.perform(post("/admin/seasons/" + season.getId() + "/replace-team")
						.param("predecessorTeamId", place.getTeam().getId().toString())
						.param("successorTeamId", successor.getId().toString())
						.param("replacedAt", "2026-03-15"))
				.andExpect(redirectedUrl("/admin/seasons/" + season.getId()))
				.andExpect(flash().attribute("errorMessage", "A team can have at most 200 people. Shorten the list on the season page first."));
	}

	@Test
	void givenSwissSeason_whenGetSwissRoundsPage_thenReturnsSwissView() throws Exception {
		// given
		var season = testHelper.createSeason("Swiss Test Season");
		seasonRepository.save(season);

		// when
		mockMvc.perform(get("/admin/seasons/" + season.getId() + "/swiss"))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/swiss-rounds"))
				.andExpect(model().attributeExists("season", "pairings", "currentRound", "canGenerateNext"));
	}
	@ParameterizedTest
	@ValueSource(ints = {0, 1})
	void givenAllPlannedSwissRoundsExist_whenPageRendered_thenNoPendingRoundsAreInvented(int plannedRounds) throws Exception {
		var season = testHelper.createSeason("Test Completed Swiss Schedule");
		var regular = season.getPhases().getFirst();
		regular.setTotalRounds(plannedRounds);
		seasonPhaseRepository.save(regular);
		if (plannedRounds == 1) {
			regular.getMatchdays().add(testHelper.createMatchdayInRegularPhase(season, "Completed Round", 0));
		}
		mockMvc.perform(get("/admin/seasons/" + season.getId() + "/swiss"))
				.andExpect(status().isOk())
				.andExpect(content().string(org.hamcrest.Matchers.not(containsString("Pairings have not been generated yet."))));
	}

	@Test
	void givenOversizedLogo_whenUpdatingSeasonTeam_thenRedirectsWithReason() throws Exception {
		// given
		var season = testHelper.createSeason("Test Season Logo Rejected");
		var team = teamRepository.save(new Team("Test Season Logo Team", "T-SLT"));
		var place = seasonTeamRepository.saveAndFlush(new org.ctc.domain.model.SeasonTeam(season, team));

		// when / then
		mockMvc.perform(multipart("/admin/seasons/" + season.getId() + "/update-season-team")
						.file(new org.springframework.mock.web.MockMultipartFile("logoOverride", "big.png", "image/png",
								new byte[10 * 1024 * 1024 + 1]))
						.param("seasonTeamId", place.getId().toString()))
				.andExpect(redirectedUrl("/admin/seasons/" + season.getId()))
				.andExpect(flash().attribute("errorMessage", "Team not updated. File too large (max 10 MB)"));
	}

	@Test
	void givenPeopleOfASeasonTeam_whenSavingTheDialog_thenTheyAreStoredAndOfferedForEditing() throws Exception {
		// given
		var season = testHelper.createSeason("Test Season People");
		var place = seasonTeamPlace(season, "T-SPE");

		// when
		mockMvc.perform(multipart("/admin/seasons/" + season.getId() + "/update-season-team")
						.file(peoplePart("[{\"role\":\"STEWARD\",\"name\":\" Test Steward \",\"discordUserId\":\"\"}]"))
						.param("seasonTeamId", place.getId().toString()))
				.andExpect(flash().attribute("successMessage", "Updated: T-SPE"));
		entityManager.flush();
		entityManager.clear();

		// then
		assertThat(seasonTeamRepository.findById(place.getId()).orElseThrow().getPeople()).singleElement()
				.returns("Test Steward", org.ctc.domain.model.SeasonTeamPerson::getName);
		mockMvc.perform(get("/admin/seasons/" + season.getId() + "/phases/" + season.getPhases().getFirst().getId()))
				.andExpect(content().string(containsString("data-name=\"Test Steward\"")));
	}

	@Test
	void givenRejectedPerson_whenSavingTheDialog_thenTheMessageCountsRowsAndNamesNobody() throws Exception {
		// given
		var season = testHelper.createSeason("Test Season People Rejected");
		var place = seasonTeamPlace(season, "T-SPR");

		// when / then
		mockMvc.perform(multipart("/admin/seasons/" + season.getId() + "/update-season-team")
						.file(peoplePart("[{\"role\":\"STEWARD\",\"name\":\"Private Name\",\"discordUserId\":\"12\"}]"))
						.param("seasonTeamId", place.getId().toString()))
				.andExpect(redirectedUrl("/admin/seasons/" + season.getId()))
				.andExpect(flash().attribute("errorMessage",
						"Team not updated. Discord user ID of person 1 must have 17 to 20 digits."));
	}

	@Test
	void givenPersonAddedAfterThePageWasOpened_whenSavingTheDialog_thenAListIsRefusedAndAColorAloneIsSaved() throws Exception {
		// given
		var season = testHelper.createSeason("Test Season People Stale");
		var place = seasonTeamPlace(season, "T-SPS");
		var person = new org.ctc.domain.model.SeasonTeamPerson(place);
		person.setRole(org.ctc.domain.model.TeamRole.MANAGER);
		person.setName("Private Name");
		entityManager.persist(person);
		entityManager.flush();
		entityManager.clear();
		var url = "/admin/seasons/" + season.getId() + "/update-season-team";

		// when / then
		mockMvc.perform(multipart(url).file(peoplePart("[]")).param("shownPeople", "").param("seasonTeamId", place.getId().toString()))
				.andExpect(flash().attribute("errorMessage",
						"Team not updated. The people of this team changed after the page was opened. Reload the page and try again."));
		mockMvc.perform(multipart(url).param("primaryColor", "#123456").param("seasonTeamId", place.getId().toString()))
				.andExpect(flash().attribute("successMessage", "Updated: T-SPS"));
		assertThat(seasonTeamRepository.findById(place.getId()).orElseThrow())
				.returns("#123456", org.ctc.domain.model.SeasonTeam::getPrimaryColor)
				.satisfies(saved -> assertThat(saved.getPeople()).hasSize(1));

		// when
		mockMvc.perform(multipart(url).file(peoplePart("[]")).param("shownPeople", person.getId().toString())
						.param("seasonTeamId", place.getId().toString()))
				.andExpect(flash().attribute("successMessage", "Updated: T-SPS"));

		// then
		assertThat(seasonTeamRepository.findById(place.getId()).orElseThrow().getPeople()).isEmpty();
	}

	@Test
	void givenPeopleOfSeveralTeams_whenOpeningTheSeason_thenTheyAreNotLoadedTeamByTeam() throws Exception {
		// given
		var season = testHelper.createSeason("Test Season People Query");
		for (int number = 0; number < 3; number++) {
			season.addTeam(teamRepository.save(new Team("Test People Query " + number, "T-PQ" + number)));
		}
		seasonRepository.saveAndFlush(season);
		for (var place : season.getSeasonTeams()) {
			var person = new org.ctc.domain.model.SeasonTeamPerson(place);
			person.setRole(org.ctc.domain.model.TeamRole.MANAGER);
			person.setName("Test Manager " + place.getTeam().getShortName());
			entityManager.persist(person);
		}
		entityManager.flush();
		entityManager.clear();
		var statistics = entityManager.getEntityManagerFactory().unwrap(org.hibernate.SessionFactory.class).getStatistics();
		statistics.setStatisticsEnabled(true);
		try {
			statistics.clear();

			// when
			mockMvc.perform(get("/admin/seasons/" + season.getId() + "/phases/" + season.getPhases().getFirst().getId()))
					.andExpect(content().string(allOf(containsString("Test Manager T-PQ0"), containsString("Test Manager T-PQ1"),
							containsString("Test Manager T-PQ2"))));

			// then
			assertThat(statistics.getCollectionStatistics("org.ctc.domain.model.SeasonTeam.people").getFetchCount())
					.as("queries for the people of a single team").isZero();
		} finally {
			statistics.setStatisticsEnabled(false);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"successMessage", "errorMessage"})
	void givenMessageForTheSeason_whenForwardedToTheRegularPhase_thenTheMessageGoesAlong(String attribute) throws Exception {
		// given
		var season = testHelper.createSeason("Test Season Message");

		// when / then
		mockMvc.perform(get("/admin/seasons/" + season.getId()).flashAttr(attribute, "Test message"))
				.andExpect(redirectedUrl("/admin/seasons/" + season.getId() + "/phases/" + season.getPhases().getFirst().getId()))
				.andExpect(flash().attribute(attribute, "Test message"));
	}

	private org.ctc.domain.model.SeasonTeam seasonTeamPlace(org.ctc.domain.model.Season season, String shortName) {
		season.addTeam(teamRepository.save(new Team("Test " + shortName, shortName)));
		seasonRepository.saveAndFlush(season);
		return season.getSeasonTeams().getFirst();
	}

	private static org.springframework.mock.web.MockMultipartFile peoplePart(String json) {
		return new org.springframework.mock.web.MockMultipartFile("people", "blob", "application/json", json.getBytes());
	}

	@ParameterizedTest
	@ValueSource(strings = {"cars/add", "cars/remove", "tracks/add", "tracks/remove"})
	void givenNothingSelected_whenChangingCatalog_thenRedirectsWithHint(String action) throws Exception {
		// given
		var season = testHelper.createSeason("Test Season Nothing Selected");
		var kind = action.startsWith("cars") ? "car" : "track";

		// when / then
		mockMvc.perform(post("/admin/seasons/" + season.getId() + "/" + action))
				.andExpect(redirectedUrl("/admin/seasons/" + season.getId() + "/edit#" + kind + "Pool"))
				.andExpect(flash().attribute("errorMessage", "Select at least one " + kind + " first."));
	}

	@Test
	void givenMalformedId_whenOpeningSeason_thenBadRequestPage() throws Exception {
		// when / then
		mockMvc.perform(get("/admin/seasons/not-an-id"))
				.andExpect(status().isBadRequest())
				.andExpect(view().name("admin/error"));
	}

	@Test
	void givenUnplayedPairing_whenGetSwissRoundsPage_thenBothQuickScoresAreRequired() throws Exception {
		// given
		var fixture = testHelper.createFullSeasonFixture("Test_SwissBlank");
		entityManager.flush();
		entityManager.clear();

		// when
		var html = mockMvc.perform(get("/admin/seasons/" + fixture.season().getId() + "/swiss"))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

		// then
		assertThat(org.jsoup.Jsoup.parse(html).select(".quick-score-form input[type=number][required]"))
				.as("the browser refuses an empty score").hasSize(2);
	}
}
