package org.ctc.domain.service;

import java.util.List;
import java.util.UUID;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceOutcome;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.service.RaceService.RaceResultData;
import org.ctc.live.LiveScoreService;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.ctc.testsupport.RacePenaltyFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@CtcDevSpringBootContext
@Tag("integration")
class RaceOutcomeIT extends RacePenaltyFixture {
    @Autowired private RaceRepository raceRows;
    @Autowired private RaceResultRepository resultRows;
    @Autowired private RaceFormDataService forms;
    @Autowired private RaceDisqualificationService disqualifications;
    @Autowired private DriverRankingService rankings;
    @Autowired private LiveScoreService live;
    private UUID third;

    @BeforeEach
    void thirdDriver() {
        tx.executeWithoutResult(status -> {
            var race = raceRows.findById(raceId).orElseThrow();
            var scheme = race.getMatchday().getPhase().getRaceScoring();
            scheme.setRacePoints("80,70,60");
            scheme.setQualiPoints("5");
            scheme.setFastestLapPoints(2);
            var driver = helper.createDriver("T-Outcome-" + UUID.randomUUID().toString().substring(0, 6), "Third");
            lineups.saveAndFlush(new RaceLineup(race, driver, race.getAwayTeam()));
            third = driver.getId();
        });
    }

    @AfterEach
    @Override
    protected void cleanUp() {
        super.cleanUp();
        drivers.deleteById(third);
    }

    @Test
    void givenDriverWhoDidNotStart_whenSaving_thenHeHasNoPositionNoPointsAndNoRaceInTheStatistics() {
        // when
        races.saveResults(raceId, List.of(finished(homeDriver, 1), finished(awayDriver, 2),
                row(third, 2, 1, true, RaceOutcome.DNS, true, null)));

        // then
        var dns = result(third);
        assertThat(List.of(dns.getPosition(), dns.getQualiPosition(), dns.getPointsTotal())).containsOnly(0);
        assertThat(dns.isFastestLap()).isFalse();
        assertThat(dns.getClassificationLabel()).isEqualTo("DNS");
        assertThat(dns.getQualiLabel()).isEqualTo("–");
        assertScores(80, 70);
        tx.executeWithoutResult(status -> {
            assertThat(raceRows.findById(raceId).orElseThrow().getResults().getLast().getDriver().getId()).as("listed last").isEqualTo(third);
            assertThat(rankings.calculateAlltimeRanking(List.of(seasonId))).extracting(ranking -> ranking.getDriver().getId())
                    .contains(homeDriver).doesNotContain(third);
            assertThat(live.leg(raceId).rows().getLast().outcome()).isEqualTo("DNS");
        });
        assertThat(forms.getResultsFormData(raceId).data().results()).filteredOn(row -> row.driverId().equals(third))
                .extracting(RaceResultData::outcome).as("the editor shows it again").containsExactly(RaceOutcome.DNS);
    }

    @Test
    void givenDriverFieldedAfterTheResults_whenOpeningTheEditor_thenHeIsListedAndCanBeSavedAsDns() {
        // given
        races.saveResults(raceId, List.of(finished(homeDriver, 1), finished(awayDriver, 2)));

        // when
        var form = forms.getResultsFormData(raceId);

        // then
        var late = form.data().results().getLast();
        assertThat(late.driverId()).isEqualTo(third);
        assertThat(List.of(late.position(), late.qualiPosition())).as("left for the admin to enter").containsOnly(0);
        assertThat(late.outcome()).isEqualTo(RaceOutcome.FINISHED);
        assertThat(late.racePoints()).isTrue();
        assertThat(form.namesWithoutResult(List.of(homeDriver, third))).containsExactly(late.driverPsnId());
        assertThat(form.namesWithoutResult(List.of(homeDriver))).as("a rejected form that does not list him").isEmpty();
        assertThatThrownBy(() -> races.saveResults(raceId, form.data().results())).isInstanceOf(BusinessRuleException.class);

        // when
        races.saveResults(raceId, List.of(finished(homeDriver, 1), finished(awayDriver, 2),
                row(third, 0, 0, false, RaceOutcome.DNS, true, null)));

        // then
        assertThat(forms.getResultsFormData(raceId).driversWithoutResult()).isEmpty();
        assertScores(80, 70);
    }

    @Test
    void givenLateGuestOfASubTeam_whenOpeningTheEditor_thenHeIsListedForHisTeam() {
        // given
        races.saveResults(raceId, List.of(finished(homeDriver, 1), finished(awayDriver, 2)));
        tx.executeWithoutResult(status -> {
            var sub = helper.createTeam("Test Outcome Sub", "T-OS" + UUID.randomUUID().toString().substring(0, 4));
            sub.setParentTeam(teams.findById(awayId).orElseThrow());
            var row = lineups.findByRaceIdAndDriverId(raceId, third).orElseThrow();
            row.setTeam(sub);
            row.setGuest(true);

            // when / then
            assertThat(forms.getResultsFormData(raceId).driversWithoutResult()).singleElement()
                    .satisfies(late -> assertThat(late.teamShortName()).isEqualTo(sub.getShortName()));
            status.setRollbackOnly();
        });
    }

