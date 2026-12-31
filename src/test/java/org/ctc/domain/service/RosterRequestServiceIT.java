package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.ctc.TestHelper;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.lineups.LineupChoice;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.LineupActorKind;
import org.ctc.domain.model.LineupPayload;
import org.ctc.domain.model.LineupPayload.Entry;
import org.ctc.domain.model.LineupSubmission;
import org.ctc.domain.model.LineupSubmissionRevision;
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
import org.ctc.domain.model.TeamPickChannelBinding;
import org.ctc.domain.picks.PickChannelPermissionSource;
import org.ctc.domain.picks.PlannedRosterChange;
import org.ctc.domain.picks.RosterAccessException;
import org.ctc.domain.picks.RosterActor;
import org.ctc.domain.picks.RosterChange;
import org.ctc.domain.picks.RosterView;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.LineupSubmissionRepository;
import org.ctc.domain.repository.LineupSubmissionRevisionRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.RosterRequestRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamPickChannelBindingRepository;
import org.ctc.domain.service.RosterAssessor.Assessment;
import org.ctc.domain.service.RosterAssessor.Assessment.State;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@Tag("integration")
@RecordApplicationEvents
class RosterRequestServiceIT {

	private static final String GUILD = "100000000000000021";
	private static final String MAIN_CHANNEL = "200000000000000021";
	private static final String SUB_CHANNEL = "200000000000000022";
	private static final String RIVAL_CHANNEL = "200000000000000023";
	private static final String MANAGER = "300000000000000021";
	private static final String SUB_MANAGER = "300000000000000022";
	private static final String RIVAL_MANAGER = "300000000000000023";
	private static final String TEAM_ROLE = "400000000000000021";
	private static final String RIVAL_ROLE = "400000000000000022";
	private static final String MANAGER_ROLE = "400000000000000023";

	@Autowired private RosterRequestService service;
	@Autowired private RosterAssessor assessor;
	@Autowired private PickAccessService access;
	@Autowired private TestHelper helper;
	@Autowired private TransactionTemplate tx;
	@Autowired private Clock clock;
	@Autowired private RosterRequestRepository requests;
	@Autowired private SeasonRepository seasons;
	@Autowired private SeasonDriverRepository registrations;
	@Autowired private DriverRepository drivers;
	@Autowired private RaceLineupRepository lineups;
	@Autowired private RaceResultRepository results;
	@Autowired private LineupSubmissionRepository submissions;
	@Autowired private LineupSubmissionRevisionRepository revisions;
	@Autowired private TeamPickChannelBindingRepository bindings;
	@Autowired private DiscordGlobalConfigRepository configs;
	@MockitoBean private PickChannelPermissionSource permissions;

	private final String id = UUID.randomUUID().toString().substring(0, 6);
	private final UUID batch = UUID.randomUUID();
	private UUID previouslyActive;
	private Long configId;
	private boolean createdConfig;
	private String originalGuild;
	private String originalManagerRole;
	private Season season;
	private Team main;
	private Team subOne;
	private Team subTwo;
	private Team rival;
	private Driver driver;
	private Driver other;
	private Race race;

	@BeforeEach
	void createActiveSeasonWithThreeTeamChannels() {
		tx.executeWithoutResult(status -> {
			seasons.findByActiveTrue().ifPresent(active -> {
				previouslyActive = active.getId();
				active.setActive(false);
			});
			seasons.flush();
			season = helper.createSeason("Test_Requests_" + id);
			main = helper.createTeam("Test Requests Main " + id, "TQM" + id);
			subOne = helper.createSubTeam("Test Requests One " + id, "TQ1" + id, main);
			subTwo = helper.createSubTeam("Test Requests Two " + id, "TQ2" + id, main);
			rival = helper.createTeam("Test Requests Rival " + id, "TQR" + id);
			main.setDiscordRoleId(TEAM_ROLE);
			rival.setDiscordRoleId(RIVAL_ROLE);
			List.of(subOne, subTwo, rival).forEach(season::addTeam);
			season.setActive(true);
			season = seasons.saveAndFlush(season);
			driver = helper.createDriver("Kestrel" + id, "Test Requests Driver");
			driver.addAlias("Osprey" + id);
			other = helper.createDriver("Wombat" + id, "Test Requests Other");
			var matchday = helper.createMatchdayInRegularPhase(season, "Test_Requests MD " + id, 1);
			race = helper.createRace(matchday, helper.createMatch(matchday, subOne, subTwo));
			bindings.save(new TeamPickChannelBinding(season, main, GUILD, MAIN_CHANNEL));
			bindings.save(new TeamPickChannelBinding(season, subOne, GUILD, SUB_CHANNEL));
			bindings.save(new TeamPickChannelBinding(season, rival, GUILD, RIVAL_CHANNEL));
			var config = configs.findFirstByOrderByIdAsc();
			createdConfig = config == null;
			if (createdConfig) config = new DiscordGlobalConfig();
			originalGuild = config.getGuildId();
			originalManagerRole = config.getTeamManagerRoleId();
			config.setGuildId(GUILD);
			config.setTeamManagerRoleId(MANAGER_ROLE);
			configId = configs.saveAndFlush(config).getId();
		});
		when(permissions.currentPrivateRoles(eq(GUILD), any(), any())).thenReturn(Set.of(TEAM_ROLE, RIVAL_ROLE, MANAGER_ROLE));
	}

