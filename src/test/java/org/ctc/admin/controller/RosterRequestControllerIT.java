package org.ctc.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.ctc.TestHelper;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.RosterRequest;
import org.ctc.domain.model.RosterRequestKind;
import org.ctc.domain.model.RosterRequestStatus;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.RosterRequestRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.service.SeasonManagementService;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

@CtcDevSpringBootContext
@AutoConfigureMockMvc
@Tag("integration")
class RosterRequestControllerIT {

	private static final Instant SENT = Instant.parse("2027-02-01T18:00:00Z");

	@Autowired private MockMvc mvc;
	@Autowired private TestHelper helper;
	@Autowired private TransactionTemplate tx;
	@Autowired private RosterRequestRepository requests;
	@Autowired private SeasonRepository seasons;
	@Autowired private SeasonManagementService seasonService;
	@Autowired private SeasonDriverRepository registrations;
	@Autowired private DriverRepository drivers;
	@Autowired private RaceResultRepository results;

	private final String id = UUID.randomUUID().toString().substring(0, 6);
	private final String newId = "Zyx" + id;
	private final String similarId = "Kestrul" + id;
	private Season season;
	private Team main;
	private Team rival;
	private Driver driver;
	private Driver other;
	private Race race;
	private int sent;

	@BeforeEach
	void createSeasonWithTwoTeams() {
		tx.executeWithoutResult(status -> {
			season = helper.createSeason("Test_Requests_" + id);
			main = helper.createTeam("Test Requests Main " + id, "TQM" + id);
			rival = helper.createTeam("Test Requests Rival " + id, "TQR" + id);
			List.of(main, rival).forEach(season::addTeam);
			season = seasons.saveAndFlush(season);
			driver = helper.createDriver("Kestrel" + id, "Test Requests Driver");
			other = helper.createDriver("Wombat" + id, "Test Requests Other");
			var matchday = helper.createMatchdayInRegularPhase(season, "Test_Requests MD " + id, 1);
			race = helper.createRace(matchday, helper.createMatch(matchday, main, rival));
		});
	}

	@AfterEach
	void restoreTheSharedDatabase() {
		for (var created : List.of(newId, similarId)) drivers.findByPsnId(created).ifPresent(helper::created);
		helper.deleteCreated();
	}

	@Test
	void givenOpenRequestsOfTwoTeams_whenOpened_thenGroupedByTeamInTheOrderSentWithTheirEffect() throws Exception {
		// given
		register(other, main);
		var first = add(rival, newId, "Nick <b>");
		var second = add(main, driver);
		var third = request(main, RosterRequestKind.REMOVE, other, null, null);

		// when
		var page = page();

		// then
		assertThat(page.select("h2").eachText()).containsExactly("Open (3)", "Decided (0)");
		assertThat(page.select(".roster-request-group h3").eachText()).containsExactly(rival.getShortName(), main.getShortName());
		assertThat(page.select(".roster-request").eachAttr("id")).containsExactly("request-" + first, "request-" + second, "request-" + third);
		assertThat(item(page, first).text()).contains("Add " + newId, "Display name: Nick <b>", "new driver", "Sent 01.02.2027 18:00 UTC by team member 300000000000000031");
		assertThat(item(page, second).text()).contains("Add " + driver.getPsnId(), "known driver " + driver.getPsnId() + " joins the roster")
				.doesNotContain("Display name");
		assertThat(item(page, third).text()).contains("Remove " + other.getPsnId(), "has no results, leaves the roster");
	}

