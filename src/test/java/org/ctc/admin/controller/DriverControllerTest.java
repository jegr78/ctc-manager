package org.ctc.admin.controller;

import jakarta.persistence.EntityManager;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
class DriverControllerTest {

	@Autowired
	private MockMvc mockMvc;
	@Autowired
	private DriverRepository driverRepository;
	@Autowired
	private RaceLineupRepository lineupRepository;
	@Autowired
	private RaceResultRepository resultRepository;
	@Autowired
	private SeasonDriverRepository registrationRepository;
	@Autowired
	private SeasonRepository seasonRepository;
	@Autowired
	private EntityManager entityManager;
	@Autowired
	private TestHelper testHelper;

	@Test
	void whenGetDrivers_thenReturnsDriversView() throws Exception {
		// when
		mockMvc.perform(get("/admin/drivers"))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/drivers"))
				.andExpect(model().attributeExists("drivers"))
				.andExpect(content().string(containsString("data-admin-list")))
				.andExpect(content().string(containsString("data-list-search")))
				.andExpect(content().string(containsString("data-list-reset")))
				.andExpect(content().string(containsString("data-list-count")))
				.andExpect(content().string(containsString("data-list-entry")))
				.andExpect(content().string(containsString("data-list-status")))
				.andExpect(content().string(containsString("admin-sort-button")))
				.andExpect(content().string(containsString("aria-sort=\"none\"")));
	}

	@Test
	void givenDriverWithAliasAndSubTeam_whenGetDrivers_thenRowShowsBothAndIsFilteredByTheParentTeam() throws Exception {
		// given
		var parent = testHelper.createTeam("Test List Parent", "Test_DLP");
		var subTeam = testHelper.createSubTeam("Test List Parent 1", "Test_DLP 1", parent);
		var driver = testHelper.createDriver("Test_List_Driver", "Test List Driver");
		driver.addAlias("Test_List_Old");
		driverRepository.saveAndFlush(driver);
		testHelper.createSeasonDriver(testHelper.createSeason("Test_List_Season"), driver, subTeam);

		// when
		var html = mockMvc.perform(get("/admin/drivers")).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();

		// then
		var page = Jsoup.parse(html);
		var row = page.select(".driver-row:has(a:containsOwn(Test_List_Driver)), .driver-row:has(strong:containsOwn(Test_List_Driver))").first();
		assertEquals(List.of("Test_DLP 1", "Test_List_Old"), row.select("td").subList(2, 4).stream().map(cell -> cell.text()).toList());
		assertEquals(parent.getId().toString(), row.attr("data-teams"));
		assertTrue(row.attr("data-search").contains("Test_List_Old"));
		assertEquals("Test_DLP", page.select("#listTeam option[value=" + parent.getId() + "]").text());
	}

	@Test
	void givenFormerDrivers_whenGetDrivers_thenOnlyTheOneOfTheActiveSeasonIsMarkedAndSortsByHisTeam() throws Exception {
		// given
		var team = testHelper.createTeam("Test List Former", "Test_DLF");
		var past = testHelper.createSeason("Test_List_Past", 2025, 1);
		var active = testHelper.createSeason("Test_List_Active");
		activate(active);
		var former = testHelper.createDriver("Test_List_Former", "Test List Former");
		var formerInThePast = testHelper.createDriver("Test_List_FormerPast", "Test List Former Past");
		var current = testHelper.createDriver("Test_List_Current", "Test List Current");
		testHelper.createSeasonDriver(active, former, team).setInRoster(false);
		testHelper.createSeasonDriver(past, formerInThePast, team).setInRoster(false);
		testHelper.createSeasonDriver(active, formerInThePast, team);
		testHelper.createSeasonDriver(active, current, team);

		// when
		var page = Jsoup.parse(mockMvc.perform(get("/admin/drivers")).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString());

		// then
		var cell = teamsCell(page, former);
		assertEquals("No longer active in " + active.getDisplayLabel(), cell.select(".badge").text());
		assertEquals("Test_DLF", cell.attr("data-sort-value"));
		assertEquals("Test_DLF", teamsCell(page, formerInThePast).text());
		assertEquals("Test_DLF", teamsCell(page, current).text());
	}

	private static Element teamsCell(Document page, Driver driver) {
		return page.selectFirst(".driver-row:has(a[href=/admin/drivers/" + driver.getId() + "])").child(2);
	}

