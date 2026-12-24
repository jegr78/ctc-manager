package org.ctc.discord.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.PersistenceException;
import jakarta.persistence.PessimisticLockException;
import java.sql.SQLException;
import java.util.UUID;
import org.ctc.discord.DiscordBotIdentityCache;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.exception.DiscordChannelBusyException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.Match;
import org.ctc.domain.repository.MatchRepository;
import org.hibernate.exception.LockAcquisitionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

class DiscordChannelServiceLockTest {

	private static final String BUSY =
			"Another request is changing this match's Discord channel. Reload the page and try again.";

	private final DiscordRestClient restClient = mock(DiscordRestClient.class);
	private final EntityManager entityManager = mock(EntityManager.class);
	private final org.ctc.domain.repository.SeasonRepository seasons = mock(org.ctc.domain.repository.SeasonRepository.class);
    private final DiscordGlobalConfigService configs = mock(DiscordGlobalConfigService.class);
    private final DiscordChannelService service = new DiscordChannelService(restClient,
			configs, mock(DiscordBotIdentityCache.class),
			mock(MatchRepository.class), mock(ApplicationEventPublisher.class), entityManager, seasons,
            mock(org.ctc.domain.service.IncidentLifecycleGuard.class),
            mock(org.ctc.domain.repository.TeamPickChannelBindingRepository.class), java.time.Clock.fixed(java.time.Instant.parse("2026-07-01T18:00:00Z"), java.time.ZoneOffset.UTC),
            org.mockito.Mockito.mock(org.ctc.domain.service.MatchGroupService.class));
	private final Match match = new Match();

	@BeforeEach
	void setUp() {
		match.setId(UUID.randomUUID());
        var season = new org.ctc.domain.model.Season("Test channel locking"); season.setId(UUID.randomUUID());
        var day = new org.ctc.domain.model.Matchday(); var phase = new org.ctc.domain.model.SeasonPhase(); phase.setSeason(season); day.setPhase(phase); match.setMatchday(day);
        when(seasons.findByIdForUpdate(season.getId())).thenReturn(java.util.Optional.of(season));
        when(configs.getOrInitialize()).thenReturn(new org.ctc.discord.model.DiscordGlobalConfig());
		when(entityManager.find(Match.class, match.getId())).thenReturn(match);
	}

	@Test
	void givenMatchLockedByAnotherRequest_whenChannelCreated_thenBusyMessageAndNoDiscordCall() {
		// given
		doThrow(new LockTimeoutException("timeout")).when(entityManager)
				.refresh(eq(match), eq(LockModeType.PESSIMISTIC_WRITE));

		// when / then
		assertThatThrownBy(() -> service.createMatchChannel(match))
				.isInstanceOf(DiscordChannelBusyException.class)
				.hasMessage(BUSY);
		verifyNoInteractions(restClient);
	}

	@Test
	void givenMatchLockedByAnotherRequest_whenChannelLinked_thenBusyMessageAndNoDiscordCall() {
		// given
		doThrow(new PessimisticLockException("locked")).when(entityManager)
				.refresh(eq(match), eq(LockModeType.PESSIMISTIC_WRITE));

		// when / then
		assertThatThrownBy(() -> service.linkExistingChannel(match, "c1"))
				.isInstanceOf(DiscordChannelBusyException.class)
				.hasMessage(BUSY);
		verifyNoInteractions(restClient);
	}

	@Test
	void givenDeadlockWhileLocking_whenChannelCreated_thenBusyMessageAndNoDiscordCall() {
		// given
		doThrow(new PersistenceException("deadlock",
				new LockAcquisitionException("deadlock", new SQLException("Deadlock found", "40001", 1213))))
				.when(entityManager).refresh(eq(match), eq(LockModeType.PESSIMISTIC_WRITE));

		// when / then
		assertThatThrownBy(() -> service.createMatchChannel(match))
				.isInstanceOf(DiscordChannelBusyException.class)
				.hasMessage(BUSY);
		verifyNoInteractions(restClient);
	}

	@Test
	void givenBerlinServer_whenChannelArchived_thenStoreServerTimeLikeTheAuditColumns() throws Exception {
		// given
		match.setDiscordChannelId("c1");
		var original = java.util.TimeZone.getDefault();
		try {
			java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Berlin"));

			// when
			service.moveToArchive(match.getId(), "cat-archive");

			// then
			assertThat(match.getDiscordChannelArchivedAt()).as("18:00Z in summer").isEqualTo(java.time.LocalDateTime.of(2026, 7, 1, 20, 0));
		} finally {
			java.util.TimeZone.setDefault(original);
		}
	}

	@Test
	void givenOtherPersistenceFailureWhileLocking_whenChannelCreated_thenItPropagates() {
		// given
		var failure = new PersistenceException("broken");
		doThrow(failure).when(entityManager).refresh(eq(match), eq(LockModeType.PESSIMISTIC_WRITE));

		// when / then
		assertThatThrownBy(() -> service.createMatchChannel(match)).isSameAs(failure);
	}

	@Test
	void givenMatchDeletedBeforeTheLock_whenChannelCreated_thenNotFound() {
		// given
		doThrow(new jakarta.persistence.EntityNotFoundException("gone")).when(entityManager)
				.refresh(any(Match.class), eq(LockModeType.PESSIMISTIC_WRITE));

		// when / then
		assertThatThrownBy(() -> service.createMatchChannel(match))
				.isInstanceOf(EntityNotFoundException.class)
				.hasMessage("Match not found with id: " + match.getId());
		verifyNoInteractions(restClient);
	}
}
