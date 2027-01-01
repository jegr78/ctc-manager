package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.ctc.TestHelper;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.PsnAlias;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.RosterRequest;
import org.ctc.domain.model.RosterRequestKind;
import org.ctc.domain.model.RosterRequestStatus;
import org.ctc.domain.model.RosterRequestValues;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.Team;
import org.ctc.domain.picks.ManagementPickActor;
import org.ctc.domain.picks.RosterChange;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.RosterRequestRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.service.RosterAssessor.Assessment;
import org.ctc.domain.service.RosterAssessor.Assessment.State;
import org.ctc.domain.service.RosterDecisionService.Outcome;
import org.ctc.domain.service.RosterDecisionService.Shown;
import org.ctc.testsupport.ConcurrentAttempts;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@Tag("integration")
@RecordApplicationEvents
class RosterDecisionServiceIT {

	private static final ManagementPickActor ADMIN = new ManagementPickActor("test-admin");
	private static final String ACCOUNT = "60000000000000006";

	@Autowired private RosterDecisionService service;
	@Autowired private RosterAssessor assessor;
	@Autowired private DriverTransferService transfers;
	@Autowired private TestHelper helper;
	@Autowired private TransactionTemplate tx;
	@Autowired private Clock clock;
	@Autowired private RosterRequestRepository requests;
	@Autowired private SeasonRepository seasons;
	@Autowired private SeasonDriverRepository registrations;
	@Autowired private DriverRepository drivers;
	@Autowired private RaceLineupRepository lineups;
	@Autowired private RaceResultRepository results;
	@Autowired private ApplicationEvents events;

	private final String id = UUID.randomUUID().toString().substring(0, 6);
	private final String newId = "Zyx" + id;
	private Season season;
	private Team main;
	private Team sub;
	private Team rival;
	private Driver driver;
	private Driver other;
	private Race race;

	@BeforeEach
	void createSeasonWithTwoOrganisations() {
		tx.executeWithoutResult(status -> {
			season = helper.createSeason("Test_Decisions_" + id);
			main = helper.createTeam("Test Decisions Main " + id, "TDM" + id);
			sub = helper.createSubTeam("Test Decisions Sub " + id, "TDS" + id, main);
			rival = helper.createTeam("Test Decisions Rival " + id, "TDR" + id);
			List.of(sub, rival).forEach(season::addTeam);
			season = seasons.saveAndFlush(season);
			driver = helper.createDriver("Kestrel" + id, "Test Decisions Driver");
			other = helper.createDriver("Wombat" + id, "Test Decisions Other");
			var matchday = helper.createMatchdayInRegularPhase(season, "Test_Decisions MD " + id, 1);
			race = helper.createRace(matchday, helper.createMatch(matchday, sub, rival));
		});
	}

	@AfterEach
	void restoreTheSharedDatabase() {
		for (var created : List.of(newId, "Kestrul" + id)) drivers.findByPsnId(created).ifPresent(helper::created);
		helper.deleteCreated();
	}

	@Test
	void givenAFreeDriver_whenApproved_thenRegisteredForTheMainTeamAndAnnounced() {
		// given
		var request = add(main, driver);
		var before = clock.instant().truncatedTo(ChronoUnit.MICROS);

		// when
		var message = approve(request);

		// then
		assertThat(message).isEqualTo(driver.getPsnId() + " joined the roster of " + main.getShortName());
		assertRegistered(driver.getId(), main);
		var decided = stored(request);
		assertDecided(decided, RosterRequestStatus.APPROVED);
		assertThat(decided.getDecidedBy()).isEqualTo("test-admin");
		assertThat(decided.getDecidedAt()).isBetween(before, clock.instant());
		assertAnnounced(request);
	}