	@AfterEach
	void restoreTheSharedDatabase() {
		helper.deleteCreated();
		tx.executeWithoutResult(status -> {
			if (previouslyActive != null) seasons.findById(previouslyActive).orElseThrow().setActive(true);
			if (createdConfig) {
				configs.deleteById(configId);
				return;
			}
			var config = configs.findById(configId).orElseThrow();
			config.setGuildId(originalGuild);
			config.setTeamManagerRoleId(originalManagerRole);
		});
	}

	@ParameterizedTest
	@EnumSource(State.class)
	void givenAState_whenAskedForACollectiveDecision_thenOnlyHarmlessOnesAllowIt(State state) {
		// when / then
		assertThat(new Assessment(state, "", "", List.of(), null).collective()).isEqualTo(!Set.of(State.NEW_SIMILAR, State.MOVE,
				State.REFUSED, State.DONE).contains(state));
	}

	@Test
	void givenAKnownDriverWithoutRegistration_whenAdded_thenFreeByIdPsnIdAndAlias() {
		// when
		var byId = assess(add(driver));
		var byPsnId = assess(add(driver.getPsnId().toUpperCase()));
		var byAlias = assess(add(" osprey" + id + " "));

		// then
		assertThat(List.of(byId, byPsnId, byAlias)).extracting(Assessment::state).containsOnly(State.FREE);
		assertThat(List.of(byId, byPsnId, byAlias)).extracting(Assessment::text)
				.containsOnly("known driver " + driver.getPsnId() + " joins the roster");
		assertThat(List.of(byPsnId.token(), byAlias.token())).as("a typed name counts for its driver").containsOnly(byId.token());
		assertThat(assess(add(other)).token()).isNotEqualTo(byId.token());
	}

	@Test
	void givenATypedPsnId_whenAdded_thenNewUnlessSimilarNamesExist() {
		// when
		var fresh = assess(add("Zyx" + id));
		var similar = assess(add("Kestrul" + id));

		// then
		assertThat(fresh).isEqualTo(new Assessment(State.NEW, fresh.token(), "new driver", List.of(), null));
		assertThat(similar.state()).isEqualTo(State.NEW_SIMILAR);
		assertThat(similar.text()).isEqualTo("new driver, but similar names exist");
		assertThat(similar.similar()).extracting(DriverSearchService.Hit::driverId).containsExactly(driver.getId());

		// when
		tx.executeWithoutResult(status -> helper.createDriver("Kestrol" + id, "Test Requests Similar"));

		// then
		assertThat(assess(add("Kestrul" + id)).token()).as("another similar driver changes the choice").isNotEqualTo(similar.token());
	}

	@Test
	void givenANewDriverRequest_whenManagementLinksADriver_thenTheDriverCounts() {
		// when
		var linked = assess(new RosterChange(RosterRequestKind.ADD, driver.getId(), "Zyx" + id, null));

		// then
		assertThat(linked).isEqualTo(assess(add(driver)));
	}

	@Test
	void givenADriverRegisteredElsewhere_whenAdded_thenAMoveThatOnlyManagementSeesInFull() {
		// given
		register(driver, rival);

		// when
		var admin = assess(add(driver));
		var team = assessForTeam(main, add(driver));

		// then
		assertThat(admin.state()).isEqualTo(State.MOVE);
		assertThat(admin.text()).isEqualTo(driver.getPsnId() + " moves from " + rival.getShortName() + " to " + main.getShortName());
		assertThat(team.state()).isEqualTo(State.MOVE);
		assertThat(team.text()).isEqualTo("management checks the change of team");

		// when
		tx.executeWithoutResult(status -> registration(driver).setTeam(helper.createTeam("Test Requests Third " + id, "TQ3" + id)));

		// then
		assertThat(assess(add(driver)).token()).as("a move from another team is another move").isNotEqualTo(admin.token());
	}

	@Test
	void givenADriverInAStoredLineupElsewhere_whenAdded_thenOnlyManagementReadsWhyTheMoveIsImpossible() {
		// given
		register(driver, subOne);
		tx.executeWithoutResult(status -> lineups.save(new RaceLineup(race, driver, subOne)));

		// when / then
		assertState(assess(rival, add(driver)), State.REFUSED, driver.getPsnId() + " is in the lineup of " + subOne.getShortName()
				+ " for " + race.getMatchday().getLabel() + ". Take him out there first");
		assertState(assessForTeam(rival, add(driver)), State.MOVE, "management checks the change of team");

		// given
		score(other);

		// when / then
		assertThat(assess(rival, add(driver)).state()).as("the race is over").isEqualTo(State.MOVE);
	}

