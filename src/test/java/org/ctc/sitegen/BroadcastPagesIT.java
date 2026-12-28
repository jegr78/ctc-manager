package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PlacementMatches;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.service.PlayoffService;
import org.ctc.sitegen.model.GenerationContext;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class BroadcastPagesIT {

	private static final String LINK = "https://example.test/watch?v=1&t=2";
	private static final String LABEL = "Watch the broadcast by Test streamer";

	@Autowired MatchdaysPageGenerator matchdays;
	@Autowired PlayoffPageGenerator playoffPages;
	@Autowired DriverProfilePageGenerator driverPages;
	@Autowired StandingsPageGenerator standingsPages;
	@Autowired PlayoffService playoffs;
	@Autowired RaceResultRepository results;
	@Autowired PhaseTeamRepository phaseTeams;
	@Autowired TestHelper helper;
	@Autowired EntityManager entityManager;
	@TempDir Path out;
	private TestHelper.SeasonFixture fixture;

	@BeforeEach
	void createSeason() {
		fixture = helper.createFullSeasonFixture("TBC" + UUID.randomUUID().toString().substring(0, 6));
	}

	@Test
	void givenARegularMatchWithTwoRaces_whenGenerating_thenEveryRaceAndItsDriversLinkTheBroadcast() throws IOException {
		// given
		var match = fixture.match();
		match.setStreamLink(LINK);
		match.setStreamer("Test streamer");
		var second = helper.createRace(fixture.matchday(), match);
		var driver = drive(second);

		// when
		generate();

		// then
		var cards = matchdayPage(second).select(".race-card");
		assertThat(cards).hasSize(2).allSatisfy(card -> assertBroadcast(card.select(".broadcast-link")));
		assertHistory(driver);
	}

	@ParameterizedTest
	@EnumSource(value = PhaseType.class, names = {"PLAYOFF", "PLACEMENT"})
	void givenAKnockoutMatchWithTwoRaces_whenGenerating_thenBracketRacesAndDriversLinkTheBroadcast(PhaseType type) throws IOException {
		// given
		var matchup = knockoutMatch(type, 2);
		matchup.setStreamLink(LINK);
		matchup.setStreamer("Test streamer");
		var first = playoffs.addRaceToMatchup(matchup.getId(), null, null, null);
		var second = playoffs.addRaceToMatchup(matchup.getId(), null, null, null);
		var driver = drive(second);

		// when
		generate();

		// then
		assertBroadcast(bracketMatch().select(".broadcast-link"));
		for (var race : new Race[] {first, second}) assertBroadcast(matchdayPage(race).select(".race-card .broadcast-link"));
		assertHistory(driver);
	}

	@ParameterizedTest
	@EnumSource(value = PhaseType.class, names = {"PLAYOFF", "PLACEMENT"})
	void givenAStoredTextThatIsNoAddress_whenGenerating_thenNoPageLinksOrShowsIt(PhaseType type) throws IOException {
		// given
		var matchup = knockoutMatch(type, 1);
		matchup.setStreamLink("javascript:alert(1)");
		fixture.match().setStreamLink("javascript:alert(1)");
		var race = playoffs.addRaceToMatchup(matchup.getId(), null, null, null);

		// when
		generate();

		// then
		for (var page : new Element[] {bracketMatch(), matchdayPage(race), matchdayPage(fixture.race())}) {
			assertThat(page.select(".broadcast-link")).isEmpty();
			assertThat(page.html()).doesNotContain("alert(1)");
		}
	}

	@ParameterizedTest
	@EnumSource(value = PhaseType.class, names = {"PLAYOFF", "PLACEMENT"})
	void givenWalkovers_whenGenerating_thenTheMatchesShowThemAndTheTableDoesNot(PhaseType type) throws IOException {
		// given
		var matchup = knockoutMatch(type, 1);
		var race = playoffs.addRaceToMatchup(matchup.getId(), null, null, null);
		playoffs.declareWalkover(matchup.getId(), fixture.awayTeam().getId(), "Test no show");
		fixture.match().setWalkoverTeam(fixture.awayTeam());
		phaseTeams.save(new PhaseTeam(fixture.matchday().getPhase(), fixture.homeTeam()));
		phaseTeams.save(new PhaseTeam(fixture.matchday().getPhase(), fixture.awayTeam()));

		// when
		generate();

		// then
		assertThat(bracketMatch().select(".matchup-status").text()).isEqualTo("Walkover");
		for (var played : new Race[] {race, fixture.race()}) {
			assertThat(matchdayPage(played).select(".race-card").text()).contains("(w.o.)", "Walkover · team result only.");
		}
		var table = page("standings.html").select("main");
		assertThat(table.select(".standings-table tbody tr")).hasSize(2);
		assertThat(table.text()).doesNotContainIgnoringCase("w/o").doesNotContainIgnoringCase("walkover");
	}

	private PlayoffMatchup knockoutMatch(PhaseType type, int races) {
		var phase = fixture.matchday().getPhase();
		var bracket = playoffs.createBracket(fixture.season().getId(), new PlayoffService.BracketSetup(type, "Test Bracket", 2,
				type == PhaseType.PLAYOFF ? 1 : 9, PlacementMatches.NONE, races, phase.getRaceScoring(), phase.getMatchScoring(), null, null, null, null, false));
		var matchup = bracket.getRounds().getFirst().getMatchups().getFirst();
		matchup.setTeam1(fixture.homeTeam());
		matchup.setTeam2(fixture.awayTeam());
		return matchup;
	}

	private UUID drive(Race race) {
		var driver = helper.createDriver("Test_BC_" + UUID.randomUUID().toString().substring(0, 6), "Test driver");
		helper.createSeasonDriver(fixture.season(), driver, fixture.homeTeam());
		var result = new RaceResult(race, driver, 1, 1, false);
		race.getResults().add(results.save(result));
		return driver.getId();
	}

	private void generate() throws IOException {
		entityManager.flush();
		entityManager.clear();
		var season = entityManager.find(org.ctc.domain.model.Season.class, fixture.season().getId());
		var context = new GenerationContext(out, season, "", "", true);
		var result = new SiteGeneratorService.GenerationResult();
		matchdays.generateDetails(context, result);
		playoffPages.generate(context, result);
		driverPages.generate(context, result);
		standingsPages.generate(context, result);
	}

	private Element bracketMatch() throws IOException {
		var matches = page("playoff.html").select(".bracket-matchup");
		assertThat(matches).hasSize(1);
		return matches.first();
	}

	private Element matchdayPage(Race race) throws IOException {
		return page("matchday/" + race.getMatchday().getId() + ".html").selectFirst("main");
	}

	private Element page(String file) throws IOException {
		return Jsoup.parse(Files.readString(out.resolve("season/" + fixture.season().getId()).resolve(file)));
	}

	private void assertHistory(UUID driver) throws IOException {
		var history = page("driver/" + driver + ".html");
		assertBroadcast(history.select(".mobile-profile-history .broadcast-link"));
		assertBroadcast(history.select(".history-full-table .broadcast-link"));
	}

	private static void assertBroadcast(Elements links) {
		assertThat(links).singleElement().satisfies(link -> {
			assertThat(link.attr("href")).isEqualTo(LINK);
			assertThat(link.attr("rel")).isEqualTo("noopener noreferrer");
			assertThat(link.attr("target")).isEqualTo("_blank");
			assertThat(link.select(".broadcast-label").text()).isEqualTo(LABEL);
			assertThat(link.select(".sr-only").text()).endsWith("opens in a new tab");
		});
	}
}
