package org.ctc.sitegen.calendar;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Season;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.PlayoffService;
import org.ctc.sitegen.SiteSlugger;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@Tag("integration")
class CalendarRaceLinksIT {

	private static final Instant START = Instant.parse("2026-12-24T19:00:00Z");

	@Autowired private CalendarRaceLinks raceLinks;
	@Autowired private SiteSlugger siteSlugger;
	@Autowired private TestHelper testHelper;
	@Autowired private RaceRepository raceRepository;
	@Autowired private TeamRepository teamRepository;
	@Autowired private PlayoffService playoffService;
	@Autowired private PlayoffMatchupRepository playoffMatchupRepository;
	@Autowired private TransactionTemplate transactionTemplate;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private final List<Season> seasons = new java.util.ArrayList<>();
	private final List<org.ctc.domain.model.Team> teams = new java.util.ArrayList<>();

	@AfterEach
	void cleanUp() {
		for (Season season : seasons) {
			testHelper.deleteSeasonCascade(season);
		}
		teamRepository.deleteAll(teams);
	}

	@Test
	void givenRegularRace_whenResolving_thenLinksItsMatchdayPage() {
		// given
		var fixture = fixture("Test_CalRegular_" + id);
		tag(fixture.race(), " ev-" + id + " ");

		// when
		var links = raceLinks.resolve(List.of(fixture.season()));

		// then
		String expected = "season/" + siteSlugger.slugify(fixture.season().getDisplayLabel()) + "/matchday/"
				+ transactionTemplate.execute(s -> siteSlugger.matchdayFile(
						raceRepository.findById(fixture.race().getId()).orElseThrow().getMatchday()));
		assertThat(links).as("link keyed by the stripped event id")
				.containsExactly(new RaceLink("ev-" + id + "@google.com", expected, START));
	}

	@Test
	void givenPlayoffRace_whenResolving_thenLinksBracketRound() {
		// given
		var fixture = fixture("Test_CalPlayoff_" + id);
		var playoff = playoffService.createPlayoff(fixture.season().getId(), "Test_Playoff_" + id, 4);
		var matchup = playoff.getRounds().get(1).getMatchups().get(0);
		matchup.setTeam1(fixture.homeTeam());
		matchup.setTeam2(fixture.awayTeam());
		playoffMatchupRepository.save(matchup);
		var race = playoffService.addRaceToMatchup(matchup.getId(), "t", "c", START);
		tag(race, "po-" + id);

		// when
		var links = raceLinks.resolve(List.of(fixture.season()));

		// then
		assertThat(links).as("playoff race links its bracket round")
				.containsExactly(new RaceLink("po-" + id + "@google.com",
						"season/" + siteSlugger.slugify(fixture.season().getDisplayLabel()) + "/playoff.html#round-1", START));
	}

	@Test
	void givenRaceOfAPlacementBracket_whenResolving_thenLinksItsRoundOnThePlayoffPage() {
		// given
		var fixture = fixture("Test_CalPlacement_" + id);
		var bracket = playoffService.createBracket(fixture.season().getId(), new PlayoffService.BracketSetup(
				org.ctc.domain.model.PhaseType.PLACEMENT, "Test_Placement_" + id, 4, 5, org.ctc.domain.model.PlacementMatches.ALL,
				1, null, null, null, null, null, null, false));
		var matchup = bracket.getRounds().getFirst().getMatchups().getFirst();
		matchup.setTeam1(fixture.homeTeam());
		matchup.setTeam2(fixture.awayTeam());
		playoffMatchupRepository.save(matchup);
		tag(playoffService.addRaceToMatchup(matchup.getId(), "t", "c", START), "pl-" + id);

		// when
		var links = raceLinks.resolve(List.of(fixture.season()));

		// then
		assertThat(links).as("placement race links its round").singleElement().extracting(RaceLink::href).asString()
				.endsWith("/playoff.html#placement-round-0");
	}

	@Test
	void givenRaceOfSeasonNotGenerated_whenResolving_thenNoLink() {
		// given
		var fixture = fixture("Test_CalOther_" + id);
		tag(fixture.race(), "other-" + id);
		var unrelated = testHelper.createSeason("Test_CalUnrelated_" + id);
		seasons.add(unrelated);

		// when
		var links = raceLinks.resolve(List.of(unrelated));

		// then
		assertThat(links).as("race outside the generated seasons").isEmpty();
	}

	@Test
	void givenBlankEventId_whenResolving_thenNoLink() {
		// given
		var fixture = fixture("Test_CalBlank_" + id);
		tag(fixture.race(), "   ");

		// when
		var links = raceLinks.resolve(List.of(fixture.season()));

		// then
		assertThat(links).as("blank event id is skipped").isEmpty();
	}

	@Test
	void givenRace_whenResolving_thenStartIsRaceDateTime() {
		// given
		var fixture = fixture("Test_CalStart_" + id);
		tag(fixture.race(), "start-" + id);

		// when
		var links = raceLinks.resolve(List.of(fixture.season()));

		// then
		assertThat(links).extracting(RaceLink::start).as("start of the race").containsExactly(START);
	}

	@Test
	void givenRaceWithoutStart_whenResolving_thenLinkedWithoutStart() {
		// given
		var fixture = fixture("Test_CalNoStart_" + id);
		tag(fixture.race(), "nostart-" + id, null);

		// when
		var links = raceLinks.resolve(List.of(fixture.season()));

		// then
		assertThat(links).as("race without start keeps its link").singleElement()
				.satisfies(link -> {
					assertThat(link.uid()).isEqualTo("nostart-" + id + "@google.com");
					assertThat(link.start()).as("start of an unscheduled race").isNull();
				});
	}

	private TestHelper.SeasonFixture fixture(String prefix) {
		var fixture = testHelper.createFullSeasonFixture(prefix);
		seasons.add(fixture.season());
		teams.add(fixture.homeTeam());
		teams.add(fixture.awayTeam());
		return fixture;
	}

	private void tag(Race race, String eventId) {
		tag(race, eventId, START);
	}

	private void tag(Race race, String eventId, Instant start) {
		Race stored = raceRepository.findById(race.getId()).orElseThrow();
		stored.setCalendarEventId(eventId);
		stored.setDateTime(start);
		raceRepository.save(stored);
	}
}