	@Test
	void givenTransferredDriver_whenGetDrivers_thenTheFormerTeamIsListedButAGuestTeamIsNot() throws Exception {
		// given
		var fixture = testHelper.createFullSeasonFixture("Test_DT");
		var current = testHelper.createTeam("Test DT Current", "Test_DTC");
		var driver = testHelper.createDriver("Test_DT_Driver", "Test DT Driver");
		testHelper.createSeasonDriver(fixture.season(), driver, current);
		lineupRepository.save(new RaceLineup(fixture.race(), driver, fixture.homeTeam()));
		var guest = testHelper.createDriver("Test_DT_Guest", "Test DT Guest");
		lineupRepository.saveAndFlush(new RaceLineup(fixture.race(), guest, fixture.awayTeam(), true));

		// when
		var page = Jsoup.parse(mockMvc.perform(get("/admin/drivers")).andReturn().getResponse().getContentAsString());

		// then
		assertEquals("Test_DTC, " + fixture.homeTeam().getShortName(),
				page.select(".driver-row:has(strong:containsOwn(Test_DT_Driver)) td").get(2).text());
		assertEquals("", page.select(".driver-row:has(strong:containsOwn(Test_DT_Guest)) td").get(2).text());
	}

	@Test
	void givenSimilarDrivers_whenGetDuplicates_thenBothMergeDirectionsLeadToThePreview() throws Exception {
		// given
		var older = testHelper.createDriver("Test_Dup_Falconer", "Test_Dup_Falconer");
		var newer = testHelper.createDriver("Test_Dup_Falconer77", "Test_Dup_Falconer77");

		// when
		var html = mockMvc.perform(get("/admin/drivers/duplicates")).andExpect(status().isOk())
				.andExpect(view().name("admin/driver-duplicates"))
				.andReturn().getResponse().getContentAsString();

		// then
		var pair = Jsoup.parse(html).select("[data-testid=duplicate-pair]:contains(Test_Dup_Falconer77)");
		assertEquals(1, pair.size());
		assertEquals(Set.of("/admin/drivers/" + older.getId() + "/merge/preview", "/admin/drivers/" + newer.getId() + "/merge/preview"),
				new HashSet<>(pair.select("form").eachAttr("action")));
		mockMvc.perform(post("/admin/drivers/{id}/merge/preview", older.getId()).param("targetId", newer.getId().toString()))
				.andExpect(status().isOk());
		assertTrue(driverRepository.existsById(older.getId()));
	}

	@Test
	void whenGetNewDriverForm_thenReturnsDriverForm() throws Exception {
		// when
		mockMvc.perform(get("/admin/drivers/new"))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/driver-form"))
				.andExpect(model().attributeExists("driverForm"));
	}

