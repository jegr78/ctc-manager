package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.exception.RecordedIncidentException;
import org.ctc.domain.incidents.RecordedIncidentValues;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RecordedIncident;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.RecordedIncidentRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.testsupport.ConcurrentAttempts;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@Tag("integration")
class RecordedIncidentServiceIT {

    @Autowired RecordedIncidentService service;
    @Autowired RecordedIncidentRepository incidents;
    @Autowired RaceService raceService;
    @Autowired MatchService matchService;
    @Autowired MatchdayService matchdayService;
    @Autowired RaceRepository races;
    @Autowired MatchRepository matches;
    @Autowired SeasonRepository seasons;
    @Autowired TeamRepository teams;
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;

    private TestHelper.SeasonFixture fixture;
    private UUID secondRaceId;

    @BeforeEach
    void seed() {
        fixture = helper.createFullSeasonFixture("TRI" + UUID.randomUUID().toString().substring(0, 6));
        secondRaceId = tx.execute(status -> {
            var race = new Race();
            race.setMatchday(fixture.matchday());
            race.setMatch(matches.findById(fixture.match().getId()).orElseThrow());
            race.setHomeTeamOverride(fixture.awayTeam());
            race.setAwayTeamOverride(fixture.homeTeam());
            return races.save(race).getId();
        });
    }

    @AfterEach
    void cleanUp() {
        tx.executeWithoutResult(status -> {
            helper.deleteSeasonCascade(seasons.findById(fixture.season().getId()).orElseThrow());
            seasons.flush();
            teams.deleteAllById(List.of(fixture.homeTeam().getId(), fixture.awayTeam().getId()));
        });
    }

    @Test
    void givenIncidentsOfBothRaces_whenRecording_thenTheMatchCountsThemOnAcrossItsRaces() {
        // when
        var numbers = List.of(record(fixture.race().getId()), record(secondRaceId), record(fixture.race().getId())).stream()
                .map(RecordedIncident::getCaseNumber).toList();

        // then
        assertThat(numbers).containsExactly(1, 2, 3);
    }

    @Test
    void givenDeletedIncident_whenRecordingAnother_thenOtherNumbersStay() {
        // given
        var first = record(fixture.race().getId());
        record(fixture.race().getId());

        // when
        service.delete(first.getId());

        // then
        assertThat(record(fixture.race().getId()).getCaseNumber()).isEqualTo(3);
        assertThatThrownBy(() -> service.delete(first.getId())).isInstanceOf(EntityNotFoundException.class);
    }

    @Test
    void givenParallelEntries_whenRecording_thenTheSecondWaitsAndTakesTheNextNumber() throws Exception {
        // when
        var failure = ConcurrentAttempts.second(tx, () -> record(fixture.race().getId()), () -> record(secondRaceId));

        // then
        assertThat(failure).isNull();
        assertThat(incidents.findByRaceIdInOrderByCaseNumberAscIdAsc(List.of(fixture.race().getId(), secondRaceId)))
                .extracting(RecordedIncident::getCaseNumber).containsExactly(1, 2);
    }

    @Test
    void givenIncident_whenEditing_thenRaceTeamAndTextsChangeAndTheNumberStays() {
        // given
        var id = record(fixture.race().getId()).getId();
        var values = RecordedIncidentValues.of("Lap 2", "Bravo 1 · T-BRV", "Changed", "Findings", "No further action",
                LocalDate.of(2025, 3, 1), "https://example.test/a", "https://example.test/s");

        // when
        service.update(id, secondRaceId, fixture.awayTeam().getId(), values);

        // then
        tx.executeWithoutResult(status -> {
            var stored = incidents.findById(id).orElseThrow();
            assertThat(stored.getRace().getId()).isEqualTo(secondRaceId);
            assertThat(stored.getReportingTeam().getId()).isEqualTo(fixture.awayTeam().getId());
            assertThat(stored.isDecided()).isTrue();
            assertThat(stored.getCaseNumber()).isEqualTo(1);
            assertThat(new RecordedIncidentValues(stored.getLocation(), stored.getInvolvedDrivers(), stored.getDescription(), stored.getAnalysis(),
                    stored.getDecision(), stored.getDecisionDate(), stored.getEvidenceLinks(), stored.getSourceUrl())).isEqualTo(values);
        });
    }