	@Test
	void givenAFormerDriver_whenAddedOrBroughtBack_thenBothBringHimBack() {
		// given
		register(driver, subOne);
		leaveRoster(driver);

		// when
		var added = assess(add("Osprey" + id));
		var broughtBack = assess(bringBack(driver));

		// then
		assertThat(added).isEqualTo(broughtBack);
		assertThat(added.state()).isEqualTo(State.BRING_BACK);
		assertThat(added.text()).isEqualTo(driver.getPsnId() + " comes back into the roster");
	}

	@Test
	void givenADriverInTheRoster_whenRemoved_thenTheEffectDependsOnHisResults() {
		// given
		register(driver, subOne);

		// when
		var before = assess(remove(driver));
		score(driver);
		var after = assess(remove(driver));

		// then
		assertThat(before.state()).isEqualTo(State.DEREGISTER);
		assertThat(before.text()).isEqualTo("has no results, leaves the roster");
		assertThat(after.state()).isEqualTo(State.DEACTIVATE);
		assertThat(after.text()).isEqualTo("has results, is no longer active and stays bound to the team");
		assertThat(after.token()).isNotEqualTo(before.token());
	}

	@Test
	void givenAFreePsnId_whenRenamed_thenRenameEvenForItsCaseOrTheDriversOwnAlias() {
		// given
		register(driver, subOne);

		// when / then
		for (var wanted : List.of("Zyx" + id, driver.getPsnId().toUpperCase(), "Osprey" + id)) {
			var assessment = assess(rename(driver, wanted));
			assertThat(assessment.state()).as(wanted).isEqualTo(State.RENAME);
			assertThat(assessment.text()).isEqualTo("new PSN ID " + wanted);
		}
	}

	@Test
	void givenNothingLeftToDo_whenAssessed_thenDone() {
		// given
		register(driver, subOne);

		// when / then
		assertState(assess(add(driver)), State.DONE, driver.getPsnId() + " is already in the roster");
		assertState(assess(bringBack(driver)), State.DONE, driver.getPsnId() + " is already in the roster");
		assertState(assess(rename(driver, driver.getPsnId())), State.DONE, driver.getPsnId() + " already has this PSN ID");
		assertState(assess(remove(other)), State.DONE, other.getPsnId() + " is not in the roster");

		// given
		leaveRoster(driver);

		// when / then
		assertState(assess(remove(driver)), State.DONE, driver.getPsnId() + " is no longer active");
	}

	@Test
	void givenAnImpossibleChange_whenAssessed_thenRefusedWithItsReason() {
		// given
		register(other, rival);

		// when / then
		assertState(assess(remove(other)), State.REFUSED, other.getPsnId() + " is registered for " + rival.getShortName() + ", not for " + main.getShortName());
		assertState(assessForTeam(main, remove(other)), State.REFUSED, other.getPsnId() + " is not registered for " + main.getShortName());
		assertThat(assess(bringBack(other)).state()).isEqualTo(State.REFUSED);
		assertThat(assess(rename(other, "Zyx" + id)).state()).isEqualTo(State.REFUSED);
		assertState(assess(rename(driver, "Zyx" + id)), State.REFUSED, driver.getPsnId() + " is not registered for " + main.getShortName());
		assertState(assess(bringBack(driver)), State.REFUSED, driver.getPsnId() + " is not registered for " + main.getShortName());
		assertState(assess(new RosterChange(RosterRequestKind.REMOVE, UUID.randomUUID(), null, null)), State.REFUSED, "This driver no longer exists");
	}

	@Test
	void givenADriverBoundElsewhere_whenAdded_thenRefusedWithTheGuestStartOnlyForManagement() {
		// given
		register(driver, rival);
		score(driver);
		var reason = driver.getPsnId() + " already raced for " + rival.getShortName() + " this season and cannot race for another team";

		// when / then
		assertState(assess(add(driver)), State.REFUSED, reason + ". The only option is a guest start in the race lineup");
		assertState(assessForTeam(main, add(driver)), State.REFUSED, reason);
	}

	@Test
	void givenATakenPsnId_whenRenamed_thenRefusedAndTheTeamDoesNotReadWhoHasIt() {
		// given
		register(other, main);
		var wanted = "osprey" + id;

		// when / then
		assertState(assess(rename(other, wanted)), State.REFUSED, "PSN ID '" + wanted + "' is already an alias of " + driver.getPsnId());
		assertState(assessForTeam(main, rename(other, wanted)), State.REFUSED,
				wanted + " is already used by another driver. Ask management to check whether both are the same person");
	}

	@Test
	void givenOnlyASubmittedLineupOfASisterTeam_whenRemoved_thenTheTeamReadsNeitherTeamNorMatchday() {
		// given
		register(driver, main);
		submit(subTwo, driver);
		var submitted = driver.getPsnId() + " is in the submitted lineup of " + subTwo.getShortName() + " for "
				+ race.getMatchday().getLabel() + ". Correct it first";

		// when / then
		assertState(assess(remove(driver)), State.REFUSED, submitted);
		assertState(assessForTeam(subOne, remove(driver)), State.REFUSED,
				driver.getPsnId() + " is in a lineup for an unfinished race. Take him out there first");
		assertState(assessForTeam(subTwo, remove(driver)), State.REFUSED, submitted);
	}