    @Test
    void givenBlankDriverIdentity_whenSave_thenFieldErrorsRemainVisible() throws Exception {
        mockMvc.perform(post("/admin/drivers/save").param("psnId", "").param("nickname", ""))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrors("driverForm", "psnId", "nickname"))
                .andExpect(content().string(containsString("id=\"psnId-error\"")))
                .andExpect(content().string(containsString("id=\"nickname-error\"")))
                .andExpect(content().string(containsString("aria-invalid=\"true\"")));
    }

	@Test
	void givenValidDriverForm_whenSaveDriver_thenRedirectsAndPersists() throws Exception {
		// when
		mockMvc.perform(post("/admin/drivers/save")
						.param("psnId", "mockmvc_driver")
						.param("nickname", "MockMvc Driver")
						.param("active", "true"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/drivers"));

		// then
		var saved = driverRepository.findByPsnId("mockmvc_driver");
		assertTrue(saved.isPresent());
		assertEquals("MockMvc Driver", saved.get().getNickname());
	}

	@Test
	void givenExistingDriver_whenGetDriverDetail_thenReturnsDetailView() throws Exception {
		// given
		var driver = driverRepository.save(new Driver("detail_test_psn", "Detail Tester"));

		// when
		mockMvc.perform(get("/admin/drivers/" + driver.getId()))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/driver-detail"))
				.andExpect(model().attributeExists("driver"));
	}

	@Test
	void givenExistingDriver_whenGetEditForm_thenReturnsDriverForm() throws Exception {
		// given
		var driver = driverRepository.save(new Driver("edit_test_psn", "Edit Tester"));

		// when
		mockMvc.perform(get("/admin/drivers/" + driver.getId() + "/edit"))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/driver-form"))
				.andExpect(model().attributeExists("driverForm", "seasonRows", "seasons", "teams"))
				.andExpect(content().string(containsString("entity-editor-actions")))
				.andExpect(content().string(containsString("driver-aliases.js")))
				.andExpect(content().string(containsString("<legend>Identity</legend>")));
	}

	@Test
	void givenExistingDriver_whenSaveUpdatedDriver_thenRedirectsAndUpdates() throws Exception {
		// given
		var driver = driverRepository.save(new Driver("update_test_psn", "Original Name"));

		// when
		mockMvc.perform(post("/admin/drivers/save")
						.param("id", driver.getId().toString())
						.param("psnId", "update_test_psn")
						.param("nickname", "Updated Name")
						.param("active", "true"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/drivers"));

		// then
		var updated = driverRepository.findById(driver.getId()).orElseThrow();
		assertEquals("Updated Name", updated.getNickname());
	}

	@Test
	void givenDriverAndSeasonAndTeam_whenAssignDriver_thenRedirectsWithSuccess() throws Exception {
		// given
		var season = testHelper.createSeason("Assign Driver Season");
		var team = testHelper.createTeam("Assign Team", "ASG");
		var driver = driverRepository.save(new Driver("assign_test_psn", "Assign Driver"));

		// when
		mockMvc.perform(post("/admin/drivers/" + driver.getId() + "/assign")
						.param("seasonId", season.getId().toString())
						.param("teamId", team.getId().toString()))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/drivers/" + driver.getId() + "/edit"))
				.andExpect(flash().attributeExists("successMessage"));
	}

	@Test
	void givenDriverOfAnotherTeam_whenAssignedWithoutConfirmation_thenTheDriverPageShowsTheRefusal() throws Exception {
		// given
		var season = testHelper.createSeason("Move Driver Season");
		var team = testHelper.createTeam("Move Team", "Test_MVT");
		var driver = driverRepository.save(new Driver("move_test_psn", "Move Driver"));
		testHelper.createSeasonDriver(season, driver, testHelper.createTeam("Move Old Team", "Test_MVO"));
		var page = "/admin/drivers/" + driver.getId() + "/edit";

		// when / then
		mockMvc.perform(post("/admin/drivers/" + driver.getId() + "/assign")
						.param("seasonId", season.getId().toString())
						.param("teamId", team.getId().toString()))
				.andExpect(redirectedUrl(page))
				.andExpect(flash().attribute("errorMessage", "Confirm that move_test_psn moves from Test_MVO to Test_MVT"));
		mockMvc.perform(get(page).flashAttr("errorMessage", "Confirm that move_test_psn moves from Test_MVO to Test_MVT"))
				.andExpect(content().string(containsString("Confirm that move_test_psn moves from Test_MVO to Test_MVT")));

		// when / then
		mockMvc.perform(post("/admin/drivers/" + driver.getId() + "/assign")
						.param("seasonId", season.getId().toString())
						.param("teamId", team.getId().toString())
						.param("moveConfirmed", "true"))
				.andExpect(redirectedUrl(page))
				.andExpect(flash().attribute("successMessage", "move_test_psn assigned to Test_MVT in Move Driver Season"));
	}

	@Test
	void givenARefusedAssignment_whenThePageReopens_thenSeasonAndTeamStaySelectedAndTheConfirmationUnchecked() throws Exception {
		// given
		var season = testHelper.createSeason("Refused Move Season");
		var old = testHelper.createTeam("Test Refused Old", "Test_RFO");
		var team = testHelper.createTeam("Test Refused New", "Test_RFN");
		var driver = driverRepository.save(new Driver("refused_move_psn", "Refused Move"));
		testHelper.createSeasonDriver(season, driver, old);

		// when
		var flash = mockMvc.perform(post("/admin/drivers/" + driver.getId() + "/assign")
						.param("seasonId", season.getId().toString())
						.param("teamId", team.getId().toString()))
				.andReturn().getFlashMap();
		var page = Jsoup.parse(mockMvc.perform(get("/admin/drivers/" + driver.getId() + "/edit").flashAttrs(flash))
				.andReturn().getResponse().getContentAsString());

		// then
		assertEquals(season.getId().toString(), page.selectFirst("#seasonId option[selected]").val());
		assertEquals(team.getId().toString(), page.selectFirst("#teamId option[selected]").val());
		assertFalse(page.selectFirst("#moveConfirmed").hasAttr("checked"));
	}

	@Test
	void givenDriver_whenGetEditForm_thenTheMoveConfirmationIsLabelledAndUnchecked() throws Exception {
		// given
		var driver = driverRepository.save(new Driver("move_form_psn", "Move Form"));

		// when
		var page = Jsoup.parse(mockMvc.perform(get("/admin/drivers/" + driver.getId() + "/edit"))
				.andReturn().getResponse().getContentAsString());

		// then
		var box = page.selectFirst("form[action$=/assign] input[type=checkbox][name=moveConfirmed][value=true]");
		assertNotNull(box);
		assertFalse(box.hasAttr("checked"));
		assertEquals("Move the driver if he is registered for another organisation. Both teams and the driver agreed.",
				page.selectFirst("label[for=" + box.id() + "]").text());
	}

	@Test
	void givenDriverWithAliases_whenGetEditForm_thenFormContainsAliases() throws Exception {
		// given
		var driver = driverRepository.save(new Driver("alias_edit_psn", "Alias Tester"));
		driver.addAlias("OldPsn_1");
		driver.addAlias("OldPsn_2");
		driverRepository.save(driver);

		// when
		mockMvc.perform(get("/admin/drivers/" + driver.getId() + "/edit"))
				// then
				.andExpect(status().isOk())
				.andExpect(model().attributeExists("driverForm"))
				.andExpect(result -> {
					var form = (org.ctc.admin.dto.DriverForm) result.getModelAndView().getModel().get("driverForm");
					assertEquals(2, form.getAliases().size());
					assertTrue(form.getAliases().contains("OldPsn_1"));
					assertTrue(form.getAliases().contains("OldPsn_2"));
				});
	}

	@Test
	void givenValidAliases_whenSaveDriver_thenAliasesPersisted() throws Exception {
		// given
		var driver = driverRepository.save(new Driver("alias_save_psn", "Alias Save"));

		// when
		mockMvc.perform(post("/admin/drivers/save")
						.param("id", driver.getId().toString())
						.param("psnId", "alias_save_psn")
						.param("nickname", "Alias Save")
						.param("active", "true")
						.param("aliases[0]", "PreviousPsn1")
						.param("aliases[1]", "PreviousPsn2"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/drivers"));

		// then
		var updated = driverRepository.findById(driver.getId()).orElseThrow();
		assertEquals(2, updated.getAliases().size());
	}

	@Test
	void givenConflictingAlias_whenSaveDriver_thenReturnsFormWithError() throws Exception {
		// given
		driverRepository.save(new Driver("existing_psn", "Existing Driver"));
		var driver = driverRepository.save(new Driver("conflict_test_psn", "Conflict Tester"));

		// when
		mockMvc.perform(post("/admin/drivers/save")
						.param("id", driver.getId().toString())
						.param("psnId", "conflict_test_psn")
						.param("nickname", "Conflict Tester")
						.param("active", "true")
						.param("aliases[0]", "existing_psn"))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/driver-form"))
				.andExpect(model().attributeHasErrors("driverForm"))
				.andExpect(model().attributeExists("seasonRows", "seasons", "teams"));
	}

	@Test
	void givenExistingDriver_whenDeleteDriver_thenRedirectsAndRemoves() throws Exception {
		// given
		var driver = driverRepository.save(new Driver("delete_driver", "Delete Driver"));

		// when
		mockMvc.perform(post("/admin/drivers/" + driver.getId() + "/delete"))
				.andExpect(status().is3xxRedirection());

		// then
		assertFalse(driverRepository.findById(driver.getId()).isPresent());
	}

	@Test
	void givenExistingDriver_whenGetMergeForm_thenReturnsMergeView() throws Exception {
		// given
		var driver = driverRepository.save(new Driver("merge_source_psn", "Merge Source"));

		// when
		mockMvc.perform(get("/admin/drivers/" + driver.getId() + "/merge"))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/driver-merge"))
				.andExpect(model().attributeExists("source", "allDrivers"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void givenTwoDrivers_whenGetMergeForm_thenSourceExcludedFromDropdown() throws Exception {
		// given
		var source = driverRepository.save(new Driver("merge_excl_src", "Source"));
		var target = driverRepository.save(new Driver("merge_excl_tgt", "Target"));

		// when
		mockMvc.perform(get("/admin/drivers/" + source.getId() + "/merge"))
				// then
				.andExpect(status().isOk())
				.andExpect(result -> {
					var allDrivers = (List<Driver>) result.getModelAndView().getModel().get("allDrivers");
					var ids = allDrivers.stream().map(Driver::getId).toList();
					assertFalse(ids.contains(source.getId()), "Source driver should be excluded from dropdown");
					assertTrue(ids.contains(target.getId()), "Target driver should be in dropdown");
				});
	}

	@Test
	void givenTwoDrivers_whenPostPreview_thenReturnsPreviewState() throws Exception {
		// given
		var source = driverRepository.save(new Driver("merge_prev_src", "Preview Source"));
		var target = driverRepository.save(new Driver("merge_prev_tgt", "Preview Target"));

		// when
		mockMvc.perform(post("/admin/drivers/" + source.getId() + "/merge/preview")
						.param("targetId", target.getId().toString()))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/driver-merge"))
				.andExpect(model().attributeExists("source", "target", "preview"));
	}

	@Test
	void givenTwoDrivers_whenConfirmMerge_thenRedirectsToTarget() throws Exception {
		// given
		var source = driverRepository.save(new Driver("merge_exec_src", "Exec Source"));
		var target = driverRepository.save(new Driver("merge_exec_tgt", "Exec Target"));

		// when
		mockMvc.perform(post("/admin/drivers/" + source.getId() + "/merge")
						.param("targetId", target.getId().toString()))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/drivers/" + target.getId()))
				.andExpect(flash().attributeExists("successMessage"));
	}

	@Test
	void givenTwoDrivers_whenConfirmMerge_thenSourceDriverDeleted() throws Exception {
		// given
		var source = driverRepository.save(new Driver("merge_del_src", "Del Source"));
		var target = driverRepository.save(new Driver("merge_del_tgt", "Del Target"));

		// when
		mockMvc.perform(post("/admin/drivers/" + source.getId() + "/merge")
				.param("targetId", target.getId().toString()));

		// then
		assertFalse(driverRepository.findById(source.getId()).isPresent(), "Source driver should be deleted");
		assertTrue(driverRepository.findById(target.getId()).isPresent(), "Target driver should still exist");
	}

	@Test
	void givenDriver_whenPreviewMergeWithSelf_thenRedirectsToMergeFormWithError() throws Exception {
		// given
		var source = driverRepository.save(new Driver("merge_self_err", "Self Merge Error"));

		// when
		mockMvc.perform(post("/admin/drivers/" + source.getId() + "/merge/preview")
						.param("targetId", source.getId().toString()))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/drivers/" + source.getId() + "/merge"))
				.andExpect(flash().attributeExists("errorMessage"));
	}

	@Test
	void givenDriver_whenPreviewMergeWithNonExistentTarget_thenRedirectsToMergeFormWithError() throws Exception {
		// given
		var source = driverRepository.save(new Driver("merge_missing_tgt", "Missing Target Test"));
		var nonExistentId = UUID.randomUUID();

		// when
		mockMvc.perform(post("/admin/drivers/" + source.getId() + "/merge/preview")
						.param("targetId", nonExistentId.toString()))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/drivers/" + source.getId() + "/merge"))
				.andExpect(flash().attributeExists("errorMessage"));
	}

	@Test
	void givenTakenPsnId_whenSavingNewDriver_thenFormKeepsInputWithFieldError() throws Exception {
		// given
		driverRepository.saveAndFlush(new Driver("Test_Taken_Psn", "Taken"));

		// when / then
		mockMvc.perform(post("/admin/drivers/save")
						.param("psnId", " test_taken_psn")
						.param("nickname", "Second Taken"))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/driver-form"))
				.andExpect(model().attributeHasFieldErrors("driverForm", "psnId"))
				.andExpect(content().string(containsString("is already used by Test_Taken_Psn")))
				.andExpect(content().string(containsString("Second Taken")));
	}

	@Test
	void givenPsnIdOfAnotherDriversAlias_whenRenaming_thenFieldError() throws Exception {
		// given
		var other = new Driver("Test_Alias_Owner", "Owner");
		other.addAlias("Test_Owned_Alias");
		driverRepository.saveAndFlush(other);
		var driver = driverRepository.saveAndFlush(new Driver("Test_Renamed_Psn", "Renamed"));

		// when / then
		mockMvc.perform(post("/admin/drivers/save")
						.param("id", driver.getId().toString())
						.param("psnId", "Test_Owned_Alias")
						.param("nickname", "Renamed"))
				.andExpect(status().isOk())
				.andExpect(model().attributeHasFieldErrors("driverForm", "psnId"));
	}

	@Test
	void givenRename_whenKeepingTheOldPsnIdAsAlias_thenBothAreSaved() throws Exception {
		// given
		var driver = driverRepository.saveAndFlush(new Driver("Test_Old_Psn", "Renamed"));

		// when
		mockMvc.perform(post("/admin/drivers/save")
						.param("id", driver.getId().toString())
						.param("psnId", "Test_New_Psn")
						.param("nickname", "Renamed")
						.param("aliases[0]", "Test_Old_Psn"))
				.andExpect(status().is3xxRedirection());

		// then
		var saved = driverRepository.findById(driver.getId()).orElseThrow();
		assertEquals("Test_New_Psn", saved.getPsnId());
		assertEquals(List.of("Test_Old_Psn"), saved.getAliases().stream().map(org.ctc.domain.model.PsnAlias::getAlias).toList());
	}

	@Test
	void givenPaddedAliasOfAnotherPsnId_whenSaving_thenAliasRejected() throws Exception {
		// given
		driverRepository.saveAndFlush(new Driver("Test_Padded_Psn", "Padded"));

		// when / then
		mockMvc.perform(post("/admin/drivers/save")
						.param("psnId", "Test_Padding_Driver")
						.param("nickname", "Padding")
						.param("aliases[0]", " Test_Padded_Psn "))
				.andExpect(status().isOk())
				.andExpect(model().attributeHasFieldErrors("driverForm", "aliases"));
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = {
			"false | DEREGISTER | He leaves the roster and is free for other teams.",
			"true | DEACTIVATE | He stays registered, because he has results, and is no longer active."})
	void givenARegistrationInTheActiveSeason_whenGetEditForm_thenItsRowNamesTheEffectOfTheRemoval(
			boolean raced, String effect, String consequence) throws Exception {
		// given
		var fixture = testHelper.createFullSeasonFixture("Test_RE");
		activate(fixture.season());
		var driver = testHelper.createDriver("Test_Roster_Effect", "Roster Effect");
		testHelper.createSeasonDriver(fixture.season(), driver, fixture.homeTeam());
		if (raced) resultRepository.save(new RaceResult(fixture.race(), driver, 1, 1, false));

		// when
		var page = editPage(driver);

		// then
		var form = page.selectFirst("form[action$=/remove-from-season]");
		assertEquals(fixture.season().getId().toString(), form.selectFirst("input[name=seasonId]").val());
		assertEquals(effect, form.selectFirst("input[name=shown]").val());
		assertEquals("Remove Test_Roster_Effect from " + fixture.season().getDisplayLabel() + "? " + consequence + " Check his Discord role by hand.", form.attr("data-confirm"));
		assertEquals("Remove from season", form.selectFirst("button").text());
		assertTrue(page.select("form[action$=/bring-back]").isEmpty());
		assertFalse(page.text().contains("No longer active"));
	}

	@Test
	void givenARegistrationInAnotherSeason_whenGetEditForm_thenItsRowOffersNoRemoval() throws Exception {
		// given
		var fixture = testHelper.createFullSeasonFixture("Test_RO");
		var driver = testHelper.createDriver("Test_Roster_Other", "Roster Other");
		testHelper.createSeasonDriver(fixture.season(), driver, fixture.homeTeam());

		// when
		var page = editPage(driver);

		// then
		assertEquals(1, page.select("#driver-assignments tbody tr").size());
		assertTrue(page.select("form[action$=/remove-from-season]").isEmpty());
	}

	@Test
	void givenAFormerDriver_whenGetEditFormAndDetail_thenTheSeasonRowShowsTheStateAndOnlyTheFormBringsHimBack() throws Exception {
		// given
		var fixture = testHelper.createFullSeasonFixture("Test_RX");
		var driver = testHelper.createDriver("Test_Roster_Former", "Roster Former");
		testHelper.createSeasonDriver(fixture.season(), driver, fixture.homeTeam()).setInRoster(false);
		entityManager.flush();
		entityManager.clear();

		// when
		var edit = editPage(driver);
		var detail = Jsoup.parse(mockMvc.perform(get("/admin/drivers/{id}", driver.getId()))
				.andReturn().getResponse().getContentAsString());

		// then
		assertEquals("No longer active", edit.select("#driver-assignments tbody tr .badge").text());
		assertEquals("Bring back", edit.select("form[action$=/bring-back] button").text());
		assertEquals(fixture.season().getId().toString(), edit.selectFirst("form[action$=/bring-back] input[name=seasonId]").val());
		assertTrue(edit.select("form[action$=/remove-from-season]").isEmpty());
		assertEquals("No longer active", detail.select(".detail-section tbody tr .badge").text());
		assertTrue(detail.select("form[action$=/bring-back]").isEmpty());
	}

	@Test
	void givenADriverWithResults_whenRemovedAndBroughtBack_thenBothReturnToTheEditPageWithTheMessage() throws Exception {
		// given
		var fixture = testHelper.createFullSeasonFixture("Test_RW");
		var driver = testHelper.createDriver("Test_Roster_Return", "Roster Return");
		var registration = testHelper.createSeasonDriver(fixture.season(), driver, fixture.homeTeam());
		resultRepository.save(new RaceResult(fixture.race(), driver, 1, 1, false));
		entityManager.flush();
		var page = "/admin/drivers/" + driver.getId() + "/edit";

		// when / then
		mockMvc.perform(post("/admin/drivers/{id}/remove-from-season", driver.getId())
						.param("seasonId", fixture.season().getId().toString()).param("shown", "DEACTIVATE"))
				.andExpect(redirectedUrl(page))
				.andExpect(flash().attribute("successMessage",
						"Test_Roster_Return is no longer active in " + fixture.season().getDisplayLabel()));
		assertFalse(registration.isInRoster());

		// when / then
		mockMvc.perform(post("/admin/drivers/{id}/bring-back", driver.getId())
						.param("seasonId", fixture.season().getId().toString()))
				.andExpect(redirectedUrl(page))
				.andExpect(flash().attribute("successMessage",
						"Test_Roster_Return is in the roster of " + fixture.homeTeam().getShortName() + " again"));
		assertTrue(registration.isInRoster());
	}

	@Test
	void givenADriverInAnOpenLineup_whenRemoved_thenTheRefusalShowsAndHeStaysRegistered() throws Exception {
		// given
		var fixture = testHelper.createFullSeasonFixture("Test_RL");
		var driver = testHelper.createDriver("Test_Roster_Lineup", "Roster Lineup");
		testHelper.createSeasonDriver(fixture.season(), driver, fixture.homeTeam());
		lineupRepository.save(new RaceLineup(fixture.race(), driver, fixture.homeTeam()));
		entityManager.flush();
		var refusal = "Test_Roster_Lineup is in the lineup of " + fixture.homeTeam().getShortName() + " for "
				+ fixture.matchday().getLabelWithGroup() + ". Take him out there first";

		// when / then
		mockMvc.perform(post("/admin/drivers/{id}/remove-from-season", driver.getId())
						.param("seasonId", fixture.season().getId().toString()).param("shown", "DEREGISTER"))
				.andExpect(redirectedUrl("/admin/drivers/" + driver.getId() + "/edit"))
				.andExpect(flash().attribute("errorMessage", refusal));
		assertTrue(registrationRepository.findBySeasonIdAndDriverId(fixture.season().getId(), driver.getId()).isPresent());
	}

	@Test
	void givenAnUnregisteredDriver_whenBroughtBack_thenTheRefusalShows() throws Exception {
		// given
		var season = testHelper.createSeason("Test Roster Missing");
		var driver = testHelper.createDriver("Test_Roster_Missing", "Roster Missing");
		entityManager.flush();

		// when / then
		mockMvc.perform(post("/admin/drivers/{id}/bring-back", driver.getId()).param("seasonId", season.getId().toString()))
				.andExpect(redirectedUrl("/admin/drivers/" + driver.getId() + "/edit"))
				.andExpect(flash().attribute("errorMessage", "Test_Roster_Missing is not registered in " + season.getDisplayLabel()));
	}

	private void activate(Season season) {
		seasonRepository.findAll().forEach(other -> other.setActive(false));
		entityManager.flush();
		season.setActive(true);
	}

	private Document editPage(Driver driver) throws Exception {
		return Jsoup.parse(mockMvc.perform(get("/admin/drivers/{id}/edit", driver.getId()))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
	}
}