	@Test
	void givenRequestsOfEveryState_whenOpened_thenOnlyHarmlessOnesHaveACheckboxAndNothingIsTicked() throws Exception {
		// given
		register(other, rival);
		var free = add(main, driver);
		var fresh = add(main, newId, null);
		var similar = add(main, similarId, null);
		var move = add(main, other);
		var refused = request(main, RosterRequestKind.RENAME, other, "Zzz" + id, null);
		var done = request(main, RosterRequestKind.REMOVE, driver, null, null);

		// when
		var page = page();

		// then
		assertThat(page.select("input[name=selected]").stream().map(box -> box.val().split("\\|")[0]))
				.containsExactly(free.toString(), fresh.toString());
		assertThat(page.select("input[name=selected]").eachAttr("form")).containsOnly("approve-selected");
		assertThat(page.select("input[type=checkbox][checked]")).isEmpty();
		assertThat(page.select("#approve-selected button").eachText()).containsExactly("Approve selected");
		assertThat(page.select("#approve-selected").text()).startsWith("Approves every ticked request on its own and creates new drivers. The others stay open.");
		assertThat(buttons(page, free)).containsExactly("Approve", "Reject");
		assertThat(buttons(page, similar)).containsExactly("Approve", "Reject");
		assertThat(buttons(page, move)).containsExactly("Approve", "Reject");
		assertThat(buttons(page, refused)).as("only a rejection is possible").containsExactly("Reject");
		assertThat(buttons(page, done)).as("only closing is possible").containsExactly("Close");
		assertThat(item(page, done).select("input[name=reason]")).isEmpty();
		assertThat(item(page, refused).text()).contains(other.getPsnId() + " is registered for " + rival.getShortName() + ", not for " + main.getShortName());
	}

	@Test
	void givenAMove_whenApproved_thenOnlyWithTheTickThatNamesBothTeams() throws Exception {
		// given
		register(other, rival);
		var request = add(main, other);

		// when
		var form = item(page(), request).select("form").first();

		// then
		var tick = form.select("input[name=movedFrom]");
		assertThat(tick.attr("type")).isEqualTo("checkbox");
		assertThat(tick.val()).isEqualTo(rival.getId().toString());
		assertThat(tick.hasAttr("checked")).isFalse();
		assertThat(tick.hasAttr("required")).isTrue();
		assertThat(form.select("label[for=" + tick.attr("id") + "]").text())
				.isEqualTo(other.getPsnId() + " moves from " + rival.getShortName() + " to " + main.getShortName() + ". Both teams agreed");

		// when
		var refused = page(submit(form, "approve"));

		// then
		assertThat(item(refused, request).select("[role=alert]").text())
				.isEqualTo("Confirm that " + other.getPsnId() + " moves from " + rival.getShortName() + " to " + main.getShortName());
		assertThat(team(other)).isEqualTo(rival.getId());

		// when
		mvc.perform(submit(form, "approve").param("movedFrom", tick.val())).andExpect(redirectedUrl(url()))
				.andExpect(flash().attribute("successMessage", other.getPsnId() + " moved from " + rival.getShortName() + " to " + main.getShortName()));

		// then
		assertThat(team(other)).isEqualTo(main.getId());
		assertThat(stored(request).getDecidedBy()).isEqualTo("development-manager");
	}

	@Test
	void givenANewDriverWithSimilarNames_whenOpened_thenTheyComeFirstAndNothingIsPreselected() throws Exception {
		// given
		var similar = add(main, similarId, null);
		var fresh = add(main, newId, null);

		// when
		var page = page();

		// then
		var choices = item(page, similar).select("select[name=choice]");
		assertThat(choices.select("[selected]")).isEmpty();
		assertThat(choices.select("option").eachText()).startsWith("Choose a driver", driver.getPsnId(), "Create new driver");
		assertThat(choices.select("option[value=" + driver.getId() + "]")).as("listed once").hasSize(1);
		assertThat(choices.select("option[value=" + other.getId() + "]").text()).isEqualTo(other.getPsnId() + " (Test Requests Other)");
		assertThat(item(page, similar).text()).contains("A link cannot be taken back. After a wrong one the request can only be rejected.");
		assertThat(item(page, fresh).select("select[name=choice] option").first().text()).isEqualTo("Create new driver");

		// when
		var form = item(page, similar).select("form").first();
		var refused = page(submit(form, "approve").param("choice", ""));

		// then
		assertThat(item(refused, similar).select("[role=alert]").text()).isEqualTo(similarId + ": choose an existing driver or create a new one");

		// when
		mvc.perform(submit(form, "approve").param("choice", "create")).andExpect(redirectedUrl(url()));

		// then
		assertThat(drivers.findByPsnId(similarId)).isPresent();
		assertThat(stored(similar).getStatus()).isEqualTo(RosterRequestStatus.APPROVED);
	}