	@Test
	void givenAStoredRowAndASisterTeamsSubmission_whenRemoved_thenTheTeamReadsOnlyTheStoredRow() {
		// given
		register(driver, main);
		tx.executeWithoutResult(status -> lineups.save(new RaceLineup(race, driver, subOne)));
		submit(subTwo, driver);

		// when / then
		assertState(assessForTeam(subOne, remove(driver)), State.REFUSED, driver.getPsnId() + " is in the lineup of "
				+ subOne.getShortName() + " for " + race.getMatchday().getLabel() + ". Take him out there first");
	}

	@Test
	void givenAStoredLineupOfASisterTeam_whenRemoved_thenTheTeamReadsNeitherTeamNorMatchday() {
		// given
		register(driver, main);
		field(race, subTwo);

		// when / then
		assertState(assess(remove(driver)), State.REFUSED, inTheLineup(subTwo, race));
		assertState(assessForTeam(subOne, remove(driver)), State.REFUSED, inALineup());
		assertState(assessForTeam(subTwo, remove(driver)), State.REFUSED, inTheLineup(subTwo, race));
	}

	@Test
	void givenStoredLineupsOfTheTeamAndASisterTeam_whenRemoved_thenTheTeamReadsOnlyItsOwn() {
		// given
		register(driver, main);
		var later = tx.execute(status -> {
			var matchday = helper.createMatchdayInRegularPhase(seasons.findById(season.getId()).orElseThrow(), "Test_Requests Later " + id, 2);
			return helper.createRace(matchday, helper.createMatch(matchday, subOne, subTwo));
		});
		field(race, subTwo);
		field(later, subOne);

		// when / then
		assertState(assessForTeam(subOne, remove(driver)), State.REFUSED, inTheLineup(subOne, later));
	}

	@Test
	void givenAStoredLineupOfASubTeam_whenRemovedInTheChannelOfTheMainTeam_thenTeamAndMatchdayAreNamed() {
		// given
		register(driver, main);
		field(race, subTwo);

		// when / then
		assertState(assessForTeam(main, remove(driver)), State.REFUSED, inTheLineup(subTwo, race));
	}

	@Test
	void givenASubmittedLineupOfASubTeam_whenRemovedInTheChannelOfTheMainTeam_thenTeamAndMatchdayAreNamed() {
		// given
		register(driver, main);
		submit(subTwo, driver);

		// when / then
		assertState(assessForTeam(main, remove(driver)), State.REFUSED, driver.getPsnId() + " is in the submitted lineup of "
				+ subTwo.getShortName() + " for " + race.getMatchday().getLabel() + ". Correct it first");
	}

	@Test
	void givenALineupOfAReplacedTeam_whenRemoved_thenOnlyTheChannelThatServesItReadsTeamAndMatchday() {
		// given
		register(driver, rival);
		var successor = replaceRival();
		field(race, rival);

		// when / then
		assertState(assessForTeam(rival, remove(driver)), State.REFUSED, inTheLineup(rival, race));
		assertState(assessForTeam(successor, remove(driver)), State.REFUSED, inALineup());
	}

	@Test
	void givenSeveralChanges_whenSentTwice_thenStoredOnceInOrderAndAnnouncedOnce(ApplicationEvents events) {
		// given
		register(driver, main);
		register(other, rival);
		var changes = List.of(new RosterChange(RosterRequestKind.ADD, null, " Zyx" + id + " ", "  Test New  "), remove(driver),
				new RosterChange(RosterRequestKind.ADD, other.getId(), other.getPsnId(), " "), add("Kestrul" + id));

		// when
		var sent = service.send(manager(), batch, changes);
		var replayed = service.send(manager(), batch, changes);

		// then
		var stored = batch(batch);
		assertThat(replayed).isEqualTo(sent).isEqualTo(stored.stream().map(RosterRequest::getId).toList());
		assertThat(stored).extracting(RosterRequest::getKind).containsExactly(RosterRequestKind.ADD, RosterRequestKind.REMOVE,
				RosterRequestKind.ADD, RosterRequestKind.ADD);
		assertThat(stored).extracting(RosterChange::of).containsExactly(new RosterChange(RosterRequestKind.ADD, null, "Zyx" + id, "Test New"),
				remove(driver), add(other), add("Kestrul" + id));
		assertThat(stored).allSatisfy(request -> {
			assertThat(RosterRequestValues.of(request).problems()).isEmpty();
			assertThat(request.getStatus()).isEqualTo(RosterRequestStatus.OPEN);
			assertThat(request.getTeam().getId()).isEqualTo(main.getId());
			assertThat(request.getSubmittedBy()).isEqualTo(MANAGER);
			assertThat(request.getChannelId()).isEqualTo(MAIN_CHANNEL);
		});
		assertThat(events.stream(RosterRequestsReceived.class)).containsExactly(new RosterRequestsReceived(batch));
		assertThat(registration(driver).isInRoster()).as("sending changes no roster").isTrue();
	}

