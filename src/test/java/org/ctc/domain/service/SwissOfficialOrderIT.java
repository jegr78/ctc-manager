package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.admin.service.MatchdayOverviewGraphicService;
import org.ctc.admin.service.MatchdayResultsGraphicService;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PlayoffSeed;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonFormat;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.PlayoffSeedRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonPhaseGroupRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.stats.StatsPeriod;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

/** Three teams on three points: Buchholz ranks Charlie, Alpha, Bravo, the point difference ranks Bravo first. */
@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class SwissOfficialOrderIT {

	@Autowired private StandingsService standingsService;
	@Autowired private SeasonPhaseService seasonPhaseService;
	@Autowired private PlayoffService playoffService;
	@Autowired private PlayoffSeedingService playoffSeedingService;
	@Autowired private SwissPairingService swissPairingService;
	@Autowired private TeamStatsService teamStatsService;
	@Autowired private MatchdayOverviewGraphicService graphicService;
	@Autowired private MatchdayResultsGraphicService resultsGraphicService;
	@Autowired private RaceRepository raceRepository;
	@Autowired private SeasonPhaseGroupRepository seasonPhaseGroupRepository;
	@Autowired private TestHelper testHelper;
	@Autowired private SeasonRepository seasonRepository;
	@Autowired private MatchRepository matchRepository;
	@Autowired private PhaseTeamRepository phaseTeamRepository;
	@Autowired private PlayoffSeedRepository playoffSeedRepository;
	@Autowired private MatchdayFigures figures;
	@Autowired private EntityManager entityManager;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private Season season;
	private SeasonPhase regular;
	private Matchday matchday;
	private Team alpha;
	private Team bravo;
	private Team charlie;
	private Team delta;

	@BeforeEach
	void playSwissRound() {
		season = testHelper.createSeason("Test_SwissOrder_" + id);
		alpha = testHelper.createTeam("Test Swiss Order Alpha " + id, "Test_SOA_" + id);
		bravo = testHelper.createTeam("Test Swiss Order Bravo " + id, "Test_SOB_" + id);
		charlie = testHelper.createTeam("Test Swiss Order Charlie " + id, "Test_SOC_" + id);
		delta = testHelper.createTeam("Test Swiss Order Delta " + id, "Test_SOD_" + id);
		List.of(alpha, bravo, charlie, delta).forEach(season::addTeam);
		seasonRepository.save(season);
		regular = seasonPhaseService.findRegularPhase(season.getId());
		regular.setFormat(SeasonFormat.SWISS);
		List.of(alpha, bravo, charlie, delta).forEach(team -> phaseTeamRepository.save(new PhaseTeam(regular, team)));
		matchday = testHelper.createMatchdayInRegularPhase(season, "Test_SwissOrder MD " + id, 1);
		play(matchday, alpha, charlie, 21, 20);
		play(matchday, charlie, delta, 30, 10);
		play(matchday, bravo, delta, 60, 10);
		entityManager.flush();
		entityManager.clear();
	}

	@Test
	void givenAWinAgainstATiedTeamDecides_whenAutoSeeding_thenTheSeedsFollowThePublishedOrder() {
		// given
		var playoff = playoffService.createPlayoff(season.getId(), "Test_SwissOrder PO " + id, 2);

		// when
		playoffSeedingService.autoSeedBracket(playoff.getId());

		// then
		entityManager.flush();
		assertThat(playoffSeedRepository.findByPlayoffId(playoff.getId()).stream()
				.sorted(Comparator.comparingInt(PlayoffSeed::getSeed))
				.map(seed -> seed.getTeam().getShortName()))
				.as("seeds in the order of the standings page")
				.containsExactly(alpha.getShortName(), bravo.getShortName());
	}

	@Test
	void givenAWinAgainstATiedTeamDecides_whenTheNextRoundIsGenerated_thenItPairsInThePublishedOrder() {
		// when
		var next = swissPairingService.generateNextRound(regular.getId(), null);

		// then
		assertThat(matchRepository.findByMatchdayId(next.getId()))
				.as("the leader meets the best team it has not played yet, and the team with fewer home matches is at home")
				.extracting(match -> match.getHomeTeam().getShortName() + " vs " + match.getAwayTeam().getShortName())
				.containsExactlyInAnyOrder(alpha.getShortName() + " vs " + bravo.getShortName(),
						delta.getShortName() + " vs " + charlie.getShortName());
	}

	@Test
	void givenAWinAgainstATiedTeamDecides_whenBuildingTheResultsGraphic_thenItsPositionsIncludeTheMatchday() {
		// given
		playAnotherRound();

		// when
		var data = resultsGraphicService.prepareBaseContext(entityManager.find(Matchday.class, matchday.getId()));

		// then
		assertThat(data.matches()).as("positions after the matchday, without the later one")
				.extracting(row -> row.homeSeed() + "-" + row.awaySeed())
				.containsExactlyInAnyOrder("1-3", "3-4", "2-4");
	}

	@Test
	void givenLaterResults_whenBuildingTheOverviewOfTheFirstMatchday_thenItShowsNoPositionAndNoRecord() {
		// given
		playAnotherRound();

		// when
		var data = graphicService.prepareBaseContext(entityManager.find(Matchday.class, matchday.getId()));

		// then
		assertThat(data.matches()).as("nothing was driven before the first matchday").isNotEmpty()
				.allSatisfy(row -> {
					assertThat(row.homeSeed()).isZero();
					assertThat(row.awaySeed()).isZero();
					assertThat(row.homeRecord()).isNull();
					assertThat(row.awayRecord()).isNull();
				});
	}

	@Test
	void givenItsOwnResults_whenBuildingTheOverviewOfTheSecondMatchday_thenItShowsTheTableBeforeIt() {
		// given
		var second = playAnotherRound();

		// when
		var data = graphicService.prepareBaseContext(second);

		// then
		assertThat(data.matches()).as("Delta against Alpha before the matchday")
				.extracting(row -> row.homeSeed() + " " + row.homeRecord() + " vs " + row.awaySeed() + " " + row.awayRecord())
				.containsExactly("4 0-2-0 vs 1 1-0-0");
	}

	@Test
	void givenLaterResults_whenReadingThePositionBeforeARace_thenOnlyEarlierMatchdaysCount() {
		// given
		var later = raceRepository.findByMatchdayId(playAnotherRound().getId()).getFirst();
		var first = raceRepository.findByMatchdayId(matchday.getId()).getFirst();

		// when / then
		assertThat(standingsService.positionBefore(first, first.getHomeTeam())).as("before the first matchday").isZero();
		assertThat(standingsService.positionBefore(later, delta)).as("Delta before the second matchday").isEqualTo(4);
		assertThat(standingsService.positionBefore(later, alpha)).as("Alpha before the second matchday").isEqualTo(1);
	}

	@Test
	void givenAWinAgainstATiedTeamDecides_whenReadingTeamStats_thenTheRankIsTheOneOfTheStandingsPage() {
		// given
		var stored = seasonRepository.findById(season.getId()).orElseThrow();
		var period = StatsPeriod.of(stored, List.of(stored), false);

		// when
		var ranks = List.of(alpha, bravo, charlie, delta).stream()
				.map(team -> teamStatsService.find(team.getId(), period).orElseThrow().rank()).toList();

		// then
		assertThat(ranks).as("season ranks of Alpha, Bravo, Charlie, Delta").containsExactly(1, 2, 3, 4);
	}

	@Test
	void givenSwissLeague_whenReadingOfficialStandings_thenTheWinAgainstATiedTeamBreaksTheTie() {
		assertThat(standingsService.officialStandings(regular.getId(), null)).as("official order")
				.extracting(standing -> standing.getTeam().getShortName())
				.containsExactly(alpha.getShortName(), bravo.getShortName(), charlie.getShortName(), delta.getShortName());
	}

	@Test
	void givenOnlyAByeBefore_whenReadingTheTableBeforeTheNextMatchday_thenItIsEmpty() {
		// given
		var other = testHelper.createSeason("Test_SwissBye_" + id);
		List.of(alpha, bravo, charlie).forEach(team -> other.addTeam(entityManager.find(Team.class, team.getId())));
		seasonRepository.save(other);
		var phase = seasonPhaseService.findRegularPhase(other.getId());
		other.getSeasonTeams().forEach(place -> phaseTeamRepository.save(new PhaseTeam(phase, place.getTeam())));
		var first = testHelper.createMatchdayInRegularPhase(other, "Test_SwissBye MD1 " + id, 1);
		var second = testHelper.createMatchdayInRegularPhase(other, "Test_SwissBye MD2 " + id, 2);
		var bye = new Match(first, other.getSeasonTeams().getFirst().getTeam(), null);
		bye.setBye(true);
		matchRepository.saveAndFlush(bye);

		// when / then
		assertThat(standingsService.officialStandings(phase.getId(), null)).as("the bye counts in the table").hasSize(1);
		assertThat(standingsService.standingsBefore(second, null)).as("nothing was driven yet").isEmpty();
	}

	@Test
	void givenReplacedTeam_whenReadingItsPositionBeforeARace_thenItIsTheOneOfItsSuccessor() {
		// given
		var later = raceRepository.findByMatchdayId(playAnotherRound().getId()).getFirst();
		var stored = later.getMatchday().getSeason();
		var echo = testHelper.createTeam("Test Swiss Order Echo " + id, "Test_SOE_" + id);
		stored.addTeam(echo);
		var places = stored.getSeasonTeams();
		var successor = places.stream().filter(place -> place.getTeam().getId().equals(echo.getId())).findFirst().orElseThrow();
		places.stream().filter(place -> place.getTeam().getId().equals(alpha.getId())).findFirst().orElseThrow().setSuccessor(successor);
		var place = phaseTeamRepository.findByPhaseId(regular.getId()).stream()
				.filter(row -> row.getTeam().getId().equals(alpha.getId())).findFirst().orElseThrow();
		place.setTeam(echo);
		entityManager.flush();

		// when / then
		assertThat(standingsService.positionBefore(later, alpha)).as("place of the successor").isEqualTo(1);
	}

	@Test
	void givenTwoMatchdays_whenReadingTheFiguresOfATeam_thenTheyFollowTheMatchday() {
		// given
		var second = playAnotherRound();
		var first = entityManager.find(Matchday.class, matchday.getId());
		var playoffDay = new Matchday(seasonPhaseService.create(season.getId(), PhaseType.PLACEMENT, PhaseLayout.LEAGUE, 5, "Test Placement " + id,
				null, null, SeasonFormat.LEAGUE, null, null, null, 1, null), "Test_SwissOrder PL " + id, 1);

		// when / then
		assertThat(figures.at(first, null, false).standing(delta)).as("before the first matchday").isEmpty();
		assertThat(figures.at(first, null, true).standing(delta)).as("after the first matchday")
				.hasValueSatisfying(standing -> assertThat(standing.getMatchRecord()).isEqualTo("0 - 2 - 0"));
		assertThat(figures.at(second, null, false).standing(delta)).as("before the second matchday")
				.hasValueSatisfying(standing -> assertThat(standing.getMatchRecord()).isEqualTo("0 - 2 - 0"));
		assertThat(figures.at(playoffDay, null, false).standing(delta)).as("another phase shows the regular season")
				.hasValueSatisfying(standing -> assertThat(standing.getMatchRecord()).isEqualTo("1 - 2 - 0"));
	}

	@Test
	void givenTwoMatchdays_whenPagingTheTables_thenTheLastOneIsTheCurrentTable() {
		// given
		var second = playAnotherRound();

		// when
		var pages = standingsService.matchdayPages(regular.getId(), null);

		// then
		assertThat(pages).extracting(page -> page.matchday().getId(), StandingsService.MatchdayPage::current)
				.containsExactly(org.assertj.core.groups.Tuple.tuple(matchday.getId(), false), org.assertj.core.groups.Tuple.tuple(second.getId(), true));
		assertThat(standingsService.standingsThrough(second, null)).as("table of the last matchday")
				.usingRecursiveFieldByFieldElementComparatorOnFields("points", "wins", "losses", "winsAgainstTied", "buchholz")
				.isEqualTo(standingsService.officialStandings(regular.getId(), null));
		assertThat(standingsService.standingsThrough(matchday, null)).as("table after the first matchday")
				.allSatisfy(standing -> assertThat(standing.getPlayed()).isLessThanOrEqualTo(2));
	}

	@Test
	void givenByesOfLaterMatchdays_whenPagingTheTables_thenTheLastMatchdayLeavesThemOut() {
		// given
		var stored = entityManager.find(Matchday.class, matchday.getId());
		var later = new Matchday(stored.getPhase(), "Test_SwissOrder later " + id, stored.getSortIndex() + 5);
		entityManager.persist(later);
		var bye = new Match(later, entityManager.find(Team.class, delta.getId()), null);
		bye.setBye(true);
		matchRepository.saveAndFlush(bye);

		// when
		var pages = standingsService.matchdayPages(regular.getId(), null);

		// then
		assertThat(pages).extracting(StandingsService.MatchdayPage::label, StandingsService.MatchdayPage::current)
				.containsExactly(org.assertj.core.groups.Tuple.tuple(stored.getLabel(), false),
						org.assertj.core.groups.Tuple.tuple("Current table", true));
		assertThat(standingsService.standingsThrough(stored, null)).filteredOn(row -> row.getTeam().getId().equals(delta.getId()))
				.singleElement().satisfies(row -> assertThat(row.getWins()).as("no win from the later bye").isZero());
		assertThat(standingsService.officialStandings(regular.getId(), null)).filteredOn(row -> row.getTeam().getId().equals(delta.getId()))
				.singleElement().satisfies(row -> assertThat(row.getWins()).as("the current table counts it").isEqualTo(1));
	}

	@Test
	void givenGroupsWithTheirOwnMatchdayUnderOneSortOrder_whenPagingTheCombinedTable_thenTheyCountTogether() {
		// given
		var second = playAnotherRound();
		var phase = second.getPhase();
		phase.setLayout(PhaseLayout.GROUPS);
		phase.setFormat(SeasonFormat.LEAGUE);
		var groupA = new SeasonPhaseGroup(phase, "Test Group A", 0);
		var groupB = new SeasonPhaseGroup(phase, "Test Group B", 1);
		entityManager.persist(groupA);
		entityManager.persist(groupB);
		var first = entityManager.find(Matchday.class, matchday.getId());
		first.setGroup(groupA);
		second.setGroup(groupB);
		second.setSortIndex(first.getSortIndex());
		entityManager.flush();

		// when
		var combined = standingsService.matchdayPages(phase.getId(), null);

		// then
		assertThat(combined).as("one page for both groups").singleElement()
				.satisfies(page -> assertThat(page.label()).contains(first.getLabel(), second.getLabel()));
		assertThat(standingsService.standingsThrough(first, null)).as("matches of both groups")
				.usingRecursiveFieldByFieldElementComparatorOnFields("points", "wins", "losses")
				.isEqualTo(standingsService.officialStandings(phase.getId(), null));
		first.setGroup(null);
		assertThat(standingsService.matchdayPages(phase.getId(), null)).as("a shared matchday and one of a group").hasSize(1);
		assertThat(standingsService.matchdayPages(phase.getId(), groupB.getId())).as("only the matchday on which the group has a result")
				.extracting(page -> page.matchday().getId()).containsExactly(second.getId());
	}

	@Test
	void givenGroups_whenReadingTheTableBeforeAMatchday_thenEachGroupStartsWithItsOwnFirstResult() {
		// given
		var second = playAnotherRound();
		var phase = second.getPhase();
		phase.setLayout(PhaseLayout.GROUPS);
		phase.setFormat(SeasonFormat.LEAGUE);
		var played = seasonPhaseGroupRepository.save(new SeasonPhaseGroup(phase, "Test A " + id, 1));
		var waiting = seasonPhaseGroupRepository.save(new SeasonPhaseGroup(phase, "Test B " + id, 2));
		phaseTeamRepository.findByPhaseId(phase.getId()).forEach(row -> row.setGroup(played));
		entityManager.flush();

		// when / then
		assertThat(standingsService.standingsBefore(second, played.getId())).as("group with results").hasSize(4);
		assertThat(standingsService.standingsBefore(second, waiting.getId())).as("group without results").isEmpty();
	}

	/** Delta beats Alpha, which would change the order of the first matchday. */
	private Matchday playAnotherRound() {
		var second = testHelper.createMatchdayInRegularPhase(seasonRepository.findById(season.getId()).orElseThrow(),
				"Test_SwissOrder MD2 " + id, 2);
		play(second, delta, alpha, 90, 10);
		entityManager.flush();
		entityManager.clear();
		return entityManager.find(Matchday.class, second.getId());
	}

	private void play(Matchday matchday, Team home, Team away, int homeScore, int awayScore) {
		var match = testHelper.createMatch(matchday, home, away);
		match.setHomeScore(homeScore);
		match.setAwayScore(awayScore);
		matchRepository.save(match);
		testHelper.createRace(matchday, match);
	}
}