	@Test
	void givenANewDriver_whenLinkedToOneOfAnotherTeam_thenThePageShowsTheRequestAsAMove() throws Exception {
		// given
		register(other, rival);
		var request = add(main, newId, null);
		var form = item(page(), request).select("form").first();

		// when
		mvc.perform(submit(form, "approve").param("choice", other.getId().toString())).andExpect(redirectedUrl(url()))
				.andExpect(flash().attributeCount(1)).andExpect(flash().attribute("warningMessage", "The request now names the linked driver and stays open. Confirm the move first: "
						+ other.getPsnId() + " moves from " + rival.getShortName() + " to " + main.getShortName()));

		// then
		var item = item(page(), request);
		assertThat(item.select("input[name=movedFrom]")).hasSize(1);
		assertThat(item.text()).contains("Add " + other.getPsnId() + " (sent as " + newId + ")");
	}

	@Test
	void givenARefusedForm_whenShownAgain_thenItKeepsReasonAndChoiceOfThatRequestOnly() throws Exception {
		// given
		var request = add(main, similarId, null);
		var neighbour = add(main, driver);
		var form = item(page(), request).select("form").first();
		String reason = "\"Wrong\" & " + "x".repeat(300);

		// when
		var page = page(submit(form, "reject").param("choice", other.getId().toString()).param("reason", reason));

		// then
		assertThat(item(page, request).select("[role=alert]").text()).isEqualTo("Enter a reason of 1 to 300 characters");
		assertThat(item(page, request).select("input[name=reason]").val()).isEqualTo(reason);
		assertThat(item(page, request).select("option[selected]").val()).isEqualTo(other.getId().toString());
		assertThat(item(page, neighbour).select("input[name=reason]").val()).isEmpty();
		assertThat(page.select("#seasonId option[selected]").val()).isEqualTo(season.getId().toString());

		// when
		mvc.perform(submit(form, "reject").param("reason", "Not <yet>")).andExpect(redirectedUrl(url()))
				.andExpect(flash().attribute("successMessage", "Roster request rejected"));

		// then
		var decided = page().select("[data-testid=decided-request]");
		assertThat(decided.text()).contains("Add " + similarId, main.getShortName(), "Rejected", "development-manager", "Not <yet>");
	}

	@Test
	void givenANewDriverWhoIsSimilarToOneByNow_whenRefused_thenTheChoiceIsMadeAgain() throws Exception {
		// given
		var request = add(main, newId, null);
		var form = item(page(), request).select("form").first();
		tx.executeWithoutResult(status -> helper.createDriver(newId + "x", "Test Requests Similar"));

		// when
		var page = page(submit(form, "approve").param("choice", "create").param("reason", "Not yet"));

		// then
		assertThat(item(page, request).select("[role=alert]").text()).isEqualTo(newId + ": the situation changed, check it again");
		assertThat(item(page, request).select("option").eachText()).startsWith("Choose a driver", newId + "x", "Create new driver");
		assertThat(item(page, request).select("option[selected]")).isEmpty();
		assertThat(item(page, request).select("input[name=reason]").val()).isEqualTo("Not yet");
	}

