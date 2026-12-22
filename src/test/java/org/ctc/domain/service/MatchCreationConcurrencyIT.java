package org.ctc.domain.service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.ctc.TestHelper;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Track;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonPhaseRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.repository.TrackRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@CtcDevSpringBootContext
@Tag("integration")
class MatchCreationConcurrencyIT {
	@Autowired TestHelper helper;
	@Autowired TransactionTemplate tx;
	@Autowired MatchdayGeneratorService generator;
	@Autowired MatchService matchService;
	@Autowired SeasonRepository seasons;
	@Autowired SeasonPhaseRepository phases;
	@Autowired PhaseTeamRepository roster;
	@Autowired TeamRepository teams;
	@Autowired MatchdayRepository matchdays;
	@Autowired MatchRepository matches;
	@Autowired RaceRepository races;
	@Autowired TrackRepository tracks;
	@Autowired RaceService raceService;
	private final List<UUID> teamIds = new ArrayList<>();
	private UUID seasonId;
	private UUID phaseId;

	@BeforeEach
	void createSeasonWithTwoTeams() {
		String id = UUID.randomUUID().toString().substring(0, 8);
		tx.executeWithoutResult(status -> {
			var season = helper.createSeason("Test Creation " + id);
			seasonId = season.getId();
			var phase = phases.findBySeasonIdAndPhaseType(seasonId, PhaseType.REGULAR).orElseThrow();
			phaseId = phase.getId();
			for (String side : List.of("A", "B")) {
				var team = helper.createTeam("Test Creation " + side + " " + id, "Test_MC" + side + "_" + id);
				teamIds.add(team.getId());
				season.addTeam(team);
				roster.save(new PhaseTeam(phase, team));
			}
			seasons.saveAndFlush(season);
		});
	}

	@AfterEach
	void cleanUp() {
		tx.executeWithoutResult(status -> {
			roster.deleteAll(roster.findByPhaseId(phaseId));
			roster.flush();
			helper.deleteSeasonCascade(seasons.findById(seasonId).orElseThrow());
			seasons.flush();
			teams.deleteAllById(teamIds);
			tracks.deleteAll(tracks.findAll().stream().filter(track -> track.getName().equals("Test Creation Track " + seasonId)).toList());
		});
	}

	@Test
	void givenAScheduleGeneratedMeanwhile_whenTheSecondGenerationContinues_thenItIsRejected() throws Exception {
		// given
		Callable<Void> generation = () -> {
			generator.generate(phaseId, null, 1, false);
			return null;
		};

		// when
		var failure = secondAttempt(generation);

		// then
		assertThat(matchdays.findByPhaseIdOrderBySortIndexAsc(phaseId)).as("matchdays of one schedule").hasSize(1);
		assertThat(failure).as("rejection of the second generation").isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("already has matchdays");
	}

	@Test
	void givenAMatchCreatedMeanwhile_whenTheReversedPairingContinues_thenItIsRejected() throws Exception {
		// given
		var matchdayId = tx.execute(status -> helper.createMatchdayInRegularPhase(
				seasons.findById(seasonId).orElseThrow(), "Test Creation MD", 1).getId());

		// when
		var failure = secondAttempt(() -> matchService.createMatch(matchdayId, teamIds.getFirst(), teamIds.getLast(), false),
				() -> matchService.createMatch(matchdayId, teamIds.getLast(), teamIds.getFirst(), false));

		// then
		assertThat(matches.findByMatchdayId(matchdayId)).as("matches of the pairing").hasSize(1);
		assertThat(failure).as("rejection of the second match").isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("Match already exists");
	}

	@ParameterizedTest
	@CsvSource({"true, bye", "false, match without an opponent"})
	void givenAByeOrOpenMatchCreatedMeanwhile_whenTheSecondOneContinues_thenItIsRejected(boolean bye, String kind) throws Exception {
		// given
		var matchdayId = tx.execute(status -> helper.createMatchdayInRegularPhase(
				seasons.findById(seasonId).orElseThrow(), "Test Creation MD", 1).getId());

		// when
		var failure = secondAttempt(() -> matchService.createMatch(matchdayId, teamIds.getFirst(), null, bye));

		// then
		assertThat(matches.findByMatchdayId(matchdayId)).as("matches of the team").hasSize(1);
		assertThat(failure).as("rejection of the second " + kind).isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("already has a " + kind + " on this matchday");
	}

	@Test
	void givenAHomeTrackSavedMeanwhile_whenTheSecondRaceTakesIt_thenItIsRejected() throws Exception {
		// given
		var trackId = tx.execute(status -> {
			var track = tracks.save(new Track("Test Creation Track " + seasonId));
			seasons.findById(seasonId).orElseThrow().getTracks().add(track);
			return track.getId();
		});
		var raceIds = List.of(raceOnNewMatchday(1), raceOnNewMatchday(2));

		// when
		var failure = secondAttempt(() -> saveWithTrack(raceIds.getFirst(), trackId), () -> saveWithTrack(raceIds.getLast(), trackId));

		// then
		assertThat(tx.<List<UUID>>execute(status -> races.findAllById(raceIds).stream()
				.filter(race -> race.getTrack() != null).map(Race::getId).toList())).as("home races on the track").containsExactly(raceIds.getFirst());
		assertThat(failure).as("rejection of the second home race on the track").isNotNull().hasMessageContaining("has already used Test Creation Track");
	}

	private UUID raceOnNewMatchday(int sortIndex) {
		return tx.execute(status -> {
			var matchday = helper.createMatchdayInRegularPhase(seasons.findById(seasonId).orElseThrow(), "Test Track MD " + sortIndex, sortIndex);
			var match = helper.createMatch(matchday, teams.findById(teamIds.getFirst()).orElseThrow(), teams.findById(teamIds.getLast()).orElseThrow());
			return helper.createRace(matchday, match).getId();
		});
	}

	private Void saveWithTrack(UUID raceId, UUID trackId) {
		var matchdayId = tx.execute(status -> races.findById(raceId).orElseThrow().getMatchday().getId());
		var saved = raceService.saveRace(raceId, matchdayId, teamIds.getFirst(), teamIds.getLast(), trackId, null, null,
				null, null, null, null, null, null, 0, null, null, null, null);
		if (!saved.success()) throw new IllegalStateException(saved.message());
		return null;
	}

	private Throwable secondAttempt(Callable<?> attempt) throws Exception {
		return secondAttempt(attempt, attempt);
	}

	/** Starts the second attempt while the first has not committed, and returns the second one's failure. */
	private Throwable secondAttempt(Callable<?> first, Callable<?> second) throws Exception {
		var created = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
			var writer = workers.submit(() -> tx.execute(status -> {
				try {
					first.call();
					created.countDown();
					return release.await(15, TimeUnit.SECONDS);
				} catch (Exception failure) {
					throw new IllegalStateException(failure);
				}
			}));
			try {
				assertThat(created.await(15, TimeUnit.SECONDS)).as("first attempt finished").isTrue();
				var waiting = workers.submit(second);
				assertThatThrownBy(() -> waiting.get(500, TimeUnit.MILLISECONDS))
						.as("the second attempt waits for the season").isInstanceOf(TimeoutException.class);
				release.countDown();
				assertThat(writer.get(15, TimeUnit.SECONDS)).isTrue();
				try {
					waiting.get(15, TimeUnit.SECONDS);
					return null;
				} catch (ExecutionException failure) {
					return failure.getCause();
				}
			} finally {
				release.countDown();
			}
		}
	}
}
