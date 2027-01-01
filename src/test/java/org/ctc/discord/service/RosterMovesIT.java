package org.ctc.discord.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.service.DriverService;
import org.ctc.domain.service.DriverTransferService;
import org.ctc.domain.service.RosterMoved;
import org.ctc.domain.service.RosterService;
import org.ctc.domain.service.RosterService.Removal;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@CtcDevSpringBootContext
@Tag("integration")
class RosterMovesIT {

    @Autowired RosterMoves moves;
    @Autowired RosterService rosters;
    @Autowired DriverService driverService;
    @Autowired DriverTransferService transfers;
    @Autowired SeasonDriverRepository registrations;
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;

    private TransactionTemplate currentReads;
    private Season season;
    private Team main;
    private Team sub;
    private Team rival;
    private Driver driver;

    @BeforeEach
    void openRequest() {
        currentReads = new TransactionTemplate(tx.getTransactionManager());
        currentReads.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        String id = UUID.randomUUID().toString().substring(0, 6);
        season = helper.createSeason("Test_Moves_" + id);
        main = helper.createTeam("Test Moves Main " + id, "Test_MM_" + id);
        sub = helper.createSubTeam("Test Moves Sub " + id, "Test_MS_" + id, main);
        rival = helper.createTeam("Test Moves Rival " + id, "Test_MR_" + id);
        driver = helper.createDriver("Test_Mv_" + id, "Test Moves");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
    }

    @AfterEach
    void clean() {
        RequestContextHolder.resetRequestAttributes();
        tx.executeWithoutResult(status -> registrations.findByDriverId(driver.getId()).forEach(registrations::delete));
        helper.deleteCreated();
    }

    @Test
    void givenFreeDriver_whenRegistering_thenOneMoveWithoutATeamLeft() {
        register(main, null);

        assertThat(moves.drain()).containsExactly(moved(null));
        assertThat(moves.drain()).as("drained").isEmpty();
    }

    @Test
    void givenDriverInTheRoster_whenRegisteringAgain_thenNoMove() {
        register(main, null);
        moves.drain();

        register(main, null);

        assertThat(moves.drain()).isEmpty();
    }

    @Test
    void givenDriverOfAnotherOrganisation_whenRegistering_thenNamesTheTeamHeLeaves() {
        register(rival, null);
        moves.drain();

        register(main, rival.getId());

        assertThat(moves.drain()).containsExactly(moved(rival));
    }

    @Test
    void givenDriverInTheRoster_whenRemoving_thenNamesTheTeamHeLeaves() {
        register(main, null);
        moves.drain();

        rosters.removeFromSeason(driver.getId(), season.getId(), Removal.DEREGISTER);

        assertThat(moves.drain()).containsExactly(moved(main));
    }

    @Test
    void givenFormerDriver_whenBroughtBack_thenOneMove() {
        register(main, null);
        setInRoster(false);
        moves.drain();

        rosters.bringBack(driver.getId(), season.getId());

        assertThat(moves.drain()).containsExactly(moved(null));
    }

    @Test
    void givenDriverPage_whenAssigning_thenOnlyAChangeIsAMove() {
        driverService.assignToSeason(driver.getId(), season.getId(), main.getId(), false);
        assertThat(moves.drain()).as("new").containsExactly(moved(null));

        driverService.assignToSeason(driver.getId(), season.getId(), main.getId(), false);
        assertThat(moves.drain()).as("nothing changed").isEmpty();

        driverService.assignToSeason(driver.getId(), season.getId(), sub.getId(), false);
        assertThat(moves.drain()).as("sister team").containsExactly(moved(null));

        driverService.assignToSeason(driver.getId(), season.getId(), rival.getId(), true);
        assertThat(moves.drain()).as("another organisation").containsExactly(moved(sub));

        setInRoster(false);
        driverService.assignToSeason(driver.getId(), season.getId(), rival.getId(), false);
        assertThat(moves.drain()).as("in the roster again").containsExactly(moved(null));
    }

    @Test
    void givenRollback_whenRegistering_thenNoMove() {
        currentReads.executeWithoutResult(status -> {
            rosters.register(season, driver, main, null);
            status.setRollbackOnly();
        });

        assertThat(moves.drain()).isEmpty();
    }

    @Test
    void givenTransferAsTheSheetImportDoesIt_whenCommitted_thenNoMove() {
        register(rival, null);
        moves.drain();

        currentReads.executeWithoutResult(status -> transfers.transfer(
                registrations.findBySeasonIdAndDriverId(season.getId(), driver.getId()).orElseThrow(), main, true));

        assertThat(moves.drain()).isEmpty();
    }

    @Test
    void givenNoWebRequest_whenRegistering_thenNothingIsCollected() {
        RequestContextHolder.resetRequestAttributes();

        register(main, null);

        assertThat(moves.drain()).isEmpty();
    }

    private void register(Team team, UUID movedFrom) {
        currentReads.executeWithoutResult(status -> rosters.register(season, driver, team, movedFrom));
    }

    private void setInRoster(boolean inRoster) {
        tx.executeWithoutResult(status -> registrations.findBySeasonIdAndDriverId(season.getId(), driver.getId()).orElseThrow().setInRoster(inRoster));
    }

    private RosterMoved moved(Team left) {
        return new RosterMoved(season.getId(), driver.getId(), left == null ? null : left.getId());
    }
}