	@Test
	void givenARequestThatChangedMeanwhile_whenRejected_thenItStaysOpenAndShowsWhatItIsNow() throws Exception {
		// given
		var done = add(main, driver);
		var move = add(main, other);
		var page = page();
		register(driver, main);
		register(other, rival);

		// when
		var donePage = page(submit(item(page, done).select("form").first(), "reject").param("reason", "Not yet"));
		var movePage = page(submit(item(page, move).select("form").first(), "reject").param("reason", "Not yet"));

		// then
		assertThat(item(donePage, done).select("[role=alert]").text()).isEqualTo(driver.getPsnId() + ": the situation changed, check it again");
		assertThat(buttons(donePage, done)).containsExactly("Close");
		assertThat(item(movePage, move).select("[role=alert]").text()).isEqualTo(other.getPsnId() + ": the situation changed, check it again");
		assertThat(item(movePage, move).select("input[name=reason]").val()).isEqualTo("Not yet");
		assertThat(stored(done).getStatus()).isEqualTo(RosterRequestStatus.OPEN);
		assertThat(stored(move).getStatus()).isEqualTo(RosterRequestStatus.OPEN);
	}

	@Test
	void givenARequestDecidedMeanwhile_whenSubmitted_thenTheListReturnsWithTheRefusal() throws Exception {
		// given
		var request = add(main, driver);
		var form = item(page(), request).select("form").first();
		decide(request, RosterRequestStatus.APPROVED, SENT, null);

		// when / then
		mvc.perform(submit(form, "approve")).andExpect(redirectedUrl(url()))
				.andExpect(flash().attribute("errorMessage", driver.getPsnId() + ": this request is no longer open"));
	}

	@Test
	void givenADriverRegisteredThroughALineup_whenClosed_thenTheRequestIsDecided() throws Exception {
		// given
		register(driver, main);
		var request = add(main, driver);
		var form = item(page(), request).select("form").first();

		// when
		mvc.perform(post(form.attr("action")).params(hidden(form))).andExpect(redirectedUrl(url()))
				.andExpect(flash().attribute("successMessage", "Roster request closed"));

		// then
		assertThat(stored(request).getStatus()).isEqualTo(RosterRequestStatus.CLOSED);
	}

	@Test
	void givenSelectedRequests_whenOneChanged_thenTheOthersAreApprovedAndTheMessageNamesIt() throws Exception {
		// given
		register(other, main);
		var free = add(main, driver);
		var fresh = add(main, newId, null);
		var changed = request(main, RosterRequestKind.REMOVE, other, null, null);
		var page = page();
		results.save(new RaceResult(race, other, 1, 1, false));

		// when
		mvc.perform(post("/admin/roster-requests/approve-selected").params(hidden(page.select("#approve-selected").first()))
						.param("selected", page.select("input[name=selected]").eachAttr("value").toArray(String[]::new)))
				.andExpect(redirectedUrl(url())).andExpect(flash().attribute("successMessage", "Approved 2 requests"))
				.andExpect(flash().attribute("warningMessage", "Not approved: " + other.getPsnId() + ": the situation changed, check it again."));

		// then
		assertThat(stored(free).getStatus()).isEqualTo(RosterRequestStatus.APPROVED);
		assertThat(stored(fresh).getStatus()).isEqualTo(RosterRequestStatus.APPROVED);
		assertThat(stored(changed).getStatus()).isEqualTo(RosterRequestStatus.OPEN);
	}

	@Test
	void givenNoOrAnUnreadableSelection_whenApproved_thenTheMessageSaysSo() throws Exception {
		// when / then
		mvc.perform(post("/admin/roster-requests/approve-selected").param("seasonId", season.getId().toString())).andExpect(redirectedUrl(url()))
				.andExpect(flash().attribute("errorMessage", "Select at least one request"));
		mvc.perform(post("/admin/roster-requests/approve-selected").param("seasonId", "").param("selected", "nonsense"))
				.andExpect(redirectedUrl("/admin/roster-requests?seasonId=")).andExpect(flash().attribute("errorMessage", "Reload the page and select the requests again"));
	}

