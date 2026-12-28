package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.admin.dto.DataAuditFinding;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Car;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.MatchdayPick;
import org.ctc.domain.model.MatchdayPickDecision;
import org.ctc.domain.model.MatchdayPickRevision;
import org.ctc.domain.model.PickDecisionKind;
import org.ctc.domain.model.PickInitialFuel;
import org.ctc.domain.model.PickPayload;
import org.ctc.domain.model.PickTyre;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TimeProgressionMode;
import org.ctc.domain.model.Track;
import org.ctc.domain.repository.CarRepository;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.MatchdayPickDecisionRepository;
import org.ctc.domain.repository.MatchdayPickRepository;
import org.ctc.domain.repository.MatchdayPickRevisionRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.TrackRepository;
import org.ctc.domain.service.MatchService;
import org.ctc.domain.service.PickReservationService;
import org.ctc.domain.service.RaceService;
import org.ctc.live.LiveMode;
import org.ctc.live.LiveTelemetryMemory;
import org.ctc.live.model.LiveLegState;
import org.ctc.live.repository.LiveLegStateRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class HomeSideSwapServiceIT {

	private static final Instant RACED = Instant.parse("2026-11-02T19:00:00Z");

	@Autowired private HomeSideSwapService swaps;
	@Autowired private TestHelper helper;
	@Autowired private MatchService matchService;
	@Autowired private RaceService raceService;
	@Autowired private DataAuditService audit;
	@Autowired private MatchdayPickAdminService pickReviews;
	@Autowired private PickReservationService reservations;
	@Autowired private MatchRepository matches;
	@Autowired private RaceRepository races;
	@Autowired private CarRepository cars;
	@Autowired private TrackRepository tracks;
	@Autowired private MatchdayPickRepository picks;
	@Autowired private MatchdayPickRevisionRepository revisions;
	@Autowired private MatchdayPickDecisionRepository decisions;
	@Autowired private LiveLegStateRepository liveStates;
	@Autowired private LiveTelemetryMemory telemetry;
	@Autowired private EntityManager entityManager;

	private TestHelper.SeasonFixture fixture;
	private Team home;
	private Team away;
	private Track track;
	private Car car;

	@BeforeEach
	void createMatch() {
		String id = UUID.randomUUID().toString().substring(0, 7);
		fixture = helper.createFullSeasonFixture("THS" + id);
		home = fixture.homeTeam();
		away = fixture.awayTeam();
		track = tracks.save(new Track("Test swap track " + id));
		car = cars.save(new Car("Test swap", "Car " + id));
		fixture.season().getTracks().add(track);
		fixture.season().getCars().add(car);
		reload();
	}

	@AfterEach
	void forgetTelemetry() {
		telemetry.forget(fixture.race().getId());
	}

	@Test
	void givenAQuickScoredMatchWithTwoRaces_whenSwapped_thenEveryRaceAndTheScoreTurn() {
		// given
		var match = twoRaces();
		var before = legs(match);
		raceService.quickScore(before.stream().filter(race -> !race.hasTeamOverrides()).findFirst().orElseThrow().getId(), 90, 50);
		var homes = before.stream().collect(java.util.stream.Collectors.toMap(Race::getId, race -> race.getHomeTeam().getId()));
		reload();

		// when
		var swapped = swaps.swapMatch(match.getId());
		reload();

		// then
		assertThat(swapped.message()).startsWith(away.getShortName() + " is at home in race 1 now");
		var stored = matches.findById(match.getId()).orElseThrow();
		assertThat(List.of(stored.getHomeTeam().getId(), stored.getAwayTeam().getId())).containsExactly(away.getId(), home.getId());
		assertThat(List.of(stored.getHomeScore(), stored.getAwayScore())).as("points stay with their teams").containsExactly(50, 90);
		assertThat(legs(match)).allSatisfy(race -> {
			assertThat(race.getHomeTeam().getId()).as("the other team").isNotEqualTo(homes.get(race.getId()));
			assertThat(race.getAwayTeam().getId()).isEqualTo(homes.get(race.getId()));
		});
		assertThat(pairingFindings()).isEmpty();

		// when
		swaps.swapMatch(match.getId());
		reload();

		// then
		assertThat(legs(match)).as("a second swap restores the sides").allSatisfy(race ->
				assertThat(race.getHomeTeam().getId()).isEqualTo(homes.get(race.getId())));
	}

	@Test
	void givenAWalkover_whenSwapped_thenTheSameTeamForfeitsAndItsOpponentKeepsThePoints() {
		// given
		matchService.updateWalkover(fixture.match().getId(), home.getId());
		reload();
		int pointsOfWinner = match().getOfficialAwayScore();

		// when
		swaps.swapMatch(fixture.match().getId());
		reload();

		// then
		assertThat(match().getWalkoverTeam().getId()).isEqualTo(home.getId());
		assertThat(match().getOfficialHomeScore()).isEqualTo(pointsOfWinner);
		assertThat(match().getOfficialAwayScore()).isZero();
	}

	@Test
	void givenAByeOrAnUnknownOpponent_whenSwapped_thenRefused() {
		// given
		var day = helper.createMatchday(fixture.season(), "Test swap bye", 2);
		var bye = matchService.createMatchWithLegs(day, home, null, true);
		var open = matchService.createMatchWithLegs(day, away, null, false);

		// when / then
		for (var match : List.of(bye, open)) {
			assertThatThrownBy(() -> swaps.swapMatch(match.getId())).isInstanceOf(BusinessRuleException.class)
					.hasMessage("Home and away can only be swapped between two teams");
		}
	}

	@Test
	void givenTheAwayTeamUsedTheTrackOrTheCarAtHome_whenSwapped_thenRefusedNamingItUnlessTheSeasonAllowsIt() {
		// given
		var other = twoRaces();
		var otherLeg = legs(other).stream().filter(race -> race.getHomeTeam().getId().equals(away.getId())).findFirst().orElseThrow();
		otherLeg.setTrack(tracks.findById(track.getId()).orElseThrow());
		race().setTrack(otherLeg.getTrack());
		reload();

		// when / then
		assertThatThrownBy(() -> swaps.swapMatch(fixture.match().getId())).isInstanceOf(BusinessRuleException.class)
				.hasMessage(away.getShortName() + " has already used " + track.getName() + " this season");

		// given
		reload();
		var used = races.findById(otherLeg.getId()).orElseThrow();
		used.setTrack(null);
		used.setCar(cars.findById(car.getId()).orElseThrow());
		race().setTrack(null);
		race().setCar(used.getCar());
		reload();

		// when / then
		assertThatThrownBy(() -> swaps.swapMatch(fixture.match().getId())).isInstanceOf(BusinessRuleException.class)
				.hasMessage(away.getShortName() + " has already used " + car.getDisplayName() + " this season");

		// when
		reload();
		match().getMatchday().getSeason().setHomeSelectionsOnce(false);
		swaps.swapMatch(fixture.match().getId());

		// then
		assertThat(race().getHomeTeam().getId()).isEqualTo(away.getId());
	}

	@Test
	void givenPicksOfTheHomeTeam_whenSwapped_thenRefusedUntilTheyAreClosedAndApproved() {
		// given
		match().getMatchday().setPicksOpen(true);
		reload();

		// when / then
		assertThatThrownBy(() -> swaps.swapMatch(fixture.match().getId())).isInstanceOf(BusinessRuleException.class)
				.hasMessage("Picks are open and %s can still pick for the race. Close the picks of %s first"
						.formatted(home.getShortName(), fixture.matchday().getLabel()));

		// given
		reload();
		match().getMatchday().setPicksOpen(false);
		var pick = submittedPick();

		// when / then
		assertThatThrownBy(() -> swaps.swapMatch(fixture.match().getId())).isInstanceOf(BusinessRuleException.class)
				.hasMessage("The pick of %s for the race is not approved yet. Approve it first".formatted(home.getShortName()));

		// given
		var approved = picks.findById(pick.getId()).orElseThrow();
		approved.approve(1);
		decisions.save(new MatchdayPickDecision(approved, PickDecisionKind.APPROVE, approved.getVersion(), "test-manager", "Test approval", RACED, null));
		reload();

		// when
		swaps.swapMatch(fixture.match().getId());
		reload();

		// then
		assertThat(race().getHomeTeam().getId()).isEqualTo(away.getId());
		assertThat(picks.findById(pick.getId()).orElseThrow().getTeam().getId()).as("the pick stays with its team").isEqualTo(home.getId());
		assertThat(findings(DataAuditFinding.Category.PRIVATE_PICKS)).isEmpty();
		var review = pickReviews.detail(fixture.race().getId()).row();
		assertThat(review.actions()).as("nothing is left to decide").isEmpty();
		var race = race();
		var saved = raceService.saveRace(race.getId(), race.getMatchday().getId(), away.getId(), home.getId(), track.getId(), car.getId(),
				null, null, null, null, null, null, null, null, null, null, null, null);
		assertThat(saved.success()).as(saved.message()).isTrue();
	}

	@Test
	void givenAFinishedRaceWithAPickNobodyApproved_whenSwapped_thenThePickReservesNothingAnyMore() {
		// given
		submittedPick();
		match().setHomeScore(10);
		match().setAwayScore(20);
		reload();
		assertThat(reservations.pending(fixture.season().getId(), false)).hasSize(1);
		reload();

		// when
		swaps.swapMatch(fixture.match().getId());
		reload();

		// then
		assertThat(reservations.pending(fixture.season().getId(), false)).isEmpty();
		assertThat(findings(DataAuditFinding.Category.PRIVATE_PICKS)).isEmpty();
	}

	@Test
	void givenLiveTelemetryOfTheRace_whenSwapped_thenRefused() {
		// given
		telemetry.remember(fixture.race().getId(), Map.of(UUID.randomUUID(), 1), Set.of(), false, null);

		// when / then
		assertThatThrownBy(() -> swaps.swapMatch(fixture.match().getId())).isInstanceOf(BusinessRuleException.class)
				.hasMessage("Live scoring of the race is running. Save its results first");
	}

	@Test
	void givenEnteredLivePositions_whenSwapped_thenOnlyRecentOnesRefuseIt() {
		// given
		var state = new LiveLegState(fixture.race().getId());
		state.revise(LiveMode.MANUAL, Instant.now());
		liveStates.saveAndFlush(state);

		// when / then
		assertThatThrownBy(() -> swaps.swapMatch(fixture.match().getId())).isInstanceOf(BusinessRuleException.class)
				.hasMessageContaining("Live scoring");

		// given
		reload();
		var old = liveStates.findByRaceId(fixture.race().getId()).orElseThrow();
		old.revise(LiveMode.MANUAL, Instant.now().minus(2, ChronoUnit.HOURS));
		reload();

		// when
		swaps.swapMatch(fixture.match().getId());

		// then
		assertThat(race().getHomeTeam().getId()).isEqualTo(away.getId());
	}

	private MatchdayPick submittedPick() {
		var race = race();
		var season = race.getMatchday().getSeason();
		var payload = new PickPayload(track.getId(), car.getId(), null, 12, 2, 3, 4, PickInitialFuel.DEFAULT, 1,
				TimeProgressionMode.MULTIPLIER, 0, "Test weather", "Sunset", Set.of(PickTyre.RS), Set.of());
		var pick = new MatchdayPick(race, season, race.getHomeTeam());
		pick.submit();
		picks.save(pick);
		revisions.save(new MatchdayPickRevision(pick, 1, payload, RACED, "12345", UUID.randomUUID(), 1));
		reload();
		return pick;
	}

	private Match twoRaces() {
		var day = helper.createMatchday(fixture.season(), "Test swap MD 2", 2);
		day.getPhase().setLegs(2);
		return matchService.createMatchWithLegs(day, home, away, false);
	}

	private Match match() {
		return matches.findById(fixture.match().getId()).orElseThrow();
	}

	private Race race() {
		return races.findById(fixture.race().getId()).orElseThrow();
	}

	private List<Race> legs(Match match) {
		return races.findByMatchId(match.getId());
	}

	private void reload() {
		entityManager.flush();
		entityManager.clear();
	}

	private List<DataAuditFinding> pairingFindings() {
		return findings(DataAuditFinding.Category.PAIRING).stream().filter(finding -> finding.subject().contains(fixture.season().getName())).toList();
	}

	private List<DataAuditFinding> findings(DataAuditFinding.Category category) {
		return audit.audit().sections().stream().filter(section -> section.category() == category)
				.flatMap(section -> section.findings().stream()).toList();
	}
}
