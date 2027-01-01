package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.ctc.backup.lock.ImportLockService;
import org.ctc.dataimport.DriverMatchingService;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.RosterRequest;
import org.ctc.domain.model.Season;
import org.ctc.domain.picks.ManagementPickActor;
import org.ctc.domain.picks.RosterActor;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.RosterRequestRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.RosterDecisionService.Outcome;
import org.ctc.domain.service.RosterDecisionService.Shown;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

class RosterLockConflictTest {

	private static final String MESSAGE = "The roster changed while saving. Try again";
	private static final ManagementPickActor ADMIN = new ManagementPickActor("test-admin");

	private final SeasonRepository seasons = mock(SeasonRepository.class);
	private final RosterRequestRepository requests = mock(RosterRequestRepository.class);
	private final PickWriteExecutor writes = new PickWriteExecutor(new ImportLockService(Duration.ofMillis(1)), new NoTransactions());
	private final DriverTransferService transfers = new DriverTransferService(seasons, mock(RaceRepository.class), mock(RaceResultRepository.class),
			mock(RaceLineupRepository.class), mock(SeasonDriverRepository.class), mock(DriverOrganisationRule.class), mock(EntityManager.class));
	private final RosterRequest request = new RosterRequest();

	@BeforeEach
	void lockTheSeasonElsewhere() {
		when(seasons.findByIdForUpdate(any())).thenThrow(new PessimisticLockingFailureException("Lock conflict"));
		request.setId(UUID.randomUUID());
		request.setSeason(new Season());
		request.setDriver(new Driver("Test_Kestrel", "Test"));
	}

	@Test
	void givenALockedSeason_whenSendingOrWithdrawing_thenTheRefusalNamesTheRoster() {
		// given
		var service = new RosterRequestService(writes, mock(PickAccessService.class), transfers, mock(RosterAssessor.class),
				mock(DriverOrganisationRule.class), mock(DriverMatchingService.class), requests, seasons, mock(TeamRepository.class),
				mock(DriverRepository.class), mock(SeasonDriverRepository.class), mock(ApplicationEventPublisher.class), Clock.systemUTC());
		var actor = new RosterActor("100", "200", "300", UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 0);

		// when / then
		assertRefused(() -> service.send(actor, UUID.randomUUID(), List.of()));
		assertRefused(() -> service.withdraw(actor, Set.of()));
	}

	@Test
	void givenALockedSeason_whenDeciding_thenTheRefusalNamesTheRosterAndACollectiveNoteTheDriver() {
		// given
		when(requests.findById(request.getId())).thenReturn(Optional.of(request));
		when(requests.findWithDriverById(request.getId())).thenReturn(Optional.of(request));
		var service = new RosterDecisionService(writes, mock(PickSessionEpoch.class), transfers, mock(RosterAssessor.class), mock(RosterService.class),
				mock(DriverAccountService.class), mock(DriverService.class), mock(DriverMatchingService.class), requests, mock(DriverRepository.class), mock(SeasonDriverRepository.class),
				mock(EntityManager.class), mock(ApplicationEventPublisher.class), Clock.systemUTC());
		var shown = new Shown(request.getId(), "token");

		// when / then
		assertRefused(() -> service.approve(shown, null, false, null, null, ADMIN));
		assertRefused(() -> service.reject(shown, "Test reason", ADMIN));
		assertRefused(() -> service.close(request.getId(), ADMIN));
		assertThat(service.approveAll(List.of(shown), ADMIN)).isEqualTo(new Outcome(0, List.of("Test_Kestrel: " + MESSAGE)));
	}

	private static void assertRefused(ThrowingCallable action) {
		assertThatThrownBy(action).isInstanceOf(BusinessRuleException.class).hasMessage(MESSAGE);
	}

	private static final class NoTransactions extends AbstractPlatformTransactionManager {
		@Override protected Object doGetTransaction() { return new Object(); }
		@Override protected void doBegin(Object transaction, TransactionDefinition definition) { }
		@Override protected void doCommit(DefaultTransactionStatus status) { }
		@Override protected void doRollback(DefaultTransactionStatus status) { }
	}
}