	@Test
	void givenDecidedRequests_whenOpened_thenListedNewestFirstWithDeciderAndReason() throws Exception {
		// given
		decide(add(main, driver), RosterRequestStatus.REJECTED, SENT.plusSeconds(60), "Ask again later");
		decide(request(main, RosterRequestKind.RENAME, other, "Zzz" + id, null), RosterRequestStatus.WITHDRAWN, SENT.plusSeconds(120), null);

		// when
		var rows = page().select("[data-testid=decided-request]").eachText();

		// then
		assertThat(rows).hasSize(2);
		assertThat(rows.getFirst()).contains("Rename " + other.getPsnId() + " to Zzz" + id, "Withdrawn", "team member 300000000000000031", "01.02.2027 18:02 UTC");
		assertThat(rows.getLast()).contains("Add " + driver.getPsnId(), "Rejected", "test-admin", "Ask again later");
	}

	@ParameterizedTest
	@EnumSource(value = RosterRequestStatus.class, names = {"APPROVED", "CLOSED"})
	void givenADoneRename_whenTheDriverIsRenamedAgain_thenItsRowStillShowsOnlyTheRequestedPsnId(RosterRequestStatus status) throws Exception {
		// given
		decide(request(main, RosterRequestKind.RENAME, driver, "Zzz" + id, null), status, SENT.plusSeconds(60), null);

		// when
		var rows = page().select("[data-testid=decided-request]").eachText();

		// then
		assertThat(rows).singleElement().asString().contains("Rename to Zzz" + id).doesNotContain(driver.getPsnId());
	}

	@Test
	void givenManyDecidedRequests_whenPaging_thenTenEachNewestFirstAndTheOpenOnesStay() throws Exception {
		// given
		var open = add(main, driver);
		for (int number = 1; number <= 23; number++) decided(main, number, RosterRequestStatus.APPROVED);

		// when
		var first = page();
		var second = follow(first, "Next");
		var third = follow(second, "Next");

		// then
		assertThat(titles(first)).containsExactlyElementsOf(names(23, 14));
		assertThat(titles(second)).containsExactlyElementsOf(names(13, 4));
		assertThat(titles(third)).containsExactlyElementsOf(names(3, 1));
		assertThat(titles(follow(third, "Previous"))).isEqualTo(titles(second));
		for (var page : List.of(first, second, third)) {
			assertThat(page.select("#decided-requests").text()).isEqualTo("Decided (23)");
			assertThat(item(page, open)).as("open requests on every page").isNotNull();
			assertThat(page.select("#seasonId option[selected]").val()).isEqualTo(season.getId().toString());
		}
		assertThat(first.select(".pagination-bar a").eachAttr("href")).containsExactly(url() + "&page=1#decided-requests");
		assertThat(second.select(".pagination-bar a").eachAttr("href")).containsExactly(url() + "#decided-requests", url() + "&page=2#decided-requests");
		assertThat(page(get("/admin/roster-requests").param("seasonId", "")).select(".pagination-bar a").eachAttr("href"))
				.as("an empty season means all of them").containsExactly("/admin/roster-requests?seasonId=&page=1#decided-requests");
		assertThat(second.select(".pagination-bar").text()).contains("23 requests", "Page 2 of 3");
		assertThat(first.select(".pagination-bar a").eachText()).containsExactly("Next");
		assertThat(third.select(".pagination-bar a").eachText()).containsExactly("Previous");
	}

	@Test
	void givenRequestsDecidedAtTheSameTime_whenPaging_thenEachAppearsOnce() throws Exception {
		// given
		for (int number = 1; number <= 15; number++) decide(add(main, "Dec" + number, null), RosterRequestStatus.APPROVED, SENT, null);

		// when
		var first = page();
		var titles = new ArrayList<>(titles(first));
		titles.addAll(titles(follow(first, "Next")));

		// then
		assertThat(titles).hasSize(15).doesNotHaveDuplicates();
	}

