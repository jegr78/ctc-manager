package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.ctc.CtcManagerApplication;
import org.ctc.TestHelper;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.lineups.LineupChoice;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.LineupActorKind;
import org.ctc.domain.model.LineupPayload;
import org.ctc.domain.model.LineupSubmission;
import org.ctc.domain.model.LineupSubmissionRevision;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.LineupSubmissionRepository;
import org.ctc.domain.repository.LineupSubmissionRevisionRepository;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

@SpringBootTest(classes = CtcManagerApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class LineupTeamScopeIT {

	@Autowired private MockMvc mockMvc;
	@Autowired private TestHelper helper;
	@Autowired private RaceLineupService lineupService;
	@Autowired private RaceService raceService;
	@Autowired private SeasonManagementService seasonManagement;
	@Autowired private RaceFormDataService raceForms;
	@Autowired private LineupTargetService targets;
	@Autowired private LineupOverlapService overlaps;
	@Autowired private SeasonRepository seasons;
	@Autowired private MatchRepository matches;
	@Autowired private RaceLineupRepository lineups;
	@Autowired private LineupSubmissionRepository submissions;
	@Autowired private LineupSubmissionRevisionRepository revisions;
	@Autowired private EntityManager entityManager;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private Season season;
	private Matchday matchday;
	private Team parent;
	private Team racing;
	private Team sister;
	private Team rival;
	private Driver sisterDriver;
	private Driver rivalDriver;
	private Race race;

	@BeforeEach
	void createSubTeamRace() {
		season = helper.createSeason("Test_Scope_" + id);
		parent = helper.createTeam("Test Scope Org " + id, "Test_SO_" + id);
		racing = helper.createSubTeam("Test Scope One " + id, "Test_S1_" + id, parent);
		sister = helper.createSubTeam("Test Scope Two " + id, "Test_S2_" + id, parent);
		rival = helper.createTeam("Test Scope Rival " + id, "Test_SR_" + id);
		List.of(racing, sister, rival).forEach(season::addTeam);
		season = seasons.save(season);
		sisterDriver = helper.createDriver("Test_Scope_" + id + "_S", "Test Scope Sister");
		rivalDriver = helper.createDriver("Test_Scope_" + id + "_R", "Test Scope Rival");
		helper.createSeasonDriver(season, sisterDriver, sister);
		helper.createSeasonDriver(season, rivalDriver, rival);
		matchday = helper.createMatchday(season, "Test Scope MD " + id, 1);
		race = helper.createRace(matchday, helper.createMatch(matchday, racing, rival));
	}

	@ParameterizedTest
	@ValueSource(strings = {"sister", "sister guest", "parent"})
	void givenASubTeamRace_whenATeamOutsideItIsSaved_thenRejectedWithoutChanges(String kind) {
		// given
		lineupService.saveLineup(race.getId(), Map.of(rivalDriver.getId(), rival.getId()));
		var team = kind.equals("parent") ? parent : sister;
		var assignment = Map.of(sisterDriver.getId(), team.getId());

		// when / then
		assertThatThrownBy(() -> lineupService.saveLineup(race.getId(), kind.endsWith("guest") ? Map.of() : assignment,
				kind.endsWith("guest") ? assignment : Map.of())).as("points of %s would count for the opponent", kind)
				.isInstanceOf(BusinessRuleException.class)
				.hasMessage(team.getShortName() + " does not take part in this race. Select one of its two teams");
		assertThat(lineups.findByRaceId(race.getId())).as("lineup").extracting(row -> row.getDriver().getId())
				.containsExactly(rivalDriver.getId());
	}

	@Test
	void givenADriverOfTheSisterTeam_whenHeRacesForTheHomeTeam_thenTheEditorOffersHimAndHisPointsCountForIt() throws Exception {
		// given
		reload();
		var choices = editor().select("select[name=driver_" + sisterDriver.getId() + "] option[value~=.+]").eachAttr("value");
		assertThat(choices).as("teams the editor offers for him").containsExactly(racing.getId().toString());

		// when
		lineupService.saveLineup(race.getId(), Map.of(sisterDriver.getId(), racing.getId(), rivalDriver.getId(), rival.getId()));
		score();

		// then
		var match = matches.findById(race.getMatch().getId()).orElseThrow();
		assertThat(List.of(match.getHomeScore(), match.getAwayScore())).as("match score").isEqualTo(List.of(25, 19));
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void givenAStoredSisterRowWithAResult_whenTheEditorIsSaved_thenItStaysUntilTheDriverIsSelected(boolean guest) throws Exception {
		// given
		score();
		lineups.save(new RaceLineup(reloadedRace(), sisterDriver, sister, guest));
		reload();
		var page = editor();
		assertThat(page.select("[data-testid=lineup-foreign-rows]").text()).as("named in the editor")
				.contains(sisterDriver.getPsnId() + " is stored for " + sister.getShortName());
		assertThat(page.select("input.guest-driver-id[value]:not([value=''])")).as("no guest row for the sister team").isEmpty();

		// when
		lineupService.saveLineup(race.getId(), Map.of(rivalDriver.getId(), rival.getId()));

		// then
		assertThat(storedTeam()).as("team after an unrelated save").isEqualTo(sister.getId());

		// when
		lineupService.saveLineup(race.getId(), Map.of(sisterDriver.getId(), racing.getId()));

		// then
		assertThat(storedTeam()).as("team after the correction").isEqualTo(racing.getId());
	}

	@Test
	void givenTwoSisterTeamsMeeting_whenTheEditorOpens_thenBothAreOfferedAndAccepted() throws Exception {
		// given
		race = helper.createRace(matchday, helper.createMatch(matchday, racing, sister));
		reload();

		// when
		var choices = editor().select("select[name=driver_" + sisterDriver.getId() + "] option[value~=.+]").eachAttr("value");

		// then
		assertThat(choices).as("both sides").containsExactly(racing.getId().toString(), sister.getId().toString());
		assertThat(lineupService.saveLineup(race.getId(), Map.of(sisterDriver.getId(), sister.getId()))).as("saved rows").isEqualTo(1);
	}

	@Test
	void givenARaceOfTheParentTeam_whenASubTeamIsFielded_thenAccepted() {
		// given
		race = helper.createRace(matchday, helper.createMatch(matchday, parent, rival));
		reload();

		// when
		lineupService.saveLineup(race.getId(), Map.of(sisterDriver.getId(), sister.getId()));

		// then
		assertThat(storedTeam()).as("a sub-team scores for its parent").isEqualTo(sister.getId());
	}

	@Test
	void givenAReplacedTeam_whenTheEditorOpens_thenItOffersTheSuccessorsDriversForTheTeamOfTheRace() throws Exception {
		// given
		lineupService.saveLineup(race.getId(), Map.of(rivalDriver.getId(), rival.getId()));
		var successor = helper.createTeam("Test Scope Successor " + id, "Test_SN_" + id);
		var joined = replace(rival, successor);

		// when
		var choice = editor().selectFirst("input[name=driver_" + joined.getId() + "]");

		// then
		assertThat(choice).as("driver of the successor").isNotNull();
		assertThat(choice.val()).as("rows name the team of the race").isEqualTo(rival.getId().toString());
		assertThat(choice.hasAttr("checked")).isFalse();
		assertThat(editor().select("input[name=driver_" + rivalDriver.getId() + "][checked]").eachAttr("value"))
				.as("stored row").containsExactly(rival.getId().toString());

		// when
		lineupService.saveLineup(race.getId(), Map.of(rivalDriver.getId(), rival.getId(), joined.getId(), UUID.fromString(choice.val())));

		// then
		assertThat(lineups.findByRaceId(race.getId())).extracting(row -> row.getTeam().getId()).containsExactly(rival.getId(), rival.getId());
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void givenAReplacedSubTeam_whenTheEditorOpens_thenItOffersTheSuccessorsDriversForTheRacingSubTeam(boolean registeredForParent) throws Exception {
		// given
		var organisation = helper.createTeam("Test Scope New Org " + id, "Test_SNO_" + id);
		var successor = helper.createSubTeam("Test Scope New Sub " + id, "Test_SNS_" + id, organisation);
		var joined = replace(racing, successor, registeredForParent ? organisation : successor);

		// when
		var choices = editor().select("select[name=driver_" + joined.getId() + "] option[value~=.+]").eachAttr("value");

		// then
		assertThat(choices).containsExactly(racing.getId().toString());
	}

	@Test
	void givenTheSuccessorAsOpponent_whenTheEditorOpens_thenItsDriversAppearOnlyThere() throws Exception {
		// given
		var successor = helper.createTeam("Test Scope Successor " + id, "Test_SN_" + id);
		race = helper.createRace(matchday, helper.createMatch(matchday, rival, successor));
		var joined = replace(rival, successor);

		// when
		var choices = editor().select("input[name=driver_" + joined.getId() + "]").eachAttr("value");

		// then
		assertThat(choices).containsExactly(successor.getId().toString());
	}

	@Test
	void givenAChainOfReplacements_whenTheEditorOpens_thenItOffersTheDriversOfEverySuccessor() throws Exception {
		// given
		var second = helper.createTeam("Test Scope Second " + id, "Test_SN_" + id);
		var third = helper.createTeam("Test Scope Third " + id, "Test_ST_" + id);
		var early = replace(rival, second);
		var late = helper.createDriver("Test_Scope_" + id + "_L", "Test Scope Late");
		seasonManagement.replaceTeam(season.getId(), second.getId(), third.getId(), java.time.LocalDate.of(2026, 2, 1));
		helper.createSeasonDriver(season, late, third);
		reload();

		// when
		var editor = editor();

		// then
		for (var driver : List.of(early, late)) {
			assertThat(editor.select("input[name=driver_" + driver.getId() + "]").eachAttr("value")).as(driver.getPsnId())
					.containsExactly(rival.getId().toString());
		}
	}

	@Test
	void givenAParentReplacedByItsOwnSubTeam_whenBothMeet_thenTheDriversOfTheSubTeamAppearOnce() throws Exception {
		// given
		entityManager.find(Season.class, season.getId()).addTeam(parent);
		race = helper.createRace(matchday, helper.createMatch(matchday, racing, parent));
		var joined = replace(parent, racing);

		// when / then
		assertThat(editor().select("[name=driver_" + joined.getId() + "]")).hasSize(1);
	}

	@Test
	void givenAReplacedHomeTeamWithoutLineup_whenItsSuccessorsDriverScores_thenHisPointsCountForTheHomeTeam() {
		// given
		var opponent = helper.createTeam("Test Scope Opponent " + id, "Test_SQ_" + id);
		var opponentDriver = helper.createDriver("Test_Scope_" + id + "_O", "Test Scope Opponent");
		entityManager.find(Season.class, season.getId()).addTeam(opponent);
		helper.createSeasonDriver(season, opponentDriver, opponent);
		race = helper.createRace(matchday, helper.createMatch(matchday, rival, opponent));
		var joined = replace(rival, helper.createTeam("Test Scope Successor " + id, "Test_SN_" + id));

		// when
		var offered = raceForms.getResultsFormData(race.getId()).data().results();

		// then
		assertThat(offered).extracting(RaceService.RaceResultData::driverId, RaceService.RaceResultData::teamShortName).containsExactlyInAnyOrder(
				tuple(rivalDriver.getId(), rival.getShortName()), tuple(joined.getId(), rival.getShortName()), tuple(opponentDriver.getId(), opponent.getShortName()));

		// when
		var message = raceService.saveResults(race.getId(), List.of(new RaceService.RaceResultData(joined.getId(), joined.getPsnId(), null, 1, 1, true),
				new RaceService.RaceResultData(opponentDriver.getId(), opponentDriver.getPsnId(), null, 2, 2, false)));
		reload();

		// then
		assertThat(message).contains("The lineup now lists").contains(joined.getPsnId()).contains(opponentDriver.getPsnId());
		var match = matches.findById(race.getMatch().getId()).orElseThrow();
		assertThat(List.of(match.getHomeScore(), match.getAwayScore())).as("match score").isEqualTo(List.of(25, 19));
		assertThat(lineups.findByRaceId(race.getId())).extracting(row -> row.getDriver().getId(), row -> row.getTeam().getId())
				.containsExactlyInAnyOrder(tuple(joined.getId(), rival.getId()), tuple(opponentDriver.getId(), opponent.getId()));
	}

	@Test
	void givenAReplacedTeam_whenTheDiscordLineupLoads_thenItOffersTheSuccessorsDriversWithoutAWarning() {
		// given
		var joined = replace(rival, helper.createTeam("Test Scope Successor " + id, "Test_SN_" + id));

		// when / then
		assertThat(targets.choices(reloadedRace(), rival)).extracting(choice -> choice.driverId()).containsExactlyInAnyOrder(rivalDriver.getId(), joined.getId());
		assertThat(overlaps.foreignWarnings(reloadedRace(), rival, List.of(joined.getId(), sisterDriver.getId()))).as("only the driver of a foreign team")
				.singleElement().asString().startsWith(sisterDriver.getPsnId());
	}

	@Test
	void givenAReplacedTeamAgainstItsSuccessor_whenTheDiscordLineupLoads_thenEachSideOffersItsOwnDriversOnly() {
		// given
		var successor = helper.createTeam("Test Scope Successor " + id, "Test_SN_" + id);
		race = helper.createRace(matchday, helper.createMatch(matchday, rival, successor));
		var joined = replace(rival, successor);

		// when / then
		assertThat(targets.choices(reloadedRace(), rival)).as("replaced team").extracting(choice -> choice.driverId()).containsExactly(rivalDriver.getId());
		assertThat(targets.choices(reloadedRace(), successor)).as("successor").extracting(choice -> choice.driverId()).containsExactly(joined.getId());
	}

	@Test
	void givenASisterOfTheReplacedTeamAsOpponent_whenTheDiscordLineupLoads_thenTheSuccessorIsNotOfferedItsOrganisation() {
		// given
		var successor = helper.createTeam("Test Scope Successor " + id, "Test_SN_" + id);
		race = helper.createRace(matchday, helper.createMatch(matchday, successor, sister));
		helper.createSeasonDriver(season, helper.createDriver("Test_Scope_" + id + "_1", "Test Scope One"), racing);
		var joined = replace(racing, successor);

		// when / then
		assertThat(targets.choices(reloadedRace(), successor)).extracting(choice -> choice.driverId()).containsExactly(joined.getId());
	}

	@Test
	void givenASisterTeamAgainstTheSuccessor_whenTheReplacedTeamListsChoices_thenItsLineupStaysHidden() {
		// given
		var replaced = helper.createTeam("Test Scope Replaced " + id, "Test_SP_" + id);
		entityManager.find(Season.class, season.getId()).addTeam(replaced);
		race = helper.createRace(matchday, helper.createMatch(matchday, replaced, rival));
		var secret = submit(helper.createRace(matchday, helper.createMatch(matchday, sister, racing)), sister, "Secret");
		var open = submit(helper.createRace(matchday, helper.createMatch(matchday, sister, rival)), sister, "Open");
		replace(replaced, racing);

		// when
		var choices = targets.choices(reloadedRace(), replaced);

		// then
		assertThat(choices).extracting(LineupChoice::psnId).containsAll(open).doesNotContainAnyElementsOf(secret);
	}

	@Test
	void givenASisterTeamAgainstTheReplacedTeam_whenTheSuccessorListsChoices_thenItsLineupStaysHidden() {
		// given
		var replaced = helper.createTeam("Test Scope Replaced " + id, "Test_SP_" + id);
		entityManager.find(Season.class, season.getId()).addTeam(replaced);
		var secret = submit(helper.createRace(matchday, helper.createMatch(matchday, sister, replaced)), sister, "Secret");
		var open = submit(helper.createRace(matchday, helper.createMatch(matchday, sister, rival)), sister, "Open");
		replace(replaced, racing);

		// when
		var choices = targets.choices(reloadedRace(), racing);

		// then
		assertThat(choices).extracting(LineupChoice::psnId).containsAll(open).doesNotContainAnyElementsOf(secret);
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void givenAReplacementBetweenOrganisations_whenEitherSideListsChoices_thenLineupsAgainstItsSisterTeamStayHidden(boolean successorLists) {
		// given
		var organisation = helper.createTeam("Test Scope Other " + id, "Test_SX_" + id);
		var successor = helper.createSubTeam("Test Scope Other One " + id, "Test_X1_" + id, organisation);
		var successorSister = helper.createSubTeam("Test Scope Other Two " + id, "Test_X2_" + id, organisation);
		var lister = successorLists ? successor : racing;
		var submitter = successorLists ? racing : successorSister;
		var opponent = successorLists ? successorSister : sister;
		race = helper.createRace(matchday, helper.createMatch(matchday, lister, rival));
		var secret = submit(helper.createRace(matchday, helper.createMatch(matchday, submitter, opponent)), submitter, "Secret");
		replace(racing, successor);

		// when
		var choices = targets.choices(reloadedRace(), lister);

		// then
		assertThat(choices).extracting(LineupChoice::psnId).doesNotContainAnyElementsOf(secret);
	}

	/** Submits an unregistered driver and a proposal and returns their PSN IDs. */
	private List<String> submit(Race target, Team team, String name) {
		var unregistered = helper.createDriver("Test_" + name + "_" + id, "Test Scope " + name);
		var proposed = "T_" + name + "_New";
		var submission = new LineupSubmission(target, team);
		int number = submission.submit();
		submissions.save(submission);
		revisions.save(new LineupSubmissionRevision(submission, number,
				new LineupPayload(6, List.of(LineupPayload.Entry.known(unregistered), LineupPayload.Entry.proposal(proposed, null))),
				Instant.EPOCH, LineupActorKind.TEAM, "1", null, UUID.randomUUID()));
		return List.of(unregistered.getPsnId(), proposed);
	}

	private Driver replace(Team replaced, Team successor) {
		return replace(replaced, successor, successor);
	}

	private Driver replace(Team replaced, Team successor, Team registered) {
		var driver = helper.createDriver("Test_Scope_" + id + "_N", "Test Scope New");
		seasonManagement.replaceTeam(season.getId(), replaced.getId(), successor.getId(), java.time.LocalDate.of(2026, 1, 1));
		helper.createSeasonDriver(season, driver, registered);
		reload();
		return driver;
	}

	private Race reloadedRace() {
		return entityManager.find(Race.class, race.getId());
	}

	private UUID storedTeam() {
		reload();
		return lineups.findByRaceIdAndDriverId(race.getId(), sisterDriver.getId()).orElseThrow().getTeam().getId();
	}

	private void score() {
		raceService.saveResults(race.getId(), List.of(
				new RaceService.RaceResultData(sisterDriver.getId(), sisterDriver.getPsnId(), null, 1, 1, true),
				new RaceService.RaceResultData(rivalDriver.getId(), rivalDriver.getPsnId(), null, 2, 2, false)));
		reload();
	}

	private Document editor() throws Exception {
		return Jsoup.parse(mockMvc.perform(get("/admin/races/" + race.getId() + "/lineup")).andReturn().getResponse().getContentAsString());
	}

	private void reload() {
		entityManager.flush();
		entityManager.clear();
	}
}