    @Test
    void givenWalkoverAfterTheResults_whenOpeningTheEditor_thenNoInputIsRequested() {
        // given
        races.saveResults(raceId, List.of(finished(homeDriver, 1), finished(awayDriver, 2)));
        tx.executeWithoutResult(status -> {
            matches.findById(matchId).orElseThrow().setWalkoverTeam(teams.findById(awayId).orElseThrow());

            // when / then
            var form = forms.getResultsFormData(raceId);
            assertThat(form.driversWithoutResult()).isEmpty();
            assertThat(form.data().results()).hasSize(2);
            status.setRollbackOnly();
        });
    }

    @Test
    void givenLineupRowOfATeamOutsideTheRace_whenOpeningTheEditor_thenItIsNotOffered() {
        // given
        races.saveResults(raceId, List.of(finished(homeDriver, 1), finished(awayDriver, 2)));
        tx.executeWithoutResult(status -> {
            var other = helper.createTeam("Test Outcome Other", "T-OO" + UUID.randomUUID().toString().substring(0, 4));
            lineups.findByRaceIdAndDriverId(raceId, third).orElseThrow().setTeam(other);

            // when / then
            var form = forms.getResultsFormData(raceId);
            assertThat(form.data().results()).extracting(RaceResultData::driverId).containsExactlyInAnyOrder(homeDriver, awayDriver);
            assertThat(form.driversWithoutResult()).isEmpty();
            status.setRollbackOnly();
        });
    }

    @Test
    void givenDnf_whenSaving_thenItsPositionScoresUnlessSwitchedOffAndNobodyMovesUp() {
        // when
        races.saveResults(raceId, List.of(row(homeDriver, 2, 1, false, RaceOutcome.DNF, true, null), finished(awayDriver, 1), finished(third, 3)));

        // then
        assertThat(result(homeDriver).getPointsTotal()).as("a disconnect keeps its points").isEqualTo(75);
        assertThat(result(homeDriver).getClassificationLabel()).isEqualTo("DNF");

        // when
        races.saveResults(raceId, List.of(row(homeDriver, 2, 1, true, RaceOutcome.DNF, false, null), finished(awayDriver, 1), finished(third, 3)));

        // then
        assertThat(result(homeDriver).getPointsRace()).isZero();
        assertThat(result(homeDriver).getPointsTotal()).as("pole and fastest lap stay").isEqualTo(7);
        assertThat(result(third).getPointsRace()).as("keeps the place entered").isEqualTo(60);
        tx.executeWithoutResult(status -> assertThat(rankings.calculateAlltimeRanking(List.of(seasonId)))
                .filteredOn(ranking -> ranking.getDriver().getId().equals(homeDriver)).singleElement()
                .satisfies(ranking -> assertThat(ranking.getRacesCount()).as("a race driven").isEqualTo(1)));
    }

    @Test
    void givenDsqInTheEditor_whenSavingWithoutAndWithPoints_thenHistoryIsWrittenAndOnlyALostPlaceMovesOthers() {
        // when
        races.saveResults(raceId, List.of(row(homeDriver, 1, 1, false, RaceOutcome.DSQ, false, "Test reason"), finished(awayDriver, 2),
                finished(third, 3)), "test-manager");

        // then
        assertThat(result(homeDriver).getPointsTotal()).isEqualTo(5);
        assertThat(result(awayDriver).getPointsRace()).isEqualTo(80);
        assertThat(disqualifications.view(raceId, result(homeDriver).getId()).history()).singleElement()
                .satisfies(row -> {
                    assertThat(row.getReason()).isEqualTo("Test reason");
                    assertThat(row.getActorId()).isEqualTo("test-manager");
                });

        // when
        var keeping = List.of(row(homeDriver, 1, 1, false, RaceOutcome.DSQ, true, null), finished(awayDriver, 2), finished(third, 3));
        assertThatThrownBy(() -> races.saveResults(raceId, keeping, "test-manager")).as("giving points back needs a reason")
                .isInstanceOf(BusinessRuleException.class).hasMessageContaining("reason");
        races.saveResults(raceId, List.of(row(homeDriver, 1, 1, false, RaceOutcome.DSQ, true, "Minor offence"), finished(awayDriver, 2),
                finished(third, 3)), "test-manager");

        // then
        assertThat(result(homeDriver).getPointsRace()).isEqualTo(80);
        assertThat(result(homeDriver).getClassificationLabel()).isEqualTo("DSQ");
        assertThat(result(awayDriver).getPointsRace()).as("nobody moves up").isEqualTo(70);
        assertThat(disqualifications.view(raceId, result(homeDriver).getId()).history()).extracting(row -> row.getReason())
                .containsExactly("Test reason", "Race points kept: Minor offence");

        // when
        races.saveResults(raceId, keeping, "test-manager");

        // then
        assertThat(disqualifications.view(raceId, result(homeDriver).getId()).history()).as("nothing changed").hasSize(2);
    }