	@Test
	void givenOneSendingDeliveredTwiceAtOnce_whenSent_thenBothReturnTheSameRequests() throws Exception {
		// given
		var actor = manager();
		var start = new CountDownLatch(1);
		Callable<List<UUID>> delivery = () -> {
			start.await();
			return service.send(actor, batch, List.of(add(driver)));
		};
		try (var pool = Executors.newFixedThreadPool(2)) {
			var one = pool.submit(delivery);
			var two = pool.submit(delivery);

			// when
			start.countDown();

			// then
			assertThat(one.get(30, TimeUnit.SECONDS)).isEqualTo(two.get(30, TimeUnit.SECONDS));
		}
		assertThat(batch(batch)).hasSize(1);
	}

	@Test
	void givenABatchOfAnotherTeam_whenSent_thenRefused() {
		// given
		service.send(manager(), batch, List.of(add(driver)));

		// when / then
		assertRefused(() -> service.send(rivalManager(), batch, List.of(add(other))), "This request belongs to another team");
		assertThat(batch(batch)).hasSize(1);
	}

	@Test
	void givenATypedPsnIdThatADriverHasByNow_whenSent_thenTheRequestIsAboutHim() {
		// when
		service.send(manager(), batch, List.of(new RosterChange(RosterRequestKind.ADD, null, "OSPREY" + id, "Test Typed")));

		// then
		assertThat(batch(batch)).extracting(RosterChange::of).containsExactly(add(driver));
	}

	@ParameterizedTest
	@ValueSource(strings = {"bound", "lineup", "psn-id", "done"})
	void givenOneImpossibleChange_whenSent_thenItsReasonIsNamedAndNothingIsStored(String cause) {
		// given
		var possible = add("Zyx" + id);
		var impossible = switch (cause) {
			case "bound" -> {
				register(driver, rival);
				score(driver);
				yield add(driver);
			}
			case "lineup" -> {
				register(driver, main);
				submit(subTwo, driver);
				yield remove(driver);
			}
			case "psn-id" -> {
				register(driver, main);
				yield rename(driver, other.getPsnId());
			}
			default -> remove(driver);
		};
		var reason = assessForTeam(main, impossible).text();

		// when / then
		assertRefused(() -> service.send(manager(), batch, List.of(possible, impossible, remove(other))), reason);
		assertThat(batch(batch)).isEmpty();
	}

	@Test
	void givenAnInvalidPsnId_whenAddedOrRenamed_thenRefused() {
		// given
		register(driver, main);

		// when / then
		for (var change : List.of(add("1abc"), add("ab"))) {
			assertRefused(() -> service.send(manager(), batch, List.of(change)),
					"A new driver's PSN ID has 3 to 16 letters, digits, hyphens or underscores and starts with a letter");
		}
		for (var change : List.of(rename(driver, "Zyx " + id), rename(driver, "Z".repeat(17)), rename(driver, " "))) {
			assertRefused(() -> service.send(manager(), batch, List.of(change)),
					"The new PSN ID has 3 to 16 letters, digits, hyphens or underscores and starts with a letter");
		}
	}

	@Test
	void givenTheSameDriverOrPsnIdTwice_whenSentTogether_thenRefused() {
		// given
		register(driver, main);
		register(other, main);

		// when / then
		assertRefused(() -> service.send(manager(), batch, List.of(remove(driver), rename(driver, "Zyx" + id))),
				driver.getPsnId() + " is already in your changes");
		assertRefused(() -> service.send(manager(), batch, List.of(rename(driver, "Zyx" + id), add("zYX" + id))),
				"zYX" + id + " is already in your changes");
		assertThat(batch(batch)).isEmpty();
	}

	@Test
	void givenAnOpenRequest_whenTheOrganisationAsksAgain_thenRefusedUntilItIsDecided() {
		// given
		service.send(manager(), batch, List.of(add("Zyx" + id), add(driver)));

		// when / then
		assertRefused(() -> service.send(subManager(), UUID.randomUUID(), List.of(add("ZYX" + id))),
				"There is already an open request for ZYX" + id + ". Withdraw it first");
		assertRefused(() -> service.send(subManager(), UUID.randomUUID(), List.of(add("Osprey" + id))),
				"There is already an open request for " + driver.getPsnId() + ". Withdraw it first");
		assertThat(service.send(rivalManager(), UUID.randomUUID(), List.of(add(driver)))).as("another organisation may ask too").hasSize(1);

		// given
		tx.executeWithoutResult(status -> helper.createDriver("Zyx" + id, "Test Requests Since"));

		// when / then
		assertRefused(() -> service.send(manager(), UUID.randomUUID(), List.of(add(drivers.findByPsnId("Zyx" + id).orElseThrow()))),
				"There is already an open request for Zyx" + id + ". Withdraw it first");

		// given
		service.withdraw(manager(), Set.copyOf(batch(batch).stream().map(RosterRequest::getId).toList()));

		// when / then
		assertThat(service.send(manager(), UUID.randomUUID(), List.of(add(driver)))).hasSize(1);
	}

