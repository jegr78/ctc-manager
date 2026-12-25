package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.ctc.CtcManagerApplication;
import org.ctc.TestHelper;
import org.ctc.TestHelper.SeasonFixture;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.AttachmentType;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceAttachment;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.repository.RaceLineupRepository;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(classes = CtcManagerApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class LineupPsnIdIT {

	@Autowired private MockMvc mockMvc;
	@Autowired private TestHelper helper;
	@Autowired private RaceLineupService lineupService;
	@Autowired private RaceService raceService;
	@Autowired private DriverMergeService mergeService;
	@Autowired private DriverTransferService transfers;
	@Autowired private RaceLineupRepository lineups;
	@Autowired private EntityManager entityManager;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private final String current = "Test_New_" + id;
	private final String former = "Test_Old_" + id;
	private SeasonFixture fixture;
	private Race secondLeg;
	private Driver driver;

	@BeforeEach
	void createMatchWithTwoLegs() {
		fixture = helper.createFullSeasonFixture("Test_Psn_" + id);
		secondLeg = helper.createRace(fixture.matchday(), fixture.match());
		driver = helper.createDriver(current, "Test Psn Driver");
		driver.addAlias(former);
		helper.createSeasonDriver(fixture.season(), driver, fixture.homeTeam());
		reload();
	}

	@Test
	void givenNoChoice_whenLineupSaved_thenTheCurrentIdIsShownEvenAfterARename() {
		// given
		save(fixture.race(), Map.of());

		// when
		entityManager.find(Driver.class, driver.getId()).setPsnId("Test_Newest_" + id);
		reload();

		// then
		assertThat(row(fixture.race()).getPsnId()).isNull();
		assertThat(row(fixture.race()).shownPsnId()).isEqualTo("Test_Newest_" + id);
	}

	@Test
	void givenBothLegsHaveALineup_whenAFormerIdIsChosenAndTakenBack_thenEveryLegOfTheMatchFollows() {
		// given
		save(fixture.race(), Map.of());
		save(secondLeg, Map.of());

		// when
		save(fixture.race(), Map.of(driver.getId(), Set.of(former.toLowerCase())));

		// then
		assertThat(List.of(row(fixture.race()).shownPsnId(), row(secondLeg).shownPsnId())).containsOnly(former);

		// when
		save(secondLeg, Map.of(driver.getId(), Set.of("")));

		// then
		assertThat(List.of(row(fixture.race()).shownPsnId(), row(secondLeg).shownPsnId())).containsOnly(current);
	}

	@Test
	void givenAChosenId_whenLineupsAreSavedWithoutOne_thenItStaysAndTheNextLegTakesItOver() {
		// given
		save(fixture.race(), Map.of(driver.getId(), Set.of(former)));

		// when
		save(fixture.race(), Map.of());
		save(secondLeg, Map.of());

		// then
		assertThat(List.of(row(fixture.race()).shownPsnId(), row(secondLeg).shownPsnId())).containsOnly(former);
	}

	@Test
	void givenAnIdOfNobodyOrTwoIds_whenLineupSaved_thenRejected() {
		assertThatThrownBy(() -> save(fixture.race(), Map.of(driver.getId(), Set.of("Test_Unknown"))))
				.isInstanceOf(BusinessRuleException.class).hasMessage("'Test_Unknown' is no PSN ID of " + current);
		assertThatThrownBy(() -> save(fixture.race(), Map.of(driver.getId(), Set.of(former, "Test_Unknown"))))
				.isInstanceOf(BusinessRuleException.class).hasMessage("Choose one PSN ID for " + current);
	}

	@Test
	void givenAWalkoverBlocksTheLineup_whenOnlyThePsnIdChanges_thenItIsSaved() {
		// given
		save(fixture.race(), Map.of());
		var match = entityManager.find(Race.class, fixture.race().getId()).getMatch();
		match.setWalkoverTeam(match.getAwayTeam());
		reload();

		// when
		save(fixture.race(), Map.of(driver.getId(), Set.of(former)));

		// then
		assertThat(row(fixture.race()).shownPsnId()).isEqualTo(former);
		assertThatThrownBy(() -> lineupService.saveLineup(fixture.race().getId(), Map.of(), Map.of(), Map.of(driver.getId(), Set.of(""))))
				.as("a changed lineup stays blocked").isInstanceOf(BusinessRuleException.class);
	}

	@Test
	void givenAFormerIdSubmittedInTheEditor_whenPagesOpen_thenTheMatchShowsItAndTheRankingTheCurrentOne() throws Exception {
		// given
		assertThat(page("/admin/races/" + fixture.race().getId() + "/lineup").select("select[name=psn_" + driver.getId() + "] option").eachText())
				.containsExactly(current + " (current)", former);

		// when
		mockMvc.perform(post("/admin/races/" + fixture.race().getId() + "/lineup")
				.param("driver_" + driver.getId(), fixture.homeTeam().getId().toString())
				.param("psn_" + driver.getId(), former));
		raceService.saveResults(fixture.race().getId(), List.of(new RaceService.RaceResultData(driver.getId(), current, null, 1, 1, true)));
		reload();

		// then
		assertThat(page("/admin/races/" + fixture.race().getId() + "/lineup").select("select[name=psn_" + driver.getId() + "] option[selected]").text())
				.isEqualTo(former);
		assertThat(page("/admin/races/" + fixture.race().getId()).select("#race-results").text()).contains(former).doesNotContain(current);
		assertThat(page("/admin/races/" + fixture.race().getId() + "/results").select(".results-driver-name").text()).isEqualTo(former);
		var resultId = entityManager.find(Race.class, fixture.race().getId()).getResults().getFirst().getId();
		assertThat(page("/admin/races/" + fixture.race().getId() + "/results/" + resultId + "/disqualification").text()).contains(former).doesNotContain(current);
		assertThat(page("/admin/matchdays/" + fixture.matchday().getId()).select("#matchday-lineup").text()).contains(former).doesNotContain(current);
		assertThat(page("/admin/standings?seasonId=" + fixture.season().getId()).text()).contains(current).doesNotContain(former);
	}

	@Test
	void givenAStoredIdThatIsNoAliasAnymore_whenTheEditorOpensAndSaves_thenItIsStillOfferedAndKept() throws Exception {
		// given
		save(fixture.race(), Map.of(driver.getId(), Set.of(former)));
		var managed = entityManager.find(Driver.class, driver.getId());
		managed.removeAlias(managed.getAliases().getFirst());
		reload();

		// when
		var selected = page("/admin/races/" + fixture.race().getId() + "/lineup").select("select[name=psn_" + driver.getId() + "] option[selected]").text();
		save(fixture.race(), Map.of(driver.getId(), Set.of(former)));

		// then
		assertThat(selected).isEqualTo(former);
		assertThat(row(fixture.race()).shownPsnId()).isEqualTo(former);
	}

	@Test
	void givenAChosenId_whenTheDriverIsMerged_thenItStays() {
		// given
		save(fixture.race(), Map.of(driver.getId(), Set.of(former)));
		var target = helper.createDriver("Test_Target_" + id, "Test Target");

		// when
		mergeService.merge(driver.getId(), target.getId());
		reload();

		// then
		assertThat(lineups.findByRaceIdAndDriverId(fixture.race().getId(), target.getId()).orElseThrow().shownPsnId()).isEqualTo(former);
	}

	@Test
	void givenBothMergedDriversInOneRace_whenOnlyTheSourceScored_thenHisChosenIdStays() {
		// given
		save(fixture.race(), Map.of(driver.getId(), Set.of(former)));
		var target = helper.createDriver("Test_Target_" + id, "Test Target");
		lineups.save(new RaceLineup(entityManager.find(Race.class, fixture.race().getId()), target, fixture.awayTeam()));
		raceService.saveResults(fixture.race().getId(), List.of(new RaceService.RaceResultData(driver.getId(), current, null, 1, 1, true)));
		reload();

		// when
		mergeService.merge(driver.getId(), target.getId());
		reload();

		// then
		assertThat(lineups.findByRaceId(fixture.race().getId())).singleElement()
				.satisfies(row -> assertThat(row.shownPsnId()).isEqualTo(former));
	}

	@Test
	void givenAWalkoverAndARowOfAnOutsideTeam_whenOnlyThePsnIdChanges_thenItIsSaved() {
		// given
		save(fixture.race(), Map.of());
		var race = entityManager.find(Race.class, fixture.race().getId());
		var outsider = helper.createDriver("Test_Outside_" + id, "Test Outside");
		lineups.save(new RaceLineup(race, outsider, helper.createTeam("Test Outside " + id, "Test_OUT_" + id)));
		race.getMatch().setWalkoverTeam(race.getMatch().getAwayTeam());
		reload();

		// when
		save(fixture.race(), Map.of(driver.getId(), Set.of(former)));

		// then
		assertThat(row(fixture.race()).shownPsnId()).isEqualTo(former);
		assertThat(lineups.findByRaceId(fixture.race().getId())).as("the leftover row of the outside team is gone").hasSize(1);
	}

	@Test
	void givenTheAliasIsSpelledDifferentlyByNow_whenTheEditorOpens_thenTheStoredIdIsSelected() throws Exception {
		// given
		save(fixture.race(), Map.of(driver.getId(), Set.of(former)));
		entityManager.find(Driver.class, driver.getId()).getAliases().getFirst().setAlias(former.toUpperCase());
		reload();

		// when
		var selected = page("/admin/races/" + fixture.race().getId() + "/lineup").select("select[name=psn_" + driver.getId() + "] option[selected]").eachText();

		// then
		assertThat(selected).containsExactly(former);
	}

	@Test
	void givenAStoredIdSentByTheRosterRow_whenTheDriverBecomesAGuestWithAnotherId_thenTheGuestRowDecides() {
		// given
		save(fixture.race(), Map.of(driver.getId(), Set.of(former)));

		// when
		lineupService.saveLineup(fixture.race().getId(), Map.of(), Map.of(driver.getId(), fixture.awayTeam().getId()),
				Map.of(driver.getId(), Set.of(former, "")));
		reload();

		// then
		assertThat(row(fixture.race()).isGuest()).isTrue();
		assertThat(row(fixture.race()).shownPsnId()).isEqualTo(current);
	}

	@Test
	void givenADriverOutsideTheLineup_whenAnIdIsChosen_thenRejectedInsteadOfIgnored() {
		assertThatThrownBy(() -> lineupService.saveLineup(fixture.race().getId(), Map.of(), Map.of(), Map.of(driver.getId(), Set.of(former))))
				.isInstanceOf(BusinessRuleException.class).hasMessage("Add " + current + " to the lineup to change the PSN ID in this match");
	}

	@Test
	void givenAChosenId_whenTheDriverLeavesTheLineup_thenTheUnchangedIdIsNoObstacle() {
		// given
		save(fixture.race(), Map.of(driver.getId(), Set.of(former)));

		// when
		lineupService.saveLineup(fixture.race().getId(), Map.of(), Map.of(), Map.of(driver.getId(), Set.of(former)));

		// then
		assertThat(lineups.findByRaceId(fixture.race().getId())).isEmpty();
	}

	@Test
	void givenAGraphicOfAnotherLeg_whenTheIdChanges_thenTheMessageNamesTheOutdatedGraphics() throws Exception {
		// given
		var leg = entityManager.find(Race.class, secondLeg.getId());
		leg.getAttachments().add(new RaceAttachment(leg, AttachmentType.FILE, "Results", "/uploads/races/" + leg.getId() + "/results.png"));
		save(fixture.race(), Map.of());

		// when
		var changed = submit(former);
		var unchanged = submit(former);

		// then
		assertThat(changed).startsWith("Lineup saved: 1 drivers assigned. Existing graphics of this match still show the earlier PSN ID.")
				.endsWith("Generate them again on the race page.");
		assertThat(unchanged).isEqualTo("Lineup saved: 1 drivers assigned");
	}

	@Test
	void givenAChosenIdAndNoResults_whenTheResultsEditorOpens_thenItShowsTheChosenId() throws Exception {
		// given
		save(fixture.race(), Map.of(driver.getId(), Set.of(former)));

		// when
		var names = page("/admin/races/" + fixture.race().getId() + "/results").select(".results-driver-name").eachText();

		// then
		assertThat(names).contains(former).doesNotContain(current);
	}

	@Test
	void givenAResultWithoutALineupRow_whenTheRacePageOpens_thenItShowsTheCurrentId() throws Exception {
		// given
		raceService.saveResults(fixture.race().getId(), List.of(new RaceService.RaceResultData(driver.getId(), current, null, 1, 1, true)));
		reload();

		// when
		var results = page("/admin/races/" + fixture.race().getId()).select("#race-results").text();

		// then
		assertThat(results).contains(current);
	}

	@Test
	void givenBothMergedDriversInOneRaceWithoutResults_whenOnlyTheSourceHasAChosenId_thenItStays() {
		// given
		save(fixture.race(), Map.of(driver.getId(), Set.of(former)));
		var target = helper.createDriver("Test_Target_" + id, "Test Target");
		lineups.save(new RaceLineup(entityManager.find(Race.class, fixture.race().getId()), target, fixture.homeTeam()));
		reload();

		// when
		mergeService.merge(driver.getId(), target.getId());
		reload();

		// then
		assertThat(lineups.findByRaceId(fixture.race().getId())).singleElement()
				.satisfies(row -> assertThat(row.shownPsnId()).isEqualTo(former));
	}

	@Test
	void givenAResultWithoutALineupRow_whenTheDriverIsTransferred_thenItsNewRowTakesTheIdOfTheOtherLeg() {
		// given
		save(fixture.race(), Map.of(driver.getId(), Set.of(former)));
		raceService.saveResults(secondLeg.getId(), List.of(new RaceService.RaceResultData(driver.getId(), current, null, 1, 1, true)));
		reload();

		// when
		transfers.keepAttribution(fixture.season().getId(), driver.getId());
		reload();

		// then
		assertThat(row(secondLeg).shownPsnId()).isEqualTo(former);
	}

	private String submit(String psnId) throws Exception {
		var message = mockMvc.perform(post("/admin/races/" + fixture.race().getId() + "/lineup")
				.param("driver_" + driver.getId(), fixture.homeTeam().getId().toString())
				.param("psn_" + driver.getId(), psnId)).andReturn().getFlashMap().get("successMessage");
		reload();
		return (String) message;
	}

	private void save(Race race, Map<UUID, Set<String>> psnIds) {
		lineupService.saveLineup(race.getId(), Map.of(driver.getId(), fixture.homeTeam().getId()), Map.of(), psnIds);
		reload();
	}

	private RaceLineup row(Race race) {
		return lineups.findByRaceIdAndDriverId(race.getId(), driver.getId()).orElseThrow();
	}

	private Document page(String url) throws Exception {
		return Jsoup.parse(mockMvc.perform(get(url)).andReturn().getResponse().getContentAsString());
	}

	private void reload() {
		entityManager.flush();
		entityManager.clear();
	}
}