	@Test
	void givenNewFreeReturningAndMovedDriver_whenApprovedWithAnAccount_thenAllAreLinked() {
		// given
		var fresh = add(main, newId);
		register(other, rival);
		var moved = add(main, other);
		var free = add(main, driver);

		// when
		service.approve(shown(fresh), null, true, null, ACCOUNT + "1", ADMIN);
		service.approve(shown(moved), null, false, rival.getId(), ACCOUNT + "2", ADMIN);
		service.approve(shown(free), null, false, null, " " + ACCOUNT + "3 ", ADMIN);

		// then
		assertThat(drivers.findByPsnId(newId).orElseThrow().getDiscordUserId()).isEqualTo(ACCOUNT + "1");
		assertThat(drivers.findById(other.getId()).orElseThrow().getDiscordUserId()).isEqualTo(ACCOUNT + "2");
		assertThat(drivers.findById(driver.getId()).orElseThrow().getDiscordUserId()).isEqualTo(ACCOUNT + "3");

		// given
		tx.executeWithoutResult(status -> registrations.findBySeasonIdAndDriverId(season.getId(), driver.getId()).orElseThrow().setInRoster(false));
		tx.executeWithoutResult(status -> drivers.findById(driver.getId()).orElseThrow().setDiscordUserId(null));
		var back = request(main, RosterRequestKind.BRING_BACK, driver, null, null);

		// when
		service.approve(shown(back), null, false, null, ACCOUNT + "3", ADMIN);

		// then
		assertThat(drivers.findById(driver.getId()).orElseThrow().getDiscordUserId()).isEqualTo(ACCOUNT + "3");
	}

	@Test
	void givenAccountOfAnotherDriver_whenApproved_thenRefusedAndNothingIsStored() {
		// given
		tx.executeWithoutResult(status -> drivers.findById(other.getId()).orElseThrow().setDiscordUserId(ACCOUNT + "4"));
		var fresh = add(main, newId);

		// when / then
		assertRefused(() -> service.approve(shown(fresh), null, true, null, ACCOUNT + "4", ADMIN), "This Discord account belongs to " + other.getPsnId());
		assertThat(stored(fresh).getStatus()).isEqualTo(RosterRequestStatus.OPEN);
		assertThat(drivers.findByPsnId(newId)).isEmpty();
	}

	@Test
	void givenLinkedDriverChosenForANewOne_whenApproved_thenHisAccountStaysAndADifferentOneIsRefused() {
		// given
		tx.executeWithoutResult(status -> drivers.findById(driver.getId()).orElseThrow().setDiscordUserId(ACCOUNT + "5"));
		var request = add(main, newId);

		// when / then
		assertRefused(() -> service.approve(shown(request), driver.getId(), false, null, ACCOUNT + "6", ADMIN),
				driver.getPsnId() + " has another Discord account. Change it on the driver page");
		service.approve(shown(request), driver.getId(), false, null, "", ADMIN);
		assertThat(drivers.findById(driver.getId()).orElseThrow().getDiscordUserId()).isEqualTo(ACCOUNT + "5");
	}

	@Test
	void givenLinkedDriverWhoNeedsAMove_whenChosenWithAnAccount_thenNoAccountIsStoredAndTheAdminChoosesAgain() {
		// given
		register(driver, rival);
		var request = add(main, newId);

		// when
		var approval = service.approve(shown(request), driver.getId(), false, null, ACCOUNT + "7", ADMIN);

		// then
		assertThat(approval.decided()).isFalse();
		assertThat(approval.message()).endsWith(". Choose the Discord account again");
		assertThat(drivers.findById(driver.getId()).orElseThrow().getDiscordUserId()).isNull();
	}

	@Test
	void givenANewDriver_whenApproved_thenCreatedWithHisDisplayNameAndRegistered() {
		// given
		var request = request(main, RosterRequestKind.ADD, null, newId, "Test New");

		// when
		var message = approve(request);

		// then
		var created = drivers.findByPsnId(newId).orElseThrow();
		assertThat(message).isEqualTo(newId + " joined the roster of " + main.getShortName());
		assertThat(created.getNickname()).isEqualTo("Test New");
		assertRegistered(created.getId(), main);
		assertThat(stored(request).getDriver().getId()).isEqualTo(created.getId());
		assertDecided(stored(request), RosterRequestStatus.APPROVED);
	}

