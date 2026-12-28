package org.ctc.dataimport;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.ctc.TestHelper;
import org.ctc.admin.service.DataAuditService;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TieBreakRule;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.service.PlayoffService;
import org.ctc.domain.service.RaceService;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Sends only what the pages at /admin/import send: the fields of the entry form, then those of the rendered preview. */
@CtcDevSpringBootContext
@AutoConfigureMockMvc
@WithMockUser
@Tag("integration")
class ImportPageIT {

	private static final String SHEET = "https://docs.google.com/spreadsheets/d/test-import-page";

	@Autowired MockMvc mockMvc;
	@Autowired TestHelper helper;
	@Autowired TransactionTemplate tx;
	@Autowired SeasonRepository seasons;
	@Autowired MatchdayRepository matchdays;
	@Autowired MatchRepository matches;
	@Autowired RaceRepository races;
	@Autowired RaceLineupRepository lineups;
	@Autowired PlayoffMatchupRepository matchups;
	@Autowired PlayoffService playoffs;
	@Autowired RaceService raceService;
	@Autowired DataAuditService audit;
	@MockitoBean GoogleSheetsService sheets;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	Season season;
	Team alpha;
	Team bravo;
	Driver alphaDriver;
	Driver bravoDriver;

	@BeforeEach
	void createSeasonWithTwoTeams() throws Exception {
		alpha = helper.createTeam("Test Page Alpha " + id, "Test_PA_" + id);
		bravo = helper.createTeam("Test Page Bravo " + id, "Test_PB_" + id);
		alphaDriver = helper.createDriver("Test_Page_" + id + "_A", "Test Page Alpha Driver");
		bravoDriver = helper.createDriver("Test_Page_" + id + "_B", "Test Page Bravo Driver");
		season = helper.createSeason("Test_Page_" + id);
		tx.executeWithoutResult(status -> {
			var stored = seasons.findById(season.getId()).orElseThrow();
			stored.addTeam(alpha);
			stored.addTeam(bravo);
			helper.createSeasonDriver(stored, alphaDriver, alpha);
			helper.createSeasonDriver(stored, bravoDriver, bravo);
		});
		when(sheets.isAvailable()).thenReturn(true);
		when(sheets.extractSpreadsheetId(anyString())).thenReturn("test-import-page");
	}

