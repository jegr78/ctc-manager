package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.RosterRequest;
import org.ctc.domain.model.RosterRequestKind;
import org.ctc.domain.model.RosterRequestStatus;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RosterRequestRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@Tag("integration")
class RosterRequestPersistenceIT {
    private static final Instant SUBMITTED = Instant.parse("2027-03-28T01:30:15.123456Z");

    @Autowired SeasonManagementService seasonService;
    @Autowired DriverMergeService merges;
    @Autowired DriverService driverService;
    @Autowired RosterRequestRepository requests;
    @Autowired SeasonRepository seasons;
    @Autowired DriverRepository drivers;
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    private final String id = UUID.randomUUID().toString().substring(0, 8);
    private final UUID batch = UUID.randomUUID();
    private Season season;
    private Team team;
    private Driver driver;

    @BeforeEach
    void createSeasonTeamAndDriver() {
        season = helper.created(seasonService.save(null, "Test Roster " + id, 2091, 1, "", false));
        team = helper.createTeam("Test Roster " + id, "TR" + id);
        driver = helper.createDriver("Test_Ro_" + id, "Test Roster Driver");
    }

    @AfterEach
    void removeCreatedRows() {
        helper.deleteCreated();
    }

    @Test
    void givenStoredRequests_whenReading_thenABatchKeepsItsOrderAndOpenOnesAreCounted() {
        // given
        long openBefore = requests.countByStatus(RosterRequestStatus.OPEN);
        store(RosterRequestKind.REMOVE, driver, 1, RosterRequestStatus.OPEN);
        store(RosterRequestKind.ADD, null, 0, RosterRequestStatus.OPEN);
        store(RosterRequestKind.RENAME, driver, 2, RosterRequestStatus.APPROVED);

        // when / then
        assertThat(requests.findByBatchIdOrderByPosition(batch)).extracting(RosterRequest::getKind)
                .containsExactly(RosterRequestKind.ADD, RosterRequestKind.REMOVE, RosterRequestKind.RENAME);
        assertThat(requests.findByBatchIdOrderByPosition(batch)).extracting(RosterRequest::getSubmittedAt).containsOnly(SUBMITTED);
        assertThat(requests.countByStatus(RosterRequestStatus.OPEN)).isEqualTo(openBefore + 2);
        assertThat(requests.countBySeasonIdAndStatus(season.getId(), RosterRequestStatus.OPEN)).isEqualTo(2);
        assertThat(requests.findBySeasonIdAndStatus(season.getId(), RosterRequestStatus.APPROVED)).extracting(RosterRequest::getKind)
                .containsExactly(RosterRequestKind.RENAME);
        assertThatThrownBy(() -> store(RosterRequestKind.ADD, null, 0, RosterRequestStatus.OPEN)).as("a position twice")
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void givenDriverWithRequests_whenMergingIntoAnother_thenOpenAndDecidedRequestsMoveToTheKeptDriver() {
        // given
        var kept = helper.createDriver("Test_Rk_" + id, "Test Roster Kept");
        var open = store(RosterRequestKind.REMOVE, driver, 0, RosterRequestStatus.OPEN);
        var decided = store(RosterRequestKind.RENAME, driver, 1, RosterRequestStatus.REJECTED);

        // when
        merges.merge(driver.getId(), kept.getId());

        // then
        assertThat(requests.findByDriverId(kept.getId())).extracting(RosterRequest::getId).containsExactlyInAnyOrder(open, decided);
        assertThat(drivers.existsById(driver.getId())).as("the merged driver is gone").isFalse();
    }

    @Test
    void givenDriverWithRequest_whenDeletingTheDriver_thenItIsRefused() {
        // given
        store(RosterRequestKind.REMOVE, driver, 0, RosterRequestStatus.WITHDRAWN);

        // when / then
        assertThatThrownBy(() -> driverService.delete(driver.getId())).isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("still referenced");
        assertThat(drivers.existsById(driver.getId())).isTrue();
    }

    @Test
    void givenOpenRequests_whenDeletingTheSeason_thenItIsRefusedUntilAllAreDecided() {
        // given
        store(RosterRequestKind.REMOVE, driver, 0, RosterRequestStatus.OPEN);
        store(RosterRequestKind.ADD, null, 1, RosterRequestStatus.OPEN);
        store(RosterRequestKind.ADD, null, 2, RosterRequestStatus.CLOSED);

        // when / then
        assertThatThrownBy(() -> seasonService.delete(season.getId())).isInstanceOf(BusinessRuleException.class)
                .hasMessage("This season has 2 open roster requests. Approve or reject them first.");
        assertThat(requests.findByBatchIdOrderByPosition(batch)).hasSize(3);

        // when
        decide(0);

        // then
        assertThatThrownBy(() -> seasonService.delete(season.getId())).isInstanceOf(BusinessRuleException.class)
                .hasMessage("This season has 1 open roster request. Approve or reject it first.");

        // when
        decide(1);
        seasonService.delete(season.getId());

        // then
        assertThat(seasons.existsById(season.getId())).isFalse();
        assertThat(requests.findByBatchIdOrderByPosition(batch)).isEmpty();
    }

    private void decide(int position) {
        tx.executeWithoutResult(status -> requests.findByBatchIdOrderByPosition(batch).get(position).setStatus(RosterRequestStatus.APPROVED));
    }

    private UUID store(RosterRequestKind kind, Driver about, int position, RosterRequestStatus status) {
        var request = new RosterRequest();
        request.setSeason(season);
        request.setTeam(team);
        request.setKind(kind);
        request.setDriver(about);
        request.setBatchId(batch);
        request.setPosition(position);
        request.setChannelId("223456789012345678");
        request.setSubmittedBy("123456789012345678");
        request.setSubmittedAt(SUBMITTED);
        request.setStatus(status);
        return requests.saveAndFlush(request).getId();
    }
}