	@Test
	void givenAnInvalidOrTooHighPage_whenOpened_thenAValidPageIsShown() throws Exception {
		// given
		for (int number = 1; number <= 12; number++) decided(main, number, RosterRequestStatus.APPROVED);

		// when / then
		for (var tooHigh : List.of("99", "2147483647")) {
			assertThat(titles(numbered(tooHigh))).as("the last page for '%s'", tooHigh).containsExactlyElementsOf(names(2, 1));
		}
		for (var invalid : List.of("-1", "abc", "", "99999999999")) {
			assertThat(titles(numbered(invalid))).as("page '%s'", invalid).containsExactlyElementsOf(names(12, 3));
		}
	}

	@Test
	void givenAFilter_whenPagingAndDeciding_thenItStays() throws Exception {
		// given
		var open = add(main, driver);
		for (int number = 1; number <= 12; number++) decided(main, number, RosterRequestStatus.REJECTED);
		decided(main, 13, RosterRequestStatus.APPROVED);
		decided(rival, 14, RosterRequestStatus.REJECTED);

		// when
		var byTeam = page(filtered().param("teamId", rival.getId().toString()));
		var byStatus = page(filtered().param("status", "APPROVED").param("teamId", ""));
		var first = page(filtered().param("status", "REJECTED").param("teamId", main.getId().toString()));
		var second = follow(first, "Next");

		// then
		assertThat(titles(byTeam)).containsExactlyElementsOf(names(14, 14));
		assertThat(titles(byStatus)).containsExactlyElementsOf(names(13, 13));
		assertThat(byStatus.select(".pagination-bar")).as("everything fits").isEmpty();
		assertThat(first.select("#decided-requests").text()).isEqualTo("Decided (12)");
		assertThat(titles(second)).containsExactlyElementsOf(names(2, 1));
		assertThat(second.select("#status option").eachText()).containsExactly("All", "Approved", "Rejected", "Withdrawn", "Closed");
		assertThat(second.select("#status option[selected]").text()).isEqualTo("Rejected");
		assertThat(second.select("#teamId option[selected]").text()).isEqualTo(main.getShortName());
		assertThat(second.select("label[for=status], label[for=teamId]")).hasSize(2);
		assertThat(second.select("form[method=get] [name=page]")).as("a new filter starts at the first page").isEmpty();

		// when
		var form = item(second, open).select("form").first();
		var refused = page(submit(form, "reject").param("reason", ""));

		// then
		assertThat(titles(refused)).as("a refusal shows the same page").isEqualTo(titles(second));
		var expected = url() + "&status=REJECTED&teamId=" + main.getId() + "&page=1";
		mvc.perform(submit(form, "approve")).andExpect(redirectedUrl(expected));
		mvc.perform(post("/admin/roster-requests/approve-selected").params(hidden(second.select("#approve-selected").first())))
				.andExpect(redirectedUrl(expected));
	}

	@Test
	void whenChoosingTheSeason_thenNoneMeansTheActiveOneAndEmptyMeansAll() throws Exception {
		// given
		var request = add(main, driver);
		var active = seasonService.findActiveSeason().orElseThrow();

		// when
		var unfiltered = page(get("/admin/roster-requests"));
		var all = page(get("/admin/roster-requests").param("seasonId", ""));

		// then
		assertThat(unfiltered.select("#seasonId option[selected]").val()).isEqualTo(active.getId().toString());
		assertThat(unfiltered.select("#request-" + request)).isEmpty();
		assertThat(all.select("#seasonId option[selected]")).isEmpty();
		assertThat(all.select("#request-" + request)).hasSize(1);
		assertThat(all.select(".roster-request-group h3").text()).contains(main.getShortName() + " · " + season.getDisplayLabel());
		assertThat(all.select("[data-testid=open-roster-requests]").text()).as("counts every season")
				.isEqualTo(requests.countByStatus(RosterRequestStatus.OPEN) + " open");
		assertThat(all.select("nav a[aria-current=page]").text()).startsWith("Roster requests");
	}