	@Test
	void givenANewDriverWithSimilarNames_whenApproved_thenOnlyAnExplicitChoiceCreatesHim() {
		// given
		var request = add(main, "Kestrul" + id);
		var shown = shown(request);

		// when / then
		assertRefused(() -> service.approve(shown, null, false, null, null, ADMIN),
				"Kestrul" + id + ": choose an existing driver or create a new one");
		assertOpen(request);
		assertThat(drivers.findByPsnId("Kestrul" + id)).isEmpty();
		assertNothingAnnounced();

		// when
		service.approve(shown, null, true, null, null, ADMIN);

		// then
		var created = drivers.findByPsnId("Kestrul" + id).orElseThrow();
		assertThat(created.getNickname()).as("without a display name").isEqualTo("Kestrul" + id);
		assertRegistered(created.getId(), main);
	}

	@Test
	void givenANewDriver_whenLinkedToAFreeOne_thenThatOneIsRegisteredUnderHisOwnName() {
		// given
		var request = add(main, "Kestrul" + id);

		// when
		var message = service.approve(shown(request), driver.getId(), false, null, null, ADMIN).message();

		// then
		assertThat(message).isEqualTo(driver.getPsnId() + " joined the roster of " + main.getShortName());
		assertRegistered(driver.getId(), main);
		assertThat(drivers.findByPsnId("Kestrul" + id)).isEmpty();
		assertThat(aliases(driver)).as("a linked name becomes no alias, as in a lineup").isEmpty();
		assertThat(stored(request).getDriver().getId()).isEqualTo(driver.getId());
		assertDecided(stored(request), RosterRequestStatus.APPROVED);
		assertAnnounced(request);
	}

	@Test
	void givenANewDriver_whenLinkedToOneOfAnotherOrganisation_thenTheMoveStillNeedsAConfirmation() {
		// given
		register(driver, rival);
		var request = add(main, "Kestrul" + id);

		// when
		var message = service.approve(shown(request), driver.getId(), false, rival.getId(), null, ADMIN).message();

		// then
		var move = driver.getPsnId() + " moves from " + rival.getShortName() + " to " + main.getShortName();
		assertThat(message).isEqualTo("The request now names the linked driver and stays open. Confirm the move first: " + move);
		assertOpen(request);
		assertThat(stored(request).getDriver().getId()).isEqualTo(driver.getId());
		assertRegistered(driver.getId(), rival);
		assertThat(assess(request)).extracting(Assessment::state, Assessment::text).containsExactly(State.MOVE, move);
		assertNothingAnnounced();

		// when
		service.approve(shown(request), null, false, rival.getId(), null, ADMIN);

		// then
		assertRegistered(driver.getId(), main);
		assertDecided(stored(request), RosterRequestStatus.APPROVED);
	}

	@Test
	void givenANewDriver_whenLinkedToOneBoundElsewhereOrAlreadyInTheRoster_thenRefusedAndNoLinkIsStored() {
		// given
		register(driver, rival);
		score(driver);
		register(other, sub);
		var request = add(main, newId);
		var shown = shown(request);

		// when / then
		assertRefused(() -> service.approve(shown, driver.getId(), false, rival.getId(), null, ADMIN), driver.getPsnId() + " already raced for "
				+ rival.getShortName() + " this season and cannot race for another team. The only option is a guest start in the race lineup");
		assertRefused(() -> service.approve(shown, other.getId(), false, null, null, ADMIN), other.getPsnId() + " is already in the roster");
		assertOpen(request);
		assertThat(stored(request).getDriver()).isNull();
	}