	@Test
	void givenTooManyChanges_whenSent_thenTheLimitsHold() {
		// when / then
		assertRefused(() -> service.send(manager(), batch, List.of()), "Send 1 to 20 changes at a time");
		assertRefused(() -> service.send(manager(), batch, newDrivers(0, 21)), "Send 1 to 20 changes at a time");

		// given
		service.send(manager(), UUID.randomUUID(), newDrivers(0, 20));
		service.send(subManager(), UUID.randomUUID(), newDrivers(20, 40));

		// when / then
		var message = "Your team can have at most 50 open requests. Withdraw some or wait for management";
		assertRefused(() -> service.send(manager(), batch, newDrivers(40, 51)), message);
		assertThat(service.send(manager(), batch, newDrivers(40, 50))).hasSize(10);
		assertRefused(() -> service.send(manager(), UUID.randomUUID(), newDrivers(50, 51)), message);
	}

	@Test
	void givenTheRoleWasLost_whenSentOrWithdrawn_thenRefusedAndNothingChanges() {
		// given
		var actor = manager();
		var open = service.send(actor, batch, List.of(add(driver)));
		when(permissions.currentPrivateRoles(GUILD, MAIN_CHANNEL, MANAGER)).thenReturn(Set.of(TEAM_ROLE));
		var second = UUID.randomUUID();

		// when / then
		assertThatThrownBy(() -> service.send(actor, second, List.of(add(other)))).isInstanceOf(RosterAccessException.class);
		assertThatThrownBy(() -> service.withdraw(actor, Set.copyOf(open))).isInstanceOf(RosterAccessException.class);
		assertThat(batch(second)).isEmpty();
		assertThat(batch(batch)).extracting(RosterRequest::getStatus).containsExactly(RosterRequestStatus.OPEN);
	}

	@Test
	void givenTheChannelIsNoLongerLinked_whenSent_thenRefused() {
		// given
		var actor = manager();
		tx.executeWithoutResult(status -> bindings.deleteAll(bindings.findByGuildIdAndChannelId(GUILD, MAIN_CHANNEL)));

		// when / then
		assertRefused(() -> service.send(actor, batch, List.of(add(driver))), "Private channel access is unavailable");
		assertThat(batch(batch)).isEmpty();
	}

	@Test
	void givenRequestsOfSeveralKinds_whenWithdrawn_thenOnlyOpenOnesOfTheOrganisationAre() {
		// given
		var foreign = UUID.randomUUID();
		var own = service.send(manager(), batch, List.of(add(driver), add(other), add("Zyx" + id)));
		service.send(rivalManager(), foreign, List.of(add(driver)));
		tx.executeWithoutResult(status -> decide(requests.findById(own.get(1)).orElseThrow(), RosterRequestStatus.APPROVED, clock.instant(), null));

		// when
		int withdrawn = service.withdraw(subManager(), Set.of(own.get(0), own.get(1), batch(foreign).getFirst().getId(), UUID.randomUUID()));

		// then
		assertThat(withdrawn).isEqualTo(1);
		var stored = batch(batch);
		assertThat(stored).extracting(RosterRequest::getStatus)
				.containsExactly(RosterRequestStatus.WITHDRAWN, RosterRequestStatus.APPROVED, RosterRequestStatus.OPEN);
		assertThat(stored.getFirst().getDecidedBy()).isEqualTo(SUB_MANAGER);
		assertThat(RosterRequestValues.of(stored.getFirst()).problems()).isEmpty();
		assertThat(batch(foreign)).extracting(RosterRequest::getStatus).containsExactly(RosterRequestStatus.OPEN);
	}

	@Test
	void givenDriversAndRequests_whenViewed_thenTheOrganisationSeesItsOwnInOrder() {
		// given
		register(other, main);
		register(driver, subTwo);
		var former = tx.execute(status -> helper.createDriver("aardvark" + id, "Test Requests Former"));
		register(former, subOne);
		leaveRoster(former);
		register(tx.execute(status -> helper.createDriver("Xerus" + id, "Test Requests Foreign")), rival);
		service.send(manager(), batch, List.of(remove(other), add("Zyx" + id)));
		var later = UUID.randomUUID();
		service.send(subManager(), later, List.of(remove(driver)));
		service.send(rivalManager(), UUID.randomUUID(), List.of(add("Yak" + id)));

		// when
		var view = service.view(manager());

		// then
		assertThat(view.team()).isEqualTo(main.getShortName());
		assertThat(view.season()).isEqualTo(season.title());
		assertThat(view.active()).extracting(LineupChoice::psnId).containsExactly(driver.getPsnId(), other.getPsnId());
		assertThat(view.former()).extracting(LineupChoice::psnId).containsExactly(former.getPsnId());
		assertThat(view.open()).extracting(RosterView.Request::driver).containsExactly(other.getPsnId(), "Zyx" + id, driver.getPsnId());
		assertThat(view.rejected()).isEmpty();
	}

