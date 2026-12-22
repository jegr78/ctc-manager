package org.ctc.discord.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import org.ctc.domain.exception.BusinessRuleException;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class DiscordPostTargetLocksTest {

	private final DiscordPostTargetLocks locks = new DiscordPostTargetLocks(Duration.ofMillis(50));

	@Test
	void givenTargetHeldByAnotherTransaction_whenItIsSentAgain_thenTheSecondIsRejectedAndOtherTargetsAreFree() {
		inTransaction(() -> {
			// given
			locks.holdUntilCompletion("match-1");

			// when / then
			assertThatThrownBy(() -> inOtherThread("match-1")).as("same post").hasCauseInstanceOf(BusinessRuleException.class)
					.hasMessageContaining("still being sent");
			assertThatCode(() -> inOtherThread("match-2")).as("another post").doesNotThrowAnyException();
		});
	}

	@Test
	void givenRolledBackTransaction_whenTheTargetIsSentAgain_thenItIsFree() {
		// given
		inTransaction(() -> locks.holdUntilCompletion("match-1"));

		// when / then
		assertThatCode(() -> inOtherThread("match-1")).as("released after completion").doesNotThrowAnyException();
	}

	@Test
	void whenCalledOutsideATransaction_thenItFailsWithoutKeepingTheLock() {
		// when / then
		assertThatThrownBy(() -> locks.holdUntilCompletion("match-1")).isInstanceOf(IllegalStateException.class);
		assertThatCode(() -> inOtherThread("match-1")).as("nothing is held").doesNotThrowAnyException();
	}

	private void inOtherThread(String target) {
		CompletableFuture.runAsync(() -> inTransaction(() -> locks.holdUntilCompletion(target))).join();
	}

	private static void inTransaction(Runnable work) {
		TransactionSynchronizationManager.initSynchronization();
		try {
			work.run();
		} finally {
			var synchronizations = TransactionSynchronizationManager.getSynchronizations();
			TransactionSynchronizationManager.clearSynchronization();
			synchronizations.forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
		}
	}
}
