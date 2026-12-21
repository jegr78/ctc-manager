package org.ctc.live;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.ctc.TestHelper;
import org.ctc.domain.exception.ValidationException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.service.RaceService;
import org.ctc.live.LiveEntryService.LiveEntryRow;
import org.ctc.live.repository.LiveLegStateRepository;
import org.ctc.racecast.RacecastQualifyingMemory;
import org.hibernate.Session;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class LiveEntryServiceIT {

    @Autowired LiveEntryService entries;
    @Autowired LiveLegStateRepository states;
    @Autowired RaceService raceService;
    @Autowired RaceLineupRepository lineups;
    @Autowired TestHelper helper;
    @Autowired DataSource dataSource;
    @Autowired LiveTelemetryMemory telemetry;
    @Autowired RacecastQualifyingMemory qualifying;
    @Autowired LiveScoreService scores;
    @PersistenceContext EntityManager entityManager;

    Race leg;
    Driver home1;
    Driver home2;
    Driver away1;
    Driver awayReserve;
    Driver outsider;

    @BeforeEach
    void pairing() {
        var fixture = helper.createFullSeasonFixture("Test_Live");
        leg = fixture.race();
        home1 = helper.createDriver("Test_Live_H1", "H1");
        home2 = helper.createDriver("Test_Live_H2", "H2");
        away1 = helper.createDriver("Test_Live_A1", "A1");
        awayReserve = helper.createDriver("Test_Live_A2", "A2");
        outsider = helper.createDriver("Test_Live_Outsider", "Outsider");
        lineups.save(new RaceLineup(leg, home1, fixture.homeTeam()));
        lineups.save(new RaceLineup(leg, home2, fixture.homeTeam()));
        helper.createSeasonDriver(fixture.season(), away1, fixture.awayTeam());
        helper.createSeasonDriver(fixture.season(), awayReserve, fixture.awayTeam());
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    void givenNoState_whenSavingRevisionZero_thenRevisionOneIsStored() {
        // when
        int revision = entries.save(leg.getId(), 0, LiveMode.MANUAL, List.of(
                row(home1, 1, 2, true), row(away1, 2, 1, false), row(home2, null, null, false)));

        // then
        assertThat(revision).isEqualTo(1);
        entityManager.flush();
        entityManager.clear();
        var stored = entries.stored(leg.getId()).orElseThrow();
        assertThat(stored.mode()).isEqualTo(LiveMode.MANUAL);
        assertThat(stored.revision()).isEqualTo(1);
        assertThat(stored.updatedAt()).isNotNull();
        assertThat(stored.rows()).containsOnlyKeys(home1.getId(), away1.getId(), home2.getId());
        assertThat(stored.rows().get(home1.getId())).isEqualTo(row(home1, 1, 2, true));
        assertThat(stored.rows().get(home2.getId())).as("a driver without positions stays stored").isEqualTo(row(home2, null, null, false));
    }

    @Test
    void givenStoredState_whenSavingTheSameDriversAgain_thenEntriesAreUpdatedAndRevisionRaised() {
        // given
        entries.save(leg.getId(), 0, LiveMode.TELEMETRY, List.of(row(home1, 1, 1, false), row(away1, 2, 2, true)));
        entityManager.flush();
        entityManager.clear();

        // when
        int revision = entries.save(leg.getId(), 1, LiveMode.MANUAL, List.of(row(home1, 2, 2, true), row(away1, 1, 1, false)));
        entityManager.flush();
        entityManager.clear();

        // then
        assertThat(revision).isEqualTo(2);
        var stored = entries.stored(leg.getId()).orElseThrow();
        assertThat(stored.mode()).isEqualTo(LiveMode.MANUAL);
        assertThat(stored.rows().values()).as("the second save replaces the positions of the same drivers")
                .containsExactlyInAnyOrder(row(home1, 2, 2, true), row(away1, 1, 1, false));
    }

    @Test
    void givenStoredState_whenSavingFewerDrivers_thenMissingDriversAreRemoved() {
        // given
        entries.save(leg.getId(), 0, LiveMode.MANUAL, List.of(row(home1, 1, 1, false), row(away1, 2, 2, false)));
        entityManager.flush();
        entityManager.clear();

        // when
        entries.save(leg.getId(), 1, LiveMode.MANUAL, List.of(row(away1, 1, 1, false)));
        entityManager.flush();
        entityManager.clear();

        // then
        assertThat(entries.stored(leg.getId()).orElseThrow().rows()).containsOnlyKeys(away1.getId());
    }

    @Test
    void givenStaleRevision_whenSaving_thenRejectedAndStoredRowsUnchanged() {
        // given
        entries.save(leg.getId(), 0, LiveMode.MANUAL, List.of(row(home1, 1, 1, false)));
        entityManager.flush();
        entityManager.clear();

        // when / then
        assertThatThrownBy(() -> entries.save(leg.getId(), 0, LiveMode.MANUAL, List.of(row(home1, 2, 2, true))))
                .isInstanceOf(ValidationException.class)
                .hasMessage("The live positions changed meanwhile. Reload and enter them again.");
        entityManager.flush();
        entityManager.clear();
        var stored = entries.stored(leg.getId()).orElseThrow();
        assertThat(stored.revision()).as("a rejected save keeps the revision").isEqualTo(1);
        assertThat(stored.rows().get(home1.getId())).as("a rejected save keeps the rows").isEqualTo(row(home1, 1, 1, false));
    }

    @Test
    void givenNoState_whenSavingNonZeroRevision_thenRejected() {
        // when / then
        assertThatThrownBy(() -> entries.save(leg.getId(), 3, LiveMode.MANUAL, List.of(row(home1, 1, 1, false))))
                .isInstanceOf(ValidationException.class)
                .hasMessage("The live positions changed meanwhile. Reload and enter them again.");
        assertThat(entries.stored(leg.getId())).isEmpty();
    }

    @Test
    void givenDuplicateRacePosition_whenSaving_thenRejected() {
        // when / then
        assertThatThrownBy(() -> entries.save(leg.getId(), 0, LiveMode.MANUAL, List.of(row(home1, 1, 1, false), row(away1, 1, 2, false))))
                .isInstanceOf(ValidationException.class)
                .hasMessage("Race positions must be unique");
        assertThat(entries.stored(leg.getId())).as("a rejected first save stores nothing").isEmpty();
    }

    @Test
    void givenDuplicateQualifyingPosition_whenSaving_thenRejected() {
        // when / then
        assertThatThrownBy(() -> entries.save(leg.getId(), 0, LiveMode.MANUAL, List.of(row(home1, 1, 2, false), row(away1, 2, 2, false))))
                .isInstanceOf(ValidationException.class)
                .hasMessage("Qualifying positions must be unique");
    }

    @Test
    void givenPositionThirteen_whenSaving_thenRejected() {
        // when / then
        assertThatThrownBy(() -> entries.save(leg.getId(), 0, LiveMode.MANUAL, List.of(row(home1, 13, 1, false))))
                .isInstanceOf(ValidationException.class)
                .hasMessage("Positions must be between 1 and 12");
        assertThatThrownBy(() -> entries.save(leg.getId(), 0, LiveMode.MANUAL, List.of(row(home1, 1, 0, false))))
                .as("qualifying positions share the range")
                .isInstanceOf(ValidationException.class)
                .hasMessage("Positions must be between 1 and 12");
    }

    @Test
    void givenTwoFastestLaps_whenSaving_thenRejected() {
        // when / then
        assertThatThrownBy(() -> entries.save(leg.getId(), 0, LiveMode.MANUAL, List.of(row(home1, 1, 1, true), row(away1, 2, 2, true))))
                .isInstanceOf(ValidationException.class)
                .hasMessage("Only one driver can hold the fastest lap");
    }

    @Test
    void givenDriverOutsideLeg_whenSaving_thenRejected() {
        // when / then
        assertThatThrownBy(() -> entries.save(leg.getId(), 0, LiveMode.MANUAL, List.of(row(home1, 1, 1, false), row(outsider, 2, 2, false))))
                .isInstanceOf(ValidationException.class)
                .hasMessage("A driver does not belong to this race");
    }

    @Test
    void givenTeamWithoutLineupRows_whenSavingItsSeasonDriver_thenAccepted() {
        // when / then
        assertThatCode(() -> entries.save(leg.getId(), 0, LiveMode.MANUAL, List.of(row(awayReserve, 1, 1, false))))
                .as("a team without lineup rows on the leg races with its season drivers")
                .doesNotThrowAnyException();
    }

    @Test
    void givenSameDriverTwice_whenSaving_thenRejected() {
        // when / then
        assertThatThrownBy(() -> entries.save(leg.getId(), 0, LiveMode.MANUAL, List.of(row(home1, 1, 1, false), row(home1, 2, 2, false))))
                .isInstanceOf(ValidationException.class)
                .hasMessage("A driver may appear only once in a race");
    }

    @Test
    void givenLiveState_whenCleared_thenNothingIsStored() {
        // given
        entries.save(leg.getId(), 0, LiveMode.MANUAL, List.of(row(home1, 1, 1, false)));
        entityManager.flush();
        entityManager.clear();

        // when
        entries.clear(leg.getId());
        entityManager.flush();
        entityManager.clear();

        // then
        assertThat(entries.stored(leg.getId())).isEmpty();
    }

    @Test
    void givenLiveState_whenResultsSaved_thenLiveStateDeleted() {
        // given
        entries.save(leg.getId(), 0, LiveMode.MANUAL, List.of(row(home1, 1, 2, false), row(away1, 2, 1, true)));
        entityManager.flush();
        entityManager.clear();

        // when
        raceService.saveResults(leg.getId(), List.of(
                new RaceService.RaceResultData(home1.getId(), null, null, 1, 2, false),
                new RaceService.RaceResultData(away1.getId(), null, null, 2, 1, true)));
        entityManager.flush();
        entityManager.clear();

        // then
        assertThat(states.findByRaceId(leg.getId())).as("saved results replace the live state").isEmpty();
    }

    @Test
    void givenTelemetryAndQualifyingOrder_whenResultsSavedAndCleared_thenOldMemoryDoesNotReturn() {
        // given
        var reference = LiveScoreService.referenceOf(leg).orElseThrow().value();
        telemetry.remember(leg.getId(), Map.of(home1.getId(), 1, away1.getId(), 2), Set.of(), false, null);
        qualifying.remember(reference, leg.getId(), Map.of(away1.getId(), 1, home1.getId(), 2));

        // when
        raceService.saveResults(leg.getId(), List.of(
                new RaceService.RaceResultData(home1.getId(), null, null, 1, 2, false),
                new RaceService.RaceResultData(away1.getId(), null, null, 2, 1, false)));
        entityManager.flush();
        entityManager.clear();

        // then
        assertThat(telemetry.snapshot(leg.getId())).as("saved results replace the leg's telemetry").isEmpty();
        assertThat(qualifying.positions(reference, leg.getId())).as("and its qualifying order").isEmpty();
        raceService.saveResults(leg.getId(), List.of());
        entityManager.flush();
        entityManager.clear();
        assertThat(scores.leg(leg.getId()).telemetry()).as("clearing the results shows no telemetry from before the save")
                .isNull();
    }

    @Test
    void givenLiveState_whenResultsSaveRollsBack_thenLiveStateKept() {
        // given
        entries.save(leg.getId(), 0, LiveMode.MANUAL, List.of(row(home1, 1, 2, false), row(away1, 2, 1, true)));
        entityManager.flush();
        entityManager.clear();
        var session = entityManager.unwrap(Session.class);
        var savepoint = new AtomicReference<Savepoint>();
        session.doWork(connection -> savepoint.set(connection.setSavepoint()));

        // when
        raceService.saveResults(leg.getId(), List.of(
                new RaceService.RaceResultData(home1.getId(), null, null, 1, 2, false),
                new RaceService.RaceResultData(away1.getId(), null, null, 2, 1, true)));
        entityManager.flush();
        assertThat(states.findByRaceId(leg.getId())).as("the listener deletes inside the saving transaction").isEmpty();
        session.doWork(connection -> connection.rollback(savepoint.get()));
        entityManager.clear();

        // then
        assertThat(entries.stored(leg.getId())).as("a rolled-back results save keeps the live state").isPresent();
    }

    @Test
    void givenRaceWithResults_whenSavingLivePositions_thenRejected() {
        // given
        raceService.saveResults(leg.getId(), List.of(
                new RaceService.RaceResultData(home1.getId(), null, null, 1, 1, false)));
        entityManager.flush();
        entityManager.clear();

        // when / then
        assertThatThrownBy(() -> entries.save(leg.getId(), 0, LiveMode.MANUAL, List.of(row(home1, 1, 1, false))))
                .isInstanceOf(ValidationException.class)
                .hasMessage("This race already has results. Change them in the results editor.");
        assertThat(entries.stored(leg.getId())).isEmpty();
    }

    @Test
    void givenInvalidMode_whenInsertedFromNewConnection_thenCheckConstraintRejects() throws SQLException {
        // given
        var validRace = UUID.randomUUID();
        try {
            insertState(validRace, "MANUAL");

            // when / then
            assertThatThrownBy(() -> insertState(UUID.randomUUID(), "AUTOMATIC"))
                    .as("the mode check rejects an unknown mode")
                    .isInstanceOf(SQLException.class);
        } finally {
            try (var connection = dataSource.getConnection();
                 var statement = connection.prepareStatement("DELETE FROM live_leg_states WHERE race_id = ?")) {
                statement.setObject(1, validRace.toString());
                statement.executeUpdate();
            }
        }
    }

    private void insertState(UUID raceId, String mode) throws SQLException {
        var sql = "INSERT INTO live_leg_states (id, race_id, mode, revision, updated_at) VALUES (?, ?, ?, 1, ?)";
        try (var connection = dataSource.getConnection(); var statement = connection.prepareStatement(sql)) {
            statement.setObject(1, UUID.randomUUID().toString());
            statement.setObject(2, raceId.toString());
            statement.setString(3, mode);
            statement.setTimestamp(4, Timestamp.valueOf(LocalDateTime.of(2035, 1, 1, 12, 0)));
            statement.executeUpdate();
        }
    }

    private static LiveEntryRow row(Driver driver, Integer racePosition, Integer qualiPosition, boolean fastestLap) {
        return new LiveEntryRow(driver.getId(), racePosition, qualiPosition, fastestLap);
    }
}
