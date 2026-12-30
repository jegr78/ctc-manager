package org.ctc.sitegen;

import jakarta.persistence.EntityManager;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.ctc.CtcManagerApplication;
import org.ctc.TestHelper;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.*;
import org.ctc.domain.service.DriverService;
import org.ctc.domain.service.RaceService;
import org.ctc.domain.service.ScoringService;
import org.ctc.domain.service.SeasonPhaseService;
import org.ctc.domain.service.StandingsService;
import org.ctc.domain.service.TeamManagementService;
import org.ctc.sitegen.model.GenerationContext;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.thymeleaf.context.Context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A season scored without lineups, where one driver then moves to a sister team. */
@SpringBootTest(classes = CtcManagerApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class DriverTransferPagesIT {

	@Autowired private MockMvc mockMvc;
	@Autowired private TestHelper testHelper;
	@Autowired private DriverService driverService;
	@Autowired private RaceService raceService;
	@Autowired private ScoringService scoringService;
	@Autowired private TeamManagementService teamManagementService;
	@Autowired private StandingsService standingsService;
	@Autowired private SeasonPhaseService seasonPhaseService;
	@Autowired private SeasonRepository seasonRepository;
	@Autowired private SeasonTeamRepository seasonTeamRepository;
	@Autowired private SeasonDriverRepository seasonDriverRepository;
	@Autowired private TeamRepository teamRepository;
	@Autowired private PhaseTeamRepository phaseTeamRepository;
	@Autowired private RaceRepository raceRepository;
	@Autowired private RaceLineupRepository raceLineupRepository;
	@Autowired private RaceResultRepository raceResultRepository;
	@Autowired private EntityManager entityManager;
	@TempDir Path out;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private Season season;
	private Team home;
	private Team away;
	private Team third;
	private Driver moved;
	private Driver teammate;
	private Driver laterTeammate;
	private Driver rival;
	private UUID firstRace;
	private UUID secondRace;

	@BeforeEach
	void scoreTwoRacesWithoutLineups() {
		season = testHelper.createSeason("Test_TransferPages_" + id);
		home = testHelper.createTeam("Test Transfer Pages Home " + id, "Test_TPH_" + id);
		away = testHelper.createTeam("Test Transfer Pages Away " + id, "Test_TPA_" + id);
		third = testHelper.createTeam("Test Transfer Pages Third " + id, "Test_TPT_" + id);
		season.addTeam(third);
		season.addTeam(home);
		season.addTeam(away);
		season = seasonRepository.save(season);
		var regular = seasonPhaseService.findRegularPhase(season.getId());
		phaseTeamRepository.save(new PhaseTeam(regular, home));
		phaseTeamRepository.save(new PhaseTeam(regular, away));
		moved = driver("M", home);
		teammate = driver("T", home);
		laterTeammate = driver("L", home);
		rival = driver("R", away);
		firstRace = race(1);
		secondRace = race(2);
		entityManager.flush();
		entityManager.clear();
		results(firstRace, moved, rival, teammate);
		results(secondRace, laterTeammate, rival);
	}

	@Test
	void givenATransferredDriver_whenTheLineupEditorIsSavedUnchanged_thenTheRaceKeepsItsTotals() throws Exception {
		// given
		var before = totals(firstRace);
		moveToSisterTeam();
		entityManager.flush();
		entityManager.clear();

		// when
		var form = Jsoup.parse(mockMvc.perform(get("/admin/races/" + firstRace + "/lineup")).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString());
		var offered = offeredTeams(form, moved);
		var submission = post("/admin/races/" + firstRace + "/lineup");
		checked(form).forEach(submission::param);
		mockMvc.perform(submission).andExpect(status().is3xxRedirection());

		// then
		assertThat(offered).as("the moved driver is offered once, under the team he scored for")
				.containsExactly(home.getId().toString());
		entityManager.flush();
		entityManager.clear();
		assertThat(totals(firstRace)).as("race totals after the save").isEqualTo(before);
	}

	@Test
	void givenAnUncheckedScorer_whenTheEditorIsReopened_thenHeCanBeSelectedForHisOldTeamAgain() throws Exception {
		// given
		var before = totals(firstRace);
		moveToSisterTeam();
		reload();
		var reduced = checked(editor());
		reduced.remove("driver_" + moved.getId());
		save(reduced);

		// when
		var form = editor();
		var offered = offeredTeams(form, moved);
		var restored = checked(form);
		restored.put("driver_" + moved.getId(), home.getId().toString());
		save(restored);

		// then
		assertThat(offered).as("a scorer without a lineup row can be selected for both teams")
				.containsExactly(home.getId().toString(), away.getId().toString());
		assertThat(checked(form)).as("nobody is preselected").doesNotContainKey("driver_" + moved.getId());
		assertThat(totals(firstRace)).as("race totals after the repair").isEqualTo(before);
	}

	@Test
	void givenAScorerSelectedForBothTeams_whenTheLineupIsSaved_thenRejectedAndNothingChanges() throws Exception {
		// given
		var before = totals(firstRace);

		// when
		mockMvc.perform(post("/admin/races/" + firstRace + "/lineup")
						.param("driver_" + moved.getId(), home.getId().toString(), away.getId().toString()))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attribute("errorMessage", "Select each driver for one team only"));

		// then
		reload();
		assertThat(raceLineupRepository.findByRaceId(firstRace)).as("lineup rows").isEmpty();
		assertThat(totals(firstRace)).as("race totals").isEqualTo(before);
	}

	@Test
	void givenARowOfATeamOutsideTheRace_whenTheEditorIsSaved_thenItIsNamedAndKeptUntilATeamIsChosen() throws Exception {
		// given
		var stored = driver("X", home);
		results(firstRace, moved, rival, teammate, stored);
		raceLineupRepository.saveAndFlush(new RaceLineup(raceRepository.findById(firstRace).orElseThrow(), stored, third));
		reload();

		// when
		var form = editor();
		save(checked(form));

		// then
		assertThat(form.select("[data-testid=lineup-foreign-rows] li").eachText()).as("stored teams outside this race")
				.containsExactly(stored.getPsnId() + " is stored for " + third.getShortName());
		assertThat(form.select("input[name=driver_" + stored.getId() + "][checked]")).as("no other team is shown as his").isEmpty();
		assertThat(raceLineupRepository.findByRaceIdAndDriverId(firstRace, stored.getId())).get()
				.satisfies(row -> assertThat(row.getTeam().getId()).as("the stored team stays").isEqualTo(third.getId()));

		// when
		save(Map.of("driver_" + stored.getId(), home.getId().toString()));

		// then
		assertThat(raceLineupRepository.findByRaceIdAndDriverId(firstRace, stored.getId())).get()
				.satisfies(row -> assertThat(row.getTeam().getId()).as("the chosen team replaces it").isEqualTo(home.getId()));
	}

	@Test
	void givenALeftoverRowWithoutResult_whenTheEditorIsSaved_thenItIsCleared() throws Exception {
		// given
		var leftover = driver("X", home);
		raceLineupRepository.saveAndFlush(new RaceLineup(raceRepository.findById(firstRace).orElseThrow(), leftover, third));
		reload();

		// when
		var form = editor();
		save(checked(form));

		// then
		assertThat(form.select("[data-testid=lineup-foreign-rows]")).as("a row without a result needs no notice").isEmpty();
		assertThat(raceLineupRepository.findByRaceIdAndDriverId(firstRace, leftover.getId()))
				.as("the row left over from an earlier pairing").isEmpty();
	}

	@Test
	void givenAScoredGuest_whenTheEditorIsOpened_thenOnlyHisGuestRowOffersHim() throws Exception {
		// given
		var guest = scoredGuest();

		// when
		var form = editor();

		// then
		assertThat(form.select("input[name=guest_" + guest.getId() + "]").eachAttr("value")).as("guest row")
				.containsExactly(home.getId().toString());
		assertThat(form.select("[name=driver_" + guest.getId() + "]")).as("roster entries of a guest").isEmpty();
	}

	@Test
	void givenAScoredGuest_whenHeIsSavedAsRosterDriver_thenHisResultAndTheTotalsStay() throws Exception {
		// given
		var guest = scoredGuest();
		var before = totals(firstRace);

		// when
		save(Map.of("driver_" + guest.getId(), home.getId().toString()));

		// then
		assertThat(raceResultRepository.findByRaceIdAndDriverId(firstRace, guest.getId())).as("the guest's result").isPresent();
		assertThat(raceLineupRepository.findByRaceIdAndDriverId(firstRace, guest.getId())).get()
				.satisfies(row -> assertThat(row.isGuest()).as("guest flag").isFalse());
		assertThat(totals(firstRace)).as("race totals").isEqualTo(before);
	}

	@Test
	void givenAGuestOfAFormerOpponentWhoScored_whenTheEditorIsSaved_thenHisResultAndRowStayUntilHeIsSelected() throws Exception {
		// given
		var guest = driver("G", third);
		var raceId = race(3);
		reload();
		mockMvc.perform(post("/admin/races/" + raceId + "/lineup").param("guest_" + guest.getId(), away.getId().toString()))
				.andExpect(status().is3xxRedirection());
		reload();
		var matchdayId = raceRepository.findById(raceId).orElseThrow().getMatchday().getId();
		mockMvc.perform(post("/admin/races/save").param("lobbyRulesProfile", "LEGACY").param("startType", "GRID_FALSE_START")
						.param("slipstream", "REAL").param("id", raceId.toString()).param("matchdayId", matchdayId.toString())
						.param("homeTeamId", home.getId().toString()).param("awayTeamId", third.getId().toString()))
				.andExpect(flash().attributeExists("successMessage"));
		reload();
		results(raceId, moved, guest);
		var before = totals(raceId);

		// when
		var form = editor(raceId);
		save(raceId, checked(form));

		// then
		assertThat(raceResultRepository.findByRaceIdAndDriverId(raceId, guest.getId())).as("his result").isPresent();
		assertThat(form.select("[data-testid=lineup-foreign-rows] li").eachText()).as("the stored guest is named")
				.containsExactly(guest.getPsnId() + " is stored for " + away.getShortName());
		assertThat(form.select("[name=driver_" + guest.getId() + "]")).as("he can be selected for a team of this race").isNotEmpty();
		assertThat(raceLineupRepository.findByRaceIdAndDriverId(raceId, guest.getId())).get()
				.satisfies(row -> assertThat(row.getTeam().getId()).as("the stored team").isEqualTo(away.getId()));
		assertThat(totals(raceId)).as("race totals").isEqualTo(before);

		// when
		save(raceId, Map.of("driver_" + guest.getId(), third.getId().toString()));

		// then
		assertThat(raceResultRepository.findByRaceIdAndDriverId(raceId, guest.getId())).as("his result after the selection").isPresent();
		assertThat(raceLineupRepository.findByRaceIdAndDriverId(raceId, guest.getId())).get()
				.satisfies(row -> assertThat(row.getTeam().getId()).as("the selected team").isEqualTo(third.getId()));
	}

	@Test
	void givenAScoredRaceWithoutLineup_whenTheEditorIsOpened_thenEveryEntryNamesTheRegisteredTeam() throws Exception {
		// when
		var rows = editor().select("tr:has(input[name=driver_" + moved.getId() + "])");

		// then
		assertThat(rows.select("[data-testid=lineup-registered-team]").eachText()).as("registered team in both tables")
				.containsExactly(home.getShortName(), home.getShortName());
	}

	@Test
	void givenATransferredDriver_whenHisOldTeamIsShown_thenItsOtherDriversStayOnBothPages() throws Exception {
		// given
		var before = List.of(totals(firstRace), totals(secondRace));

		// when
		moveToSisterTeam();
		entityManager.flush();
		entityManager.clear();

		// then
		var expected = List.of(laterTeammate.getPsnId(), moved.getPsnId(), teammate.getPsnId());
		var admin = teamManagementService.getTeamDetailData(home.getId()).seasonDriverGroups().getFirst().driversByTeam();
		assertThat(admin.values().stream().flatMap(List::stream).map(Driver::getPsnId)).as("drivers on the admin team page")
				.containsExactlyInAnyOrderElementsOf(expected);
		assertThat(publicDrivers()).as("drivers on the public team profile").containsExactlyInAnyOrderElementsOf(expected);
		assertThat(List.of(totals(firstRace), totals(secondRace))).as("race totals").isEqualTo(before);
		assertThat(raceLineupRepository.findByRaceId(firstRace)).as("complete lineup of the scored race")
				.extracting(row -> row.getDriver().getPsnId() + " " + row.getTeam().getShortName())
				.containsExactlyInAnyOrder(moved.getPsnId() + " " + home.getShortName(),
						teammate.getPsnId() + " " + home.getShortName(), rival.getPsnId() + " " + away.getShortName());
	}

	/** Makes the home team and the third team sub-teams of one club and moves the driver between them. */
	private void moveToSisterTeam() {
		var club = testHelper.createTeam("Test Transfer Pages Club " + id, "Test_TPC_" + id);
		for (var sister : List.of(home, third)) teamRepository.findById(sister.getId()).orElseThrow().setParentTeam(club);
		reload();
		driverService.assignToSeason(moved.getId(), season.getId(), third.getId(), false);
	}

	private Driver scoredGuest() {
		var guest = testHelper.createDriver("Test_TP_" + id + "_G", "Test Transfer Pages G");
		raceLineupRepository.saveAndFlush(new RaceLineup(raceRepository.findById(firstRace).orElseThrow(), guest, home, true));
		results(firstRace, moved, rival, teammate, guest);
		return guest;
	}

	private org.jsoup.nodes.Document editor() throws Exception {
		return editor(firstRace);
	}

	private org.jsoup.nodes.Document editor(UUID raceId) throws Exception {
		return Jsoup.parse(mockMvc.perform(get("/admin/races/" + raceId + "/lineup")).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString());
	}

	private static Map<String, String> checked(org.jsoup.nodes.Document form) {
		var values = new java.util.HashMap<String, String>();
		form.select("input[name^=driver_][checked]").forEach(box -> values.put(box.attr("name"), box.attr("value")));
		form.select("select[name^=driver_] option[selected]").forEach(option -> values.put(option.closest("select").attr("name"), option.attr("value")));
		return values;
	}

	/** Every team the editor offers for the driver, from checkboxes and sub-team selections. */
	private static List<String> offeredTeams(org.jsoup.nodes.Document form, Driver driver) {
		return form.select("[name=driver_" + driver.getId() + "]").stream().flatMap(field -> field.is("select")
				? field.select("option:not([value=''])").eachAttr("value").stream() : java.util.stream.Stream.of(field.attr("value"))).toList();
	}

	private void save(Map<String, String> selection) throws Exception {
		save(firstRace, selection);
	}

	private void save(UUID raceId, Map<String, String> selection) throws Exception {
		var submission = post("/admin/races/" + raceId + "/lineup");
		selection.forEach(submission::param);
		mockMvc.perform(submission).andExpect(status().is3xxRedirection());
		reload();
	}

	private void reload() {
		entityManager.flush();
		entityManager.clear();
	}

	private List<String> publicDrivers() throws Exception {
		var writer = mock(TemplateWriter.class);
		var generator = new TeamProfilePageGenerator(writer, teamRepository, raceLineupRepository,
				seasonDriverRepository, raceResultRepository, standingsService, seasonPhaseService, phaseTeamRepository,
				mock(org.ctc.domain.service.TeamStatsService.class));
		generator.generate(new GenerationContext(out, seasonRepository.findById(season.getId()).orElseThrow(), "", "", false),
				new SiteGeneratorService.GenerationResult());
		var pages = ArgumentCaptor.forClass(Context.class);
		verify(writer, atLeastOnce()).write(eq("site/team-profile"), pages.capture(), any(), eq(out), eq(""), eq(""));
		var page = pages.getAllValues().stream().filter(context -> ((Team) context.getVariable("team")).getId().equals(home.getId()))
				.findFirst().orElseThrow();
		return ((List<?>) page.getVariable("drivers")).stream().map(SiteGeneratorService.DriverEntry.class::cast)
				.map(SiteGeneratorService.DriverEntry::psnId).sorted(Comparator.naturalOrder()).toList();
	}

	private Driver driver(String name, Team team) {
		var driver = testHelper.createDriver("Test_TP_" + id + "_" + name, "Test Transfer Pages " + name);
		testHelper.createSeasonDriver(season, driver, team);
		return driver;
	}

	private UUID race(int round) {
		var matchday = testHelper.createMatchdayInRegularPhase(season, "Test_TransferPages MD" + round + " " + id, round);
		return testHelper.createRace(matchday, testHelper.createMatch(matchday, home, away)).getId();
	}

	private void results(UUID raceId, Driver... finishers) {
		var rows = new java.util.ArrayList<RaceService.RaceResultData>();
		for (var driver : finishers) {
			int position = rows.size() + 1;
			rows.add(new RaceService.RaceResultData(driver.getId(), driver.getPsnId(), null, position, position, position == 1));
		}
		raceService.saveResults(raceId, rows);
		entityManager.flush();
		entityManager.clear();
	}

	private List<Integer> totals(UUID raceId) {
		var race = raceRepository.findById(raceId).orElseThrow();
		var scored = scoringService.calculateRaceTotals(race, home.getId());
		return List.of(scored.home().official(), scored.away().official(), race.getMatch().getHomeScore(), race.getMatch().getAwayScore());
	}
}