	@Test
	void givenATeamReplacedWithinItsCommunity_whenViewedAndSent_thenTheMainTeamAnswersForIt() {
		// given
		register(driver, subOne);
		replace(subOne, helper.createSubTeam("Test Requests Successor " + id, "TQS" + id, main));

		// when
		var view = service.view(subManager());
		service.send(subManager(), batch, List.of(remove(driver)));

		// then
		assertThat(view.team()).isEqualTo(main.getShortName());
		assertThat(view.active()).extracting(LineupChoice::psnId).containsExactly(driver.getPsnId());
		assertThat(batch(batch)).extracting(request -> request.getTeam().getId()).containsExactly(main.getId());
	}

	@Test
	void givenATeamReplacedByAnotherCommunity_whenAManagerOfTheFormerTeamSends_thenRefusedAndNothingIsStored() {
		// given
		register(driver, rival);
		var actor = rivalManager();
		replaceRival();

		// when / then
		assertRefused(() -> service.send(actor, batch, List.of(remove(driver))),
				"Another community replaced your team this season. Its roster needs a channel of its own");
	}

	@Test
	void givenRejectedRequests_whenViewed_thenRecentOnesWithoutANewerRequestNewestFirst() {
		// given
		var sent = service.send(manager(), batch, List.of(add("Zyx" + id), add(driver), add(other), add("Quokka" + id), add("Yak" + id)));
		var now = clock.instant();
		tx.executeWithoutResult(status -> {
			var days = List.of(13, 1, 2, 15, 3);
			for (int index = 0; index < days.size(); index++) {
				var request = requests.findById(sent.get(index)).orElseThrow();
				request.setSubmittedAt(now.minus(Duration.ofDays(20)));
				decide(request, RosterRequestStatus.REJECTED, now.minus(Duration.ofDays(days.get(index))), "Test reason " + index);
			}
		});
		var again = service.send(manager(), UUID.randomUUID(), List.of(add(other), add("YAK" + id)));
		service.withdraw(manager(), Set.of(again.getFirst()));

		// when
		var view = service.view(subManager());

		// then
		assertThat(view.rejected()).extracting(RosterView.Request::id).containsExactly(sent.get(1), sent.get(0));
		assertThat(view.rejected()).extracting(RosterView.Request::driver).containsExactly(driver.getPsnId(), "Zyx" + id);
		assertThat(view.rejected()).extracting(RosterView.Request::reason).containsExactly("Test reason 1", "Test reason 0");
	}

	@Test
	void givenRequestsForDriversOutsideTheRoster_whenViewedWithoutATransaction_thenEveryValueIsThere() {
		// given
		register(other, main);
		service.send(manager(), batch, List.of(add(driver), rename(other, "Lynx" + id)));

		// when
		var view = service.view(manager());

		// then
		assertThat(view.open()).extracting(RosterView.Request::kind, RosterView.Request::driver, RosterView.Request::newPsnId)
				.containsExactly(tuple(RosterRequestKind.ADD, driver.getPsnId(), null), tuple(RosterRequestKind.RENAME, other.getPsnId(), "Lynx" + id));
	}

	@Test
	void whenPlannedWithoutATransaction_thenTheChangeNamesDriverAndEffectAndNothingIsStored() {
		// given
		register(driver, main);
		register(other, subOne);
		leaveRoster(other);
		var actor = subManager();

		// when
		var added = service.plan(actor, List.of(new RosterChange(RosterRequestKind.ADD, null, "Zyx" + id, "Test Newcomer")));
		var removed = service.plan(actor, List.of(added.change(), remove(driver)));
		var returned = service.plan(actor, List.of(add(other)));

		// then
		assertThat(added).isEqualTo(new PlannedRosterChange(new RosterChange(RosterRequestKind.ADD, null, "Zyx" + id, "Test Newcomer"),
				"Test Newcomer (Zyx" + id + ")", "new driver"));
		assertThat(removed).isEqualTo(new PlannedRosterChange(remove(driver), driver.getPsnId(), "has no results, leaves the roster"));
		assertThat(returned.change()).as("adding a former driver").isEqualTo(bringBack(other));
		assertThat(requests.findBySeasonId(season.getId())).isEmpty();
	}

	@Test
	void givenAnImpossibleChange_whenPlanned_thenRefusedLikeASending() {
		// given
		register(driver, main);
		register(other, subTwo);
		submit(subTwo, other);
		service.send(manager(), batch, List.of(add("Zyx" + id)));
		var actor = subManager();

		// when / then
		assertRefused(() -> service.plan(actor, List.of(add(driver))), driver.getPsnId() + " is already in the roster");
		assertRefused(() -> service.plan(actor, List.of(add("zyx" + id))), "There is already an open request for zyx" + id + ". Withdraw it first");
		assertRefused(() -> service.plan(actor, List.of(remove(driver), rename(driver, "Lynx" + id))), driver.getPsnId() + " is already in your changes");
		assertRefused(() -> service.plan(actor, List.of(rename(driver, "1x"))),
				"The new PSN ID has 3 to 16 letters, digits, hyphens or underscores and starts with a letter");
		assertRefused(() -> service.plan(actor, List.of(remove(other))),
				other.getPsnId() + " is in a lineup for an unfinished race. Take him out there first");
	}