	private String url() {
		return "/admin/roster-requests?seasonId=" + season.getId();
	}

	private void decided(Team team, int number, RosterRequestStatus status) {
		decide(add(team, "Dec" + number, null), status, SENT.plusSeconds(number), status == RosterRequestStatus.REJECTED ? "Test reason" : null);
	}

	private static List<String> names(int from, int to) {
		return IntStream.rangeClosed(to, from).mapToObj(number -> "Add Dec" + (from + to - number)).toList();
	}

	private static List<String> titles(Document page) {
		return page.select("[data-testid=decided-request] td:first-child").eachText();
	}

	private Document follow(Document page, String link) throws Exception {
		return page(get(URI.create(page.select(".pagination-bar a:containsOwn(" + link + ")").attr("href"))));
	}

	private MockHttpServletRequestBuilder filtered() {
		return get("/admin/roster-requests").param("seasonId", season.getId().toString());
	}

	private Document numbered(String number) throws Exception {
		return page(filtered().param("page", number));
	}

	private Document page() throws Exception {
		return page(filtered());
	}

	private Document page(MockHttpServletRequestBuilder request) throws Exception {
		return Jsoup.parse(mvc.perform(request).andExpect(status().isOk()).andExpect(view().name("admin/roster-requests"))
				.andReturn().getResponse().getContentAsString());
	}

	private static Element item(Document page, UUID request) {
		return page.getElementById("request-" + request);
	}

	private static List<String> buttons(Document page, UUID request) {
		return item(page, request).select(".actions button:not([disabled])").eachText();
	}

	private static MockHttpServletRequestBuilder submit(Element form, String decision) {
		var button = form.select("button[formaction$=/" + decision + "]").first();
		return post(button == null ? form.attr("action") : button.attr("formaction")).params(hidden(form));
	}

	private static MultiValueMap<String, String> hidden(Element form) {
		var values = new LinkedMultiValueMap<String, String>();
		form.select("input[type=hidden]").forEach(input -> values.add(input.attr("name"), input.val()));
		return values;
	}

	private UUID add(Team team, Driver wanted) {
		return request(team, RosterRequestKind.ADD, wanted, null, null);
	}

	private UUID add(Team team, String psnId, String displayName) {
		return request(team, RosterRequestKind.ADD, null, psnId, displayName);
	}

	private UUID request(Team team, RosterRequestKind kind, Driver subject, String psnId, String displayName) {
		var request = new RosterRequest();
		request.setSeason(season);
		request.setTeam(team);
		request.setKind(kind);
		request.setDriver(subject);
		request.setPsnId(psnId);
		request.setDisplayName(displayName);
		request.setBatchId(UUID.randomUUID());
		request.setChannelId("200000000000000031");
		request.setSubmittedBy("300000000000000031");
		request.setSubmittedAt(SENT.plusSeconds(sent++));
		return requests.save(request).getId();
	}

	private void decide(UUID requestId, RosterRequestStatus status, Instant at, String reason) {
		tx.executeWithoutResult(transaction -> {
			var request = requests.findById(requestId).orElseThrow();
			request.setStatus(status);
			request.setDecidedBy(status == RosterRequestStatus.WITHDRAWN ? request.getSubmittedBy() : "test-admin");
			request.setDecidedAt(at);
			request.setReason(reason);
		});
	}

	private RosterRequest stored(UUID requestId) {
		return requests.findById(requestId).orElseThrow();
	}

	private void register(Driver registered, Team team) {
		registrations.save(new SeasonDriver(season, registered, team));
	}

	private UUID team(Driver registered) {
		return registrations.findBySeasonIdAndDriverId(season.getId(), registered.getId()).orElseThrow().getTeam().getId();
	}
}
