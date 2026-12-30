package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceOutcome;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class DriverOrganisationRuleIT {

	@Autowired private DriverOrganisationRule rule;
	@Autowired private SeasonManagementService seasonManagementService;
	@Autowired private PlayoffService playoffService;
	@Autowired private TestHelper testHelper;
	@Autowired private SeasonRepository seasonRepository;
	@Autowired private RaceLineupRepository lineups;
	@Autowired private RaceResultRepository results;
	@Autowired private EntityManager entityManager;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private Season season;
	private Team main;
	private Team subOne;
	private Team subTwo;
	private Team rival;
	private Team third;
	private Driver driver;
	private Race firstRace;
	private Race secondRace;

	@BeforeEach
	void createSeasonWithTwoRaces() {
		season = testHelper.createSeason("Test_Organisation_" + id);
		main = testHelper.createTeam("Test Organisation Main " + id, "Test_OM_" + id);
		subOne = testHelper.createSubTeam("Test Organisation One " + id, "Test_O1_" + id, main);
		subTwo = testHelper.createSubTeam("Test Organisation Two " + id, "Test_O2_" + id, main);
		rival = testHelper.createTeam("Test Organisation Rival " + id, "Test_OR_" + id);
		third = testHelper.createTeam("Test Organisation Third " + id, "Test_OT_" + id);
		List.of(subOne, subTwo, rival, third).forEach(season::addTeam);
		season = seasonRepository.save(season);
		driver = testHelper.createDriver("Test_Org_" + id, "Test Organisation Driver");
		firstRace = createRace(season, 1);
		secondRace = createRace(season, 2);
	}

	@Test
	void givenNoResult_whenFieldedOrRegistered_thenEveryTeamIsAccepted() {
		// given
		testHelper.createSeasonDriver(season, driver, subOne);
		field(firstRace, subOne, false);

		// when / then
		assertThat(bound()).as("only results bind").isEmpty();
		assertAccepted(subOne);
		assertAccepted(rival);
	}

	@Test
	void givenAResult_whenStoredForTheSameOrganisation_thenAccepted() {
		// given
		start(firstRace, subOne);

		// when / then
		assertThat(bound()).containsExactly(subOne);
		assertAccepted(subOne);
		assertAccepted(subTwo);
		assertAccepted(main);
	}

	@Test
	void givenAResult_whenStoredForAnotherOrganisation_thenRefusedWithTheBoundTeam() {
		// given
		start(firstRace, subOne);
		var message = driver.getPsnId() + " already raced for " + subOne.getShortName()
				+ " this season and cannot race for another team";

		// when / then
		assertThatThrownBy(() -> rule.require(season, driver, rival, null))
				.isInstanceOf(BusinessRuleException.class).hasMessage(message);
		assertThatThrownBy(() -> rule.requireInAdmin(season, driver, rival, null))
				.isInstanceOf(BusinessRuleException.class)
				.hasMessage(message + ". The only option is a guest start in the race lineup");
	}

	@Test
	void givenAResultInAnotherSeason_whenStoredForAnotherTeam_thenAccepted() {
		// given
		var earlier = testHelper.createSeason("Test_Organisation_Earlier_" + id, 2025, 1);
		start(createRace(earlier, 1), subOne);

		// when / then
		assertThat(bound()).as("the rule counts per season").isEmpty();
		assertAccepted(rival);
	}

	@Test
	void givenAReplacedTeam_whenStoredForPredecessorOrSuccessor_thenBothCountAsOne() {
		// given
		start(firstRace, rival);
		var successor = replaceRival();

		// when / then
		assertAccepted(successor);
		assertAccepted(rival);
		assertRefused(third);
		start(secondRace, successor);
		assertThat(bound()).as("one team for predecessor and successor").hasSize(1);
		assertThat(rule.violations(season)).isEmpty();
	}

	@Test
	void givenAResultForTheSuccessor_whenStoredForTheReplacedTeam_thenAccepted() {
		// given
		var successor = replaceRival();
		start(firstRace, successor);

		// when / then
		assertAccepted(rival);
		assertRefused(third);
	}

	@Test
	void givenResultsForAReplacedSubTeamAndItsSuccessor_whenStoredForASisterTeam_thenAccepted() {
		// given
		start(firstRace, subTwo);
		start(secondRace, replace(subTwo, "Test_A_" + id));

		// when / then
		assertThat(bound()).as("the replaced team stands for both").containsExactly(subTwo);
		assertAccepted(subOne);
	}

	@Test
	void givenAGuestResult_whenStoredForAnotherOrganisation_thenAccepted() {
		// given
		testHelper.createSeasonDriver(season, driver, subOne);
		field(firstRace, rival, true);
		finish(firstRace);

		// when / then
		assertThat(bound()).as("a guest start binds neither to its team nor to the registration").isEmpty();
		assertAccepted(third);
	}

	@Test
	void givenADriverWhoDidNotStart_whenStoredForAnotherOrganisation_thenAccepted() {
		// given
		field(firstRace, subOne, false);
		var absent = new RaceResult(firstRace, driver, 0, 0, false);
		absent.setOutcome(RaceOutcome.DNS);
		results.save(absent);

		// when / then
		assertThat(bound()).as("DNS does not bind").isEmpty();
		assertAccepted(rival);
	}

	@Test
	void givenADisqualifiedDriver_whenStoredForAnotherOrganisation_thenRefused() {
		// given
		start(firstRace, subOne);
		results.findByRaceIdAndDriverId(firstRace.getId(), driver.getId()).orElseThrow().setDisqualified(true);

		// when / then
		assertRefused(rival);
	}

	@Test
	void givenAResultWithoutRow_whenRegistered_thenTheRegistrationBinds() {
		// given
		finish(firstRace);
		assertThat(bound()).as("no row and no registration").isEmpty();
		testHelper.createSeasonDriver(season, driver, main);

		// when / then
		assertThat(bound()).containsExactly(main);
		assertAccepted(subOne);
		assertRefused(rival);
	}

	@Test
	void givenAResultWithRow_whenRegisteredElsewhere_thenTheRowBinds() {
		// given
		testHelper.createSeasonDriver(season, driver, rival);
		start(firstRace, subOne);

		// when / then
		assertThat(bound()).containsExactly(subOne);
	}

	@Test
	void givenAnExceptedRace_whenChecking_thenOnlyTheOtherRacesBind() {
		// given
		start(firstRace, subOne);

		// when / then
		assertThat(rule.boundTeams(season, driver.getId(), firstRace.getId())).isEmpty();
		assertThatCode(() -> rule.require(season, driver, rival, firstRace.getId())).doesNotThrowAnyException();
		assertThatCode(() -> rule.requireInAdmin(season, driver, rival, firstRace.getId())).doesNotThrowAnyException();
		assertThatThrownBy(() -> rule.require(season, driver, rival, secondRace.getId()))
				.isInstanceOf(BusinessRuleException.class);
	}

	@Test
	void givenADriverWithTwoOrganisations_whenStored_thenOnlyAThirdIsRefused() {
		// given
		start(firstRace, subOne);
		start(secondRace, rival);

		// when / then
		assertThat(bound()).containsExactly(subOne, rival);
		assertAccepted(subTwo);
		assertAccepted(rival);
		assertRefused(third);
	}

	@Test
	void givenOneDriverWithTwoOrganisations_whenListingViolations_thenOnlyHeIsNamed() {
		// given
		start(firstRace, subOne);
		start(secondRace, rival);
		var loyal = testHelper.createDriver("Test_Org_Loyal_" + id, "Test Organisation Loyal");
		for (var race : List.of(firstRace, secondRace)) {
			lineups.save(new RaceLineup(race, loyal, race == firstRace ? subOne : subTwo));
			results.save(new RaceResult(race, loyal, 2, 2, false));
		}

		// when
		var violations = rule.violations(season);

		// then
		assertThat(violations).containsExactly(new DriverOrganisationRule.Violation(driver, List.of(subOne, rival)));
	}

	@Test
	void givenAResultWithoutRow_whenListingViolations_thenTheRegistrationNamesTheTeam() {
		// given
		testHelper.createSeasonDriver(season, driver, rival);
		finish(firstRace);
		start(secondRace, subOne);

		// when / then
		assertThat(rule.violations(season)).containsExactly(new DriverOrganisationRule.Violation(driver, List.of(subOne, rival)));
	}

	@Test
	void givenAGuestStartForAnotherOrganisation_whenListingViolations_thenItDoesNotCount() {
		// given
		start(firstRace, subOne);
		field(secondRace, rival, true);
		finish(secondRace);

		// when / then
		assertThat(rule.violations(season)).isEmpty();
	}

	@Test
	void givenRowsInOpenAndScoredRaces_whenListingOpenStarts_thenOnlyOpenOnesOfTheOrganisationAppear() {
		// given
		start(firstRace, subOne);
		field(secondRace, subTwo, false);
		field(createRace(season, 3), subOne, true);
		field(createRace(season, 4), rival, false);

		// when / then
		assertThat(rule.openStarts(season, driver.getId(), main)).as("no scored race, guest start or other organisation")
				.extracting(RaceLineup::getRace).containsExactly(secondRace);
	}

	@Test
	void givenARaceScoredByOthersOnly_whenListingOpenStarts_thenItIsNotOpen() {
		// given
		field(firstRace, subOne, false);
		results.save(new RaceResult(firstRace, testHelper.createDriver("Test_Org_Other_" + id, "Test Other"), 1, 1, false));

		// when / then
		assertThat(rule.openStarts(season, driver.getId(), subOne)).isEmpty();
	}

	@Test
	void givenAWalkover_whenListingOpenStarts_thenItsRaceIsNotOpen() {
		// given
		field(firstRace, subOne, false);
		field(secondRace, subOne, false);
		firstRace.getMatch().setWalkoverTeam(rival);

		// when / then
		assertThat(openStartsAfterReload()).containsExactly(secondRace.getId());
	}

	@Test
	void givenAQuickScoredMatch_whenListingOpenStarts_thenItsRaceIsNotOpen() {
		// given
		field(firstRace, subOne, false);
		field(secondRace, subOne, false);
		firstRace.getMatch().setHomeScore(30);
		firstRace.getMatch().setAwayScore(10);

		// when / then
		assertThat(openStartsAfterReload()).containsExactly(secondRace.getId());
	}

	@Test
	void givenAMatchWithOneScoredLeg_whenListingOpenStarts_thenTheOtherLegStaysOpen() {
		// given
		var otherLeg = testHelper.createRace(firstRace.getMatchday(), firstRace.getMatch());
		start(firstRace, subOne);
		field(otherLeg, subOne, false);
		firstRace.getMatch().setHomeScore(30);
		firstRace.getMatch().setAwayScore(10);

		// when / then
		assertThat(openStartsAfterReload()).as("the aggregated score of the first leg decides nothing")
				.containsExactly(otherLeg.getId());
	}

	@Test
	void givenAPlayoffMatchup_whenItIsDecided_thenItsUnplayedLegIsNoLongerOpen() {
		// given
		var matchup = testHelper.createPlayoffInPhase(season, "Test Organisation Playoff " + id, 4)
				.getRounds().getFirst().getMatchups().getFirst();
		matchup.setTeam1(subOne);
		matchup.setTeam2(rival);
		var leg = playoffService.addRaceToMatchup(matchup.getId(), null, null, Instant.parse("2035-02-10T20:00:00Z"));
		field(leg, subOne, false);
		assertThat(openStartsAfterReload()).as("before the decision").containsExactly(leg.getId());

		// when
		var decided = entityManager.find(PlayoffMatchup.class, matchup.getId());
		decided.setWinner(decided.getTeam1());

		// then
		assertThat(openStartsAfterReload()).as("after the decision").isEmpty();
	}

	@Test
	void givenStartsForATeamAndItsSister_whenTheTeamIsReplaced_thenNoViolationAppears() {
		// given
		start(firstRace, subOne);
		start(secondRace, subTwo);

		// when
		replace(subOne, "Test_ON_" + id);

		// then
		assertThat(rule.violations(season)).isEmpty();
	}

	@Test
	void givenOtherDriversAndSeasons_whenLoadingResultsOfADriver_thenOnlyHisResultsOfTheSeasonAppear() {
		// given
		start(firstRace, subOne);
		results.save(new RaceResult(secondRace, testHelper.createDriver("Test_Org_Other_" + id, "Test Other"), 1, 1, false));
		finish(createRace(testHelper.createSeason("Test_Organisation_Next_" + id), 1));

		// when / then
		assertThat(results.findByDriverIdAndRaceMatchdaySeasonId(driver.getId(), season.getId()))
				.extracting(result -> result.getRace().getId()).containsExactly(firstRace.getId());
	}

	private List<UUID> openStartsAfterReload() {
		entityManager.flush();
		entityManager.clear();
		season = seasonRepository.findById(season.getId()).orElseThrow();
		return rule.openStarts(season, driver.getId(), subOne).stream().map(row -> row.getRace().getId()).toList();
	}

	private Race createRace(Season owner, int number) {
		var matchday = testHelper.createMatchdayInRegularPhase(owner, "Test_Organisation MD" + number + " " + id, number);
		return testHelper.createRace(matchday, testHelper.createMatch(matchday, subOne, rival));
	}

	private void start(Race race, Team team) {
		field(race, team, false);
		finish(race);
	}

	private void field(Race race, Team team, boolean guest) {
		lineups.save(new RaceLineup(race, driver, team, guest));
	}

	private void finish(Race race) {
		results.save(new RaceResult(race, driver, 1, 1, false));
	}

	private Team replaceRival() {
		return replace(rival, "Test_ON_" + id);
	}

	private Team replace(Team replaced, String shortName) {
		var successor = testHelper.createTeam("Test Organisation Next " + id, shortName);
		seasonManagementService.replaceTeam(season.getId(), replaced.getId(), successor.getId(), LocalDate.of(2026, 6, 1));
		entityManager.flush();
		season = seasonRepository.findById(season.getId()).orElseThrow();
		entityManager.refresh(season);
		return successor;
	}

	private List<Team> bound() {
		return rule.boundTeams(season, driver.getId(), null);
	}

	private void assertAccepted(Team team) {
		assertThatCode(() -> rule.require(season, driver, team, null)).as(team.getShortName()).doesNotThrowAnyException();
		assertThatCode(() -> rule.requireInAdmin(season, driver, team, null)).as(team.getShortName()).doesNotThrowAnyException();
	}

	private void assertRefused(Team team) {
		assertThatThrownBy(() -> rule.require(season, driver, team, null)).as(team.getShortName())
				.isInstanceOf(BusinessRuleException.class);
	}
}