	@Test
	void givenARequestForAKnownDriver_whenLinked_thenRefused() {
		// given
		var request = add(main, driver);

		// when / then
		assertRefused(() -> service.approve(shown(request), other.getId(), false, null, null, ADMIN),
				driver.getPsnId() + ": only a new driver can be linked to an existing one");
		assertOpen(request);
	}

	@Test
	void givenAMove_whenApproved_thenOnlyWithTheTeamHeLeavesNow() {
		// given
		register(driver, rival);
		var request = add(main, driver);
		var shown = shown(request);
		var refusal = "Confirm that " + driver.getPsnId() + " moves from " + rival.getShortName() + " to " + main.getShortName();

		// when / then
		assertRefused(() -> service.approve(shown, null, false, null, null, ADMIN), refusal);
		assertRefused(() -> service.approve(shown, null, false, sub.getId(), null, ADMIN), refusal);
		assertThat(service.approveAll(List.of(shown), ADMIN))
				.isEqualTo(new Outcome(0, List.of(driver.getPsnId() + ": decide this request on its own")));
		assertOpen(request);
		assertRegistered(driver.getId(), rival);
		assertNothingAnnounced();

		// when
		var message = service.approve(shown, null, false, rival.getId(), null, ADMIN).message();

		// then
		assertThat(message).isEqualTo(driver.getPsnId() + " moved from " + rival.getShortName() + " to " + main.getShortName());
		assertRegistered(driver.getId(), main);
	}

	@Test
	void givenADriverInAStoredLineupElsewhere_whenApproved_thenRefusedWithTheReason() {
		// given
		register(driver, rival);
		tx.executeWithoutResult(status -> lineups.save(new RaceLineup(race, driver, rival)));
		var request = add(main, driver);

		// when / then
		assertRefused(() -> service.approve(shown(request), null, false, rival.getId(), null, ADMIN), driver.getPsnId() + " is in the lineup of "
				+ rival.getShortName() + " for " + race.getMatchday().getLabel() + ". Take him out there first");
		assertOpen(request);
	}

	@Test
	void givenAFormerDriver_whenBroughtBack_thenInTheRosterAgainForHisTeam() {
		// given
		register(driver, sub);
		tx.executeWithoutResult(status -> registration(driver.getId()).orElseThrow().setInRoster(false));
		var request = request(main, RosterRequestKind.BRING_BACK, driver, null, null);

		// when
		var message = approve(request);

		// then
		assertThat(message).isEqualTo(driver.getPsnId() + " is in the roster again");
		assertRegistered(driver.getId(), sub);
		assertDecided(stored(request), RosterRequestStatus.APPROVED);
	}

	@Test
	void givenRemovals_whenApproved_thenDeregisteredOrDeactivated() {
		// given
		register(driver, main);
		register(other, sub);
		score(other);

		// when
		var without = approve(remove(driver));
		var with = approve(remove(other));

		// then
		assertThat(without).isEqualTo(driver.getPsnId() + " left the roster of " + main.getShortName());
		assertThat(registration(driver.getId())).isEmpty();
		assertThat(with).isEqualTo(other.getPsnId() + " is no longer active");
		assertThat(registration(other.getId())).get().extracting(SeasonDriver::isInRoster).isEqualTo(false);
	}

	@Test
	void givenARename_whenApproved_thenTheNewPsnIdIsCurrentAndTheOldOneAnAlias() {
		// given
		register(driver, main);
		var request = request(main, RosterRequestKind.RENAME, driver, newId, null);

		// when
		var message = approve(request);

		// then
		assertThat(message).isEqualTo(driver.getPsnId() + " is now " + newId);
		assertThat(drivers.findById(driver.getId()).orElseThrow().getPsnId()).isEqualTo(newId);
		assertThat(aliases(driver)).containsExactly(driver.getPsnId());
		assertDecided(stored(request), RosterRequestStatus.APPROVED);
	}