    @Test
    void givenTeamOrRaceOfAnotherMatch_whenSaving_thenTheFieldIsRefused() {
        // given
        var id = record(fixture.race().getId()).getId();
        var other = helper.createFullSeasonFixture("TRO" + UUID.randomUUID().toString().substring(0, 6));
        try {
            // when / then
            assertRefused("reportingTeamId", () -> service.create(fixture.race().getId(), other.homeTeam().getId(), values()));
            assertRefused("raceId", () -> service.update(id, other.race().getId(), null, values()));
        } finally {
            tx.executeWithoutResult(status -> {
                helper.deleteSeasonCascade(seasons.findById(other.season().getId()).orElseThrow());
                seasons.flush();
                teams.deleteAllById(List.of(other.homeTeam().getId(), other.awayTeam().getId()));
            });
        }
    }

    @Test
    void givenRaceWithoutOpponent_whenRecording_thenRefused() {
        // given
        UUID bye = tx.execute(status -> {
            var match = new Match(fixture.matchday(), fixture.homeTeam(), null);
            match.setBye(true);
            var race = new Race();
            race.setMatchday(fixture.matchday());
            race.setMatch(matches.save(match));
            return races.save(race).getId();
        });

        // when / then
        assertThatThrownBy(() -> service.create(bye, null, values())).isInstanceOf(BusinessRuleException.class).hasMessageContaining("two teams");
    }

    @Test
    void givenRecordedIncident_whenDeletingRaceMatchOrMatchday_thenRefusedUntilItIsDeleted() {
        // given
        var id = record(fixture.race().getId()).getId();

        // when / then
        assertThatThrownBy(() -> raceService.deleteRace(fixture.race().getId())).isInstanceOf(BusinessRuleException.class).hasMessageContaining("recorded incident");
        assertThatThrownBy(() -> matchService.deleteMatch(fixture.match().getId())).isInstanceOf(BusinessRuleException.class).hasMessageContaining("recorded incident");
        assertThatThrownBy(() -> matchdayService.deleteMatchday(fixture.matchday().getId())).isInstanceOf(BusinessRuleException.class).hasMessageContaining("recorded incident");
        assertThat(incidents.existsById(id)).isTrue();
        service.delete(id);
        raceService.deleteRace(fixture.race().getId());
        assertThat(races.existsById(fixture.race().getId())).isFalse();
    }

    @Test
    void givenRecordedIncident_whenMovingTheMatchToAnotherMatchday_thenItGoesAlong() {
        // given
        var id = record(fixture.race().getId()).getId();
        var target = helper.createMatchday(fixture.season(), "Test second matchday", 2);

        // when
        matchService.moveToMatchday(fixture.match().getId(), target.getId());

        // then
        tx.executeWithoutResult(status -> assertThat(incidents.findById(id).orElseThrow().getRace().getMatchday().getId()).isEqualTo(target.getId()));
    }

    @Test
    void givenRecordedIncident_whenSavingTheSameDriversInAnotherOrder_thenTheirOrderStays() {
        // given
        var id = service.create(fixture.race().getId(), null, drivers("Guest\nAlpha 1 · T-ALF")).getId();

        // when
        service.update(id, fixture.race().getId(), null, drivers("Alpha 1 · T-ALF\nGuest"));

        // then
        assertThat(incidents.findById(id).orElseThrow().getInvolvedDrivers()).isEqualTo("Guest\nAlpha 1 · T-ALF");
    }

    private static RecordedIncidentValues drivers(String drivers) {
        return RecordedIncidentValues.of(null, drivers, "Test report", null, null, null, null, null);
    }

    private RecordedIncident record(UUID raceId) {
        Team reporting = fixture.homeTeam();
        return service.create(raceId, reporting.getId(), values());
    }

    private static RecordedIncidentValues values() {
        return RecordedIncidentValues.of(null, null, "Test report", null, null, null, null, null);
    }

    private static void assertRefused(String field, org.assertj.core.api.ThrowableAssert.ThrowingCallable saving) {
        assertThatThrownBy(saving).isInstanceOfSatisfying(RecordedIncidentException.class,
                refused -> assertThat(refused.getErrors()).containsOnlyKeys(field));
    }
}