    @Test
    void givenSavedDsq_whenAFormWithoutReasonOrManagerChangesIt_thenRejectedAndKept() {
        // given
        races.saveResults(raceId, List.of(row(homeDriver, 1, 1, false, RaceOutcome.DSQ, false, "Test reason"), finished(awayDriver, 2)), "test-manager");

        // when / then
        assertThatThrownBy(() -> races.saveResults(raceId, List.of(finished(homeDriver, 1), finished(awayDriver, 2)), "test-manager"))
                .as("an outdated page").isInstanceOf(BusinessRuleException.class).hasMessageContaining("reason");
        assertThatThrownBy(() -> races.saveResults(raceId, List.of(row(homeDriver, 1, 1, false, RaceOutcome.FINISHED, true, "Clear"),
                finished(awayDriver, 2)))).isInstanceOf(BusinessRuleException.class).hasMessageContaining("manager identity");
        assertThatThrownBy(() -> races.saveResults(raceId, List.of(row(homeDriver, 1, 1, false, RaceOutcome.DNS, false, "Clear"),
                finished(awayDriver, 2)), "test-manager")).isInstanceOf(BusinessRuleException.class).hasMessageContaining("Clear the DSQ");
        assertThat(result(homeDriver).isDisqualified()).isTrue();

        // when
        races.saveResults(raceId, List.of(row(homeDriver, 1, 1, false, RaceOutcome.DNF, false, "Was a retirement"), finished(awayDriver, 2)), "test-manager");

        // then
        assertThat(result(homeDriver).getClassificationLabel()).isEqualTo("DNF");
        assertThat(result(homeDriver).getPointsRace()).isZero();
        assertThat(disqualifications.view(raceId, result(homeDriver).getId()).history()).hasSize(2);
    }

    @Test
    void givenDnfWithoutPoints_whenItsDsqIsClearedOnTheDsqPage_thenItStillHasNoPoints() {
        // given
        races.saveResults(raceId, List.of(row(homeDriver, 2, 1, false, RaceOutcome.DNF, false, null), finished(awayDriver, 1), finished(third, 3)));
        var id = result(homeDriver).getId();

        // when
        for (boolean disqualified : List.of(true, false)) {
            var view = disqualifications.view(raceId, id);
            disqualifications.save(raceId, id, new RaceDisqualificationService.Correction(disqualified, view.revision(), view.fingerprint(),
                    view.generation(), "Test reason"), "test-manager");
        }

        // then
        assertThat(result(homeDriver).getClassificationLabel()).isEqualTo("DNF");
        assertThat(result(homeDriver).getPointsRace()).isZero();
    }

    @Test
    void givenSavedOutcomes_whenACallerSendsNone_thenTheyStayAndAPlacedDriverStarted() {
        // given
        races.saveResults(raceId, List.of(row(homeDriver, 1, 1, false, RaceOutcome.DSQ, false, "Test reason"),
                row(awayDriver, 2, 2, false, RaceOutcome.DNF, false, null), row(third, 0, 0, false, RaceOutcome.DNS, false, null)), "test-manager");

        // when
        races.saveResults(raceId, List.of(new RaceResultData(homeDriver, null, null, 2, 1, false),
                new RaceResultData(awayDriver, null, null, 1, 2, false), new RaceResultData(third, null, null, 3, 3, false)));

        // then
        assertThat(result(homeDriver).getClassificationLabel()).isEqualTo("DSQ");
        assertThat(result(awayDriver).getClassificationLabel()).isEqualTo("DNF");
        assertThat(result(awayDriver).getPointsRace()).isZero();
        assertThat(result(third).shownOutcome()).isEqualTo(RaceOutcome.FINISHED);
    }

    private RaceResult result(UUID driver) {
        return tx.execute(status -> {
            var result = resultRows.findByDriverId(driver).stream().filter(row -> row.getRace().getId().equals(raceId)).findFirst().orElseThrow();
            result.getClassificationLabel();
            return result;
        });
    }

    private static RaceResultData finished(UUID driver, int position) {
        return row(driver, position, position == 1 ? 2 : position == 2 ? 3 : 4, false, RaceOutcome.FINISHED, true, null);
    }

    private static RaceResultData row(UUID driver, int position, int quali, boolean fastest, RaceOutcome outcome, boolean points, String reason) {
        return new RaceResultData(driver, "T-Driver", null, position, quali, fastest, outcome, points, reason);
    }
}