	@Test
	void givenRequestsThatNeedNoApproval_whenAllAreApproved_thenTheNotesSayWhy() {
		// given
		register(driver, main);
		register(other, rival);
		score(other);
		var done = add(main, driver);
		var refused = add(main, other);

		// when
		var outcome = service.approveAll(List.of(shown(done), shown(refused)), ADMIN);

		// then
		assertThat(outcome).isEqualTo(new Outcome(0, List.of(driver.getPsnId() + " is already in the roster", other.getPsnId() + " already raced for "
				+ rival.getShortName() + " this season and cannot race for another team. The only option is a guest start in the race lineup")));
		assertOpen(done);
		assertOpen(refused);
	}

	@Test
	void givenTwoDecisionsOnOneRequest_whenTheyRunAtOnce_thenTheSecondWaitsAndFindsItDecided() throws Exception {
		// given
		var request = add(main, driver);
		var shown = shown(request);

		// when
		var refusal = ConcurrentAttempts.second(tx, () -> transfers.lockSeason(season.getId()), () -> {
			try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
				var decisions = List.of(workers.submit(() -> service.approve(shown, null, false, null, null, ADMIN)),
						workers.submit(() -> service.approve(shown, null, false, null, null, ADMIN)));
				for (var decision : decisions) decision.get(20, TimeUnit.SECONDS);
				return null;
			}
		});

