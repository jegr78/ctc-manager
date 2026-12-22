package org.ctc.discord.service;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.ctc.domain.exception.BusinessRuleException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.Assert;

/**
 * Lets one transaction at a time send or edit the same Discord post. The lock is held until the
 * transaction has ended, so the next holder finds the committed row if it reads committed data.
 */
class DiscordPostTargetLocks {

	private final ConcurrentMap<String, ReentrantLock> locks = new ConcurrentHashMap<>();
	private final Duration maxWait;

	DiscordPostTargetLocks(Duration maxWait) {
		this.maxWait = maxWait;
	}

	/** Needs a transaction, whose completion releases the lock. */
	void holdUntilCompletion(String target) {
		Assert.state(TransactionSynchronizationManager.isSynchronizationActive(), "Sending a Discord post needs a transaction");
		var lock = locks.computeIfAbsent(target, key -> new ReentrantLock());
		if (!tryLock(lock)) {
			throw new BusinessRuleException("This post is still being sent. Reload the page before you try again.");
		}
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCompletion(int status) {
				lock.unlock();
			}
		});
	}

	private boolean tryLock(ReentrantLock lock) {
		try {
			return lock.tryLock(maxWait.toMillis(), TimeUnit.MILLISECONDS);
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			return false;
		}
	}
}