	@AfterEach
	void removeSeason() {
		helper.deleteSeasonCascade(season);
		helper.deleteCreated();
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void givenMatchupWithoutRaces_whenImportedFromTheForm_thenTheScoresEqualThoseOfTheResultsEditor(boolean fromSheet) throws Exception {
		// given
		var matchup = finale(1);
		var card = new Card(bravo, bravoDriver, 1, alpha, alphaDriver, 2);

		// when
		var preview = preview(fromSheet, playoffTarget(matchup), card);
		var message = execute(preview, false, card);

		// then
		assertThat(message).contains("Import successful: 1 races");
		assertThat(preview.select(".import-context").text()).contains("Final: " + alpha.getShortName() + " vs " + bravo.getShortName());
		var leg = onlyLeg(matchup);
		assertThat(leg.day()).as("named like a race added on the matchup page").isEqualTo("Final");
		assertThat(leg.home()).as("the scorecard lists the home team first").isEqualTo(bravo.getId());
		var imported = scores(matchup);
		raceService.saveResults(leg.id(), List.of(editorRow(bravoDriver, bravo, 1), editorRow(alphaDriver, alpha, 2)));
		assertThat(imported).as("team 1 first").isEqualTo(scores(matchup)).containsExactly(19, 25);
		assertThat(findingsOfTheSeason()).isEmpty();
	}

	@Test
	void givenMatchdaysInThePlayoffPhase_whenAnotherMatchupIsImported_thenItGetsAMatchdayOfItsOwn() throws Exception {
		// given
		var matchup = finale(1);
		tx.executeWithoutResult(status -> matchdays.save(new org.ctc.domain.model.Matchday(
				matchups.findById(matchup).orElseThrow().getRound().getPlayoff().getPhase(), "Test other race", 150)));
		var card = new Card(alpha, alphaDriver, 1, bravo, bravoDriver, 2);

		// when
		var message = execute(preview(false, playoffTarget(matchup), card), false, card);

		// then
		assertThat(message).contains("Import successful: 1 races");
		assertThat(onlyLeg(matchup).day()).isEqualTo("Final");
	}

	@Test
	void givenMatchupOverTwoRaces_whenASheetWithTwoTabsIsImported_thenEveryRaceHasItsMatchdayAndTheScoresAddUp() throws Exception {
		// given
		var matchup = finale(2);
		var first = new Card(alpha, alphaDriver, 1, bravo, bravoDriver, 2);
		var second = new Card(bravo, bravoDriver, 2, alpha, alphaDriver, 1);

		// when
		var message = execute(preview(true, playoffTarget(matchup), first, second), false, first, second);

		// then
		assertThat(message).contains("Import successful: 2 races");
		assertThat(legs(matchup)).extracting(Leg::day).containsExactly("Final - Race 1", "Final - Race 2");
		assertThat(legs(matchup)).extracting(Leg::home).containsExactly(alpha.getId(), bravo.getId());
		assertThat(scores(matchup)).containsExactly(50, 38);
		assertThat(findingsOfTheSeason()).isEmpty();
	}

	@Test
	void givenSidesSetByHand_whenImported_thenTheyWinOverTheScorecard() throws Exception {
		// given
		var matchup = finale(1);
		tx.executeWithoutResult(status -> matchups.findById(matchup).orElseThrow().setManualTeam2Home(true));
		var card = new Card(alpha, alphaDriver, 1, bravo, bravoDriver, 2);

		// when
		execute(preview(false, playoffTarget(matchup), card), false, card);

		// then
		assertThat(onlyLeg(matchup).home()).isEqualTo(bravo.getId());
		assertThat(scores(matchup)).containsExactly(25, 19);
	}

	@Test
	void givenMoreScorecardsThanRacesInTheRound_whenImported_thenRejectedWithoutWrites() throws Exception {
		// given
		var matchup = finale(1);
		var card = new Card(alpha, alphaDriver, 1, bravo, bravoDriver, 2);

		// when
		var message = execute(preview(true, playoffTarget(matchup), card, card), false, card, card);

		// then
		assertThat(message).contains("nothing was imported", "This round has 1 race per matchup, but the import has 2 scorecards");
		assertThat(legs(matchup)).isEmpty();
	}

	@Test
	void givenRegularImportWithoutAMatchday_whenPreviewed_thenTheMissingChoiceIsNamed() throws Exception {
		// given
		var card = new Card(alpha, alphaDriver, 1, bravo, bravoDriver, 2);

		// when
		var message = execute(preview(false, new Target(null, null), card), false, card);

		// then
		assertThat(message).contains("nothing was imported", "Select a matchday");
	}

	record Card(Team home, Driver homeDriver, int homePosition, Team away, Driver awayDriver, int awayPosition) {
		String csv() {
			return "Team,PSN ID,Position,Quali,FL\n%s,%s,%d,%d,%b\n%s,%s,%d,%d,%b\n".formatted(
					home.getShortName(), homeDriver.getPsnId(), homePosition, homePosition, homePosition == 1,
					away.getShortName(), awayDriver.getPsnId(), awayPosition, awayPosition, awayPosition == 1);
		}

		List<List<Object>> rows() {
			return List.of(List.of(home.getShortName(), "Position", "Quali", "FL"),
					List.of(homeDriver.getPsnId(), homePosition, homePosition, homePosition == 1), List.of("Overall"),
					List.of(away.getShortName(), "Position", "Quali", "FL"),
					List.of(awayDriver.getPsnId(), awayPosition, awayPosition, awayPosition == 1), List.of("Overall"));
		}
	}

	record Target(UUID matchday, UUID matchup) {
	}

	record Leg(UUID id, String day, UUID home) {
	}

	Target playoffTarget(UUID matchup) {
		return new Target(null, matchup);
	}

	UUID finale(int legs) {
		return tx.execute(status -> {
			var playoff = helper.createPlayoffInPhase(season, "Test Page Playoff " + id, 2);
			var matchup = matchups.findByRoundPlayoffId(playoff.getId()).getFirst();
			matchup.setTeam1(alpha);
			matchup.setTeam2(bravo);
			playoffs.setRoundLegs(matchup.getRound().getId(), legs);
			return matchup.getId();
		});
	}

	Document preview(boolean fromSheet, Target target, Card... cards) throws Exception {
		sheet(cards);
		var request = multipart(fromSheet ? "/admin/import/preview-sheet" : "/admin/import/preview");
		if (fromSheet) request.param("sheetUrl", SHEET);
		else request.file(file(cards[0]));
		request.param("seasonId", season.getId().toString()).param("importType", target.matchup() == null ? "regular" : "playoff");
		if (target.matchday() != null) request.param("matchdayId", target.matchday().toString());
		if (target.matchup() != null) request.param("playoffMatchupId", target.matchup().toString());
		return Jsoup.parse(mockMvc.perform(request.with(csrf())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
	}

	/** Submits the rendered form like a browser and returns the message shown afterwards. */
	String execute(Document preview, boolean confirmed, Card... cards) throws Exception {
		sheet(cards);
		var form = preview.getElementById("import-execute-form");
		var request = multipart(form.attr("action"));
		if (!form.select("input[type=file]").isEmpty()) request.file(file(cards[0]));
		for (var input : form.select("input[name]:not([type=file]):not([type=checkbox])")) request.param(input.attr("name"), input.val());
		if (confirmed) form.select("input[type=checkbox]").forEach(box -> request.param(box.attr("name"), box.val()));
		var flash = mockMvc.perform(request.with(csrf())).andExpect(status().is3xxRedirection()).andReturn().getFlashMap();
		return String.valueOf(flash.containsKey("successMessage") ? flash.get("successMessage") : flash.get("errorMessage"));
	}

	private void sheet(Card... cards) throws Exception {
		var tabs = IntStream.rangeClosed(1, cards.length).mapToObj(number -> "Race " + number).toList();
		when(sheets.getSheetNames(anyString())).thenReturn(tabs);
		when(sheets.filterRaceSheets(any())).thenReturn(tabs);
		for (int i = 0; i < cards.length; i++) {
			when(sheets.readRangeFromSheet(anyString(), eq(tabs.get(i)), anyString())).thenReturn(cards[i].rows());
		}
	}

	private static MockMultipartFile file(Card card) {
		return new MockMultipartFile("file", "results.csv", "text/csv", card.csv().getBytes(StandardCharsets.UTF_8));
	}

	List<Leg> legs(UUID matchup) {
		return tx.execute(status -> TieBreakRule.ordered(races.findByPlayoffMatchupId(matchup)).stream()
				.map(race -> new Leg(race.getId(), race.getMatchday().getLabel(), race.getHomeTeam().getId())).toList());
	}

	private Leg onlyLeg(UUID matchup) {
		var legs = legs(matchup);
		assertThat(legs).hasSize(1);
		return legs.getFirst();
	}

	List<Integer> scores(UUID matchup) {
		var stored = matchups.findById(matchup).orElseThrow();
		return Arrays.asList(stored.getHomeScore(), stored.getAwayScore());
	}

	private static RaceService.RaceResultData editorRow(Driver driver, Team team, int position) {
		return new RaceService.RaceResultData(driver.getId(), driver.getPsnId(), team.getShortName(), position, position, position == 1);
	}

	private List<String> findingsOfTheSeason() {
		return audit.audit().sections().stream().flatMap(section -> section.findings().stream()).map(Object::toString)
				.filter(finding -> finding.contains(id)).toList();
	}
}