	private static void assertState(Assessment assessment, State state, String text) {
		assertThat(assessment.text()).isEqualTo(text);
		assertThat(assessment.state()).isEqualTo(state);
		assertThat(assessment.token()).doesNotContain("|");
	}

	private static void assertRefused(Callable<?> action, String message) {
		assertThatThrownBy(action::call).isInstanceOf(BusinessRuleException.class).hasMessage(message);
	}

	private Assessment assess(RosterChange change) {
		return assess(main, change);
	}

	private Assessment assess(Team team, RosterChange change) {
		return tx.execute(status -> assessor.assess(seasons.findById(season.getId()).orElseThrow(), team, change));
	}

	private Assessment assessForTeam(Team team, RosterChange change) {
		return tx.execute(status -> assessor.assessForTeam(seasons.findById(season.getId()).orElseThrow(), team, change));
	}

	private static RosterChange add(Driver driver) {
		return new RosterChange(RosterRequestKind.ADD, driver.getId(), null, null);
	}

	private static RosterChange add(String psnId) {
		return new RosterChange(RosterRequestKind.ADD, null, psnId, null);
	}

	private static RosterChange remove(Driver driver) {
		return new RosterChange(RosterRequestKind.REMOVE, driver.getId(), null, null);
	}

	private static RosterChange bringBack(Driver driver) {
		return new RosterChange(RosterRequestKind.BRING_BACK, driver.getId(), null, null);
	}

	private static RosterChange rename(Driver driver, String psnId) {
		return new RosterChange(RosterRequestKind.RENAME, driver.getId(), psnId, null);
	}

	private List<RosterChange> newDrivers(int from, int to) {
		return IntStream.range(from, to).mapToObj(number -> add("N" + number + "_" + id)).toList();
	}

	private RosterActor manager() {
		return access.authorizeRoster(GUILD, MAIN_CHANNEL, MANAGER);
	}

	private RosterActor subManager() {
		return access.authorizeRoster(GUILD, SUB_CHANNEL, SUB_MANAGER);
	}

	private RosterActor rivalManager() {
		return access.authorizeRoster(GUILD, RIVAL_CHANNEL, RIVAL_MANAGER);
	}

	private List<RosterRequest> batch(UUID batchId) {
		return requests.findByBatchIdOrderByPosition(batchId);
	}

	private static void decide(RosterRequest request, RosterRequestStatus status, Instant when, String reason) {
		request.setStatus(status);
		request.setDecidedBy("test-admin");
		request.setDecidedAt(when);
		request.setReason(reason);
	}

	private SeasonDriver registration(Driver registered) {
		return registrations.findBySeasonIdAndDriverId(season.getId(), registered.getId()).orElseThrow();
	}

	private void register(Driver registered, Team team) {
		registrations.save(new SeasonDriver(season, registered, team));
	}

	private void leaveRoster(Driver registered) {
		tx.executeWithoutResult(status -> registration(registered).setInRoster(false));
	}

	private void score(Driver scorer) {
		results.save(new RaceResult(race, scorer, 1, 1, false));
	}

	private Team replaceRival() {
		return replace(rival, helper.createTeam("Test Requests Successor " + id, "TQS" + id));
	}

	private Team replace(Team former, Team next) {
		return tx.execute(status -> {
			var current = seasons.findById(season.getId()).orElseThrow();
			current.addTeam(next);
			var entries = current.getSeasonTeams();
			entries.stream().filter(entry -> entry.getTeam().getId().equals(former.getId())).findFirst().orElseThrow()
					.setSuccessor(entries.stream().filter(entry -> entry.getTeam().getId().equals(next.getId())).findFirst().orElseThrow());
			return next;
		});
	}

	private void field(Race target, Team team) {
		tx.executeWithoutResult(status -> lineups.save(new RaceLineup(target, driver, team)));
	}

	private String inTheLineup(Team team, Race target) {
		return driver.getPsnId() + " is in the lineup of " + team.getShortName() + " for " + target.getMatchday().getLabel()
				+ ". Take him out there first";
	}

	private String inALineup() {
		return driver.getPsnId() + " is in a lineup for an unfinished race. Take him out there first";
	}

	private void submit(Team team, Driver fielded) {
		tx.executeWithoutResult(status -> {
			var submission = new LineupSubmission(race, team);
			int number = submission.submit();
			revisions.save(new LineupSubmissionRevision(submissions.save(submission), number, new LineupPayload(6, List.of(Entry.known(fielded))),
					Instant.EPOCH, LineupActorKind.TEAM, "1", null, UUID.randomUUID()));
		});
	}
}