		// then
		assertThat(refusal).hasRootCauseInstanceOf(BusinessRuleException.class)
				.hasRootCauseMessage(driver.getPsnId() + ": this request is no longer open");
		assertDecided(stored(request), RosterRequestStatus.APPROVED);
		assertRegistered(driver.getId(), main);
		assertAnnounced(request);
	}

	@Test
	void givenAnotherEffectThanShown_whenApproved_thenTheRequestStaysOpen() {
		// given
		register(driver, main);
		var request = remove(driver);
		var shown = shown(request);
		score(driver);
		var message = driver.getPsnId() + ": the situation changed, check it again";

		// when / then
		assertRefused(() -> service.approve(shown, null, false, null, null, ADMIN), message);
		assertThat(service.approveAll(List.of(shown), ADMIN)).isEqualTo(new Outcome(0, List.of(message)));
		assertOpen(request);
		assertThat(registration(driver.getId())).get().extracting(SeasonDriver::isInRoster).isEqualTo(true);
		assertNothingAnnounced();
	}

	@Test
	void givenTwoTeamsAskForOneDriver_whenTheFirstIsApproved_thenTheSecondIsAMove() {
		// given
		var first = add(main, driver);
		var second = add(rival, driver);

		// when
		var outcome = service.approveAll(List.of(shown(first), shown(second)), ADMIN);

		// then
		assertThat(outcome).isEqualTo(new Outcome(1, List.of(driver.getPsnId() + ": the situation changed, check it again")));
		assertRegistered(driver.getId(), main);
		assertOpen(second);
		assertThat(assess(second).state()).isEqualTo(State.MOVE);
		assertAnnounced(first);
	}

	@Test
	void givenOneFailingRequest_whenAllAreApproved_thenTheOthersAreAndOneEventNamesThem() {
		// given
		var first = add(main, driver);
		var similar = add(main, "Kestrul" + id);
		var last = add(main, newId);

		// when
		var outcome = service.approveAll(List.of(shown(first), shown(similar), new Shown(UUID.randomUUID(), "x"), shown(last)), ADMIN);

		// then
		assertThat(outcome).isEqualTo(new Outcome(2, List.of("Kestrul" + id + ": decide this request on its own", "This roster request no longer exists")));
		assertDecided(stored(first), RosterRequestStatus.APPROVED);
		assertOpen(similar);
		assertDecided(stored(last), RosterRequestStatus.APPROVED);
		assertAnnounced(first, last);
	}

	@Test
	void givenAnUnexpectedFailure_whenAllAreApproved_thenItPropagatesAndTheEarlierApprovalIsAnnounced() {
		// given
		var first = add(main, driver);

		// when / then
		assertThatThrownBy(() -> service.approveAll(List.of(shown(first), new Shown(null, "x")), ADMIN))
				.isNotInstanceOf(BusinessRuleException.class);
		assertDecided(stored(first), RosterRequestStatus.APPROVED);
		assertAnnounced(first);
	}

	@Test
	void givenAReplacedTeam_whenAFreeDriverIsApproved_thenRegisteredForItsSuccessor() {
		// given
		var request = add(rival, driver);
		var successor = tx.execute(status -> {
			var next = helper.createTeam("Test Decisions Successor " + id, "TDN" + id);
			var current = seasons.findById(season.getId()).orElseThrow();
			current.addTeam(next);
			var entries = current.getSeasonTeams();
			entries.stream().filter(entry -> entry.getTeam().getId().equals(rival.getId())).findFirst().orElseThrow()
					.setSuccessor(entries.stream().filter(entry -> entry.getTeam().getId().equals(next.getId())).findFirst().orElseThrow());
			return next;
		});

		// when
		approve(request);

		// then
		assertRegistered(driver.getId(), successor);
	}

	@Test
	void givenAnOpenRequest_whenRejected_thenTheTrimmedReasonIsStored() {
		// given
		var request = add(main, driver);

		// when / then
		for (var reason : Arrays.asList(null, "  ", "x".repeat(301))) {
			assertRefused(() -> service.reject(shown(request), reason, ADMIN), "Enter a reason of 1 to 300 characters");
		}
		assertOpen(request);
		assertNothingAnnounced();

		// when
		service.reject(shown(request), "  " + "x".repeat(300) + " ", ADMIN);

		// then
		assertDecided(stored(request), RosterRequestStatus.REJECTED);
		assertThat(stored(request).getReason()).isEqualTo("x".repeat(300));
		assertThat(registration(driver.getId())).isEmpty();
		assertAnnounced(request);
	}

	@Test
	void givenAnotherEffectThanShown_whenRejected_thenTheRequestStaysOpen() {
		// given
		var request = add(main, driver);
		var shown = shown(request);
		register(driver, main);

		// when / then
		assertRefused(() -> service.reject(shown, "Test reason", ADMIN), driver.getPsnId() + ": the situation changed, check it again");
		assertOpen(request);
		assertNothingAnnounced();
	}

	@Test
	void givenAnOpenRequest_whenClosed_thenOnlyIfNothingIsLeftToDo() {
		// given
		var request = add(main, driver);

		// when / then
		assertRefused(() -> service.close(request, ADMIN), driver.getPsnId() + ": this request is not done yet. Approve or reject it");
		assertOpen(request);

		// given
		register(driver, main);

		// when / then
		assertRefused(() -> approve(request), driver.getPsnId() + " is already in the roster");

		// when
		service.close(request, ADMIN);

		// then
		assertDecided(stored(request), RosterRequestStatus.CLOSED);
		assertNothingAnnounced();
	}

	@ParameterizedTest
	@EnumSource(value = RosterRequestStatus.class, mode = EnumSource.Mode.EXCLUDE, names = "OPEN")
	void givenADecidedRequest_whenDecidedAgain_thenRefused(RosterRequestStatus status) {
		// given
		var request = add(main, driver);
		var shown = shown(request);
		tx.executeWithoutResult(transaction -> requests.findById(request).orElseThrow().setStatus(status));
		var message = driver.getPsnId() + ": this request is no longer open";

		// when / then
		assertRefused(() -> service.approve(shown, null, false, null, null, ADMIN), message);
		assertRefused(() -> service.reject(shown, "Test reason", ADMIN), message);
		assertRefused(() -> service.close(request, ADMIN), message);
		assertThat(service.approveAll(List.of(shown), ADMIN)).isEqualTo(new Outcome(0, List.of(message)));
		assertThat(stored(request).getStatus()).isEqualTo(status);
		assertThat(registration(driver.getId())).isEmpty();
		assertNothingAnnounced();
	}

	@Test
	void givenAFormFromBeforeARestart_whenSeveralAreApproved_thenTheNoteAppearsOnce() {
		// given
		var shown = List.of(shown(add(main, driver)), shown(add(main, other)));

		// when
		var outcome = service.approveAll(shown, new ManagementPickActor("test-admin", "earlier:0"));

		// then
		assertThat(outcome).isEqualTo(new Outcome(0,
				List.of("This management form was reset by a restore or application restart; reload its current version")));
	}

	@Test
	void givenAFormFromBeforeARestart_whenDecided_thenRefused() {
		// given
		var request = add(main, driver);

		// when / then
		assertRefused(() -> service.approve(shown(request), null, false, null, null, new ManagementPickActor("test-admin", "earlier:0")),
				"This management form was reset by a restore or application restart; reload its current version");
		assertRefused(() -> service.reject(shown(request), "Test reason", null), "An authenticated management actor is required");
		assertOpen(request);
	}

	private static void assertRefused(ThrowingCallable action, String message) {
		assertThatThrownBy(action).isInstanceOf(BusinessRuleException.class).hasMessage(message);
	}

	private void assertRegistered(UUID driverId, Team team) {
		assertThat(registration(driverId)).get().satisfies(registration -> {
			assertThat(registration.getTeam().getId()).isEqualTo(team.getId());
			assertThat(registration.isInRoster()).isTrue();
		});
	}

	private void assertOpen(UUID requestId) {
		assertDecided(stored(requestId), RosterRequestStatus.OPEN);
	}

	private static void assertDecided(RosterRequest request, RosterRequestStatus status) {
		assertThat(request.getStatus()).isEqualTo(status);
		assertThat(RosterRequestValues.of(request).problems()).isEmpty();
	}

	private void assertAnnounced(UUID... requestIds) {
		assertThat(events.stream(RosterDecided.class)).containsExactly(new RosterDecided(List.of(requestIds)));
	}

	private void assertNothingAnnounced() {
		assertThat(events.stream(RosterDecided.class)).isEmpty();
	}

	private String approve(UUID requestId) {
		return service.approve(shown(requestId), null, false, null, null, ADMIN).message();
	}

	private Shown shown(UUID requestId) {
		return new Shown(requestId, assess(requestId).token());
	}

	private Assessment assess(UUID requestId) {
		return tx.execute(status -> {
			var request = requests.findById(requestId).orElseThrow();
			return assessor.assess(request.getSeason(), request.getTeam(), RosterChange.of(request));
		});
	}

	private UUID add(Team team, Driver wanted) {
		return request(team, RosterRequestKind.ADD, wanted, null, null);
	}

	private UUID add(Team team, String psnId) {
		return request(team, RosterRequestKind.ADD, null, psnId, null);
	}

	private UUID remove(Driver leaving) {
		return request(main, RosterRequestKind.REMOVE, leaving, null, null);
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
		request.setSubmittedAt(clock.instant());
		return requests.save(request).getId();
	}

	private RosterRequest stored(UUID requestId) {
		return requests.findById(requestId).orElseThrow();
	}

	private Optional<SeasonDriver> registration(UUID driverId) {
		return registrations.findBySeasonIdAndDriverId(season.getId(), driverId);
	}

	private void register(Driver registered, Team team) {
		registrations.save(new SeasonDriver(season, registered, team));
	}

	private void score(Driver scorer) {
		results.save(new RaceResult(race, scorer, 1, 1, false));
	}

	private List<String> aliases(Driver named) {
		return tx.execute(status -> drivers.findById(named.getId()).orElseThrow().getAliases().stream().map(PsnAlias::getAlias).toList());
	}
}
