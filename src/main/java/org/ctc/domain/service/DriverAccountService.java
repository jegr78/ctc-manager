package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.repository.DriverRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Links drivers to Discord accounts. An account belongs to one driver, and its ID never reaches a log or a message. */
@Slf4j
@Service
@RequiredArgsConstructor
public class DriverAccountService {

	private static final long WAIT_SECONDS = 10;

	private final DriverRepository drivers;
	private final EntityManager entityManager;
	/** One link at a time, because the database would log the account when two claim it together. */
	private final ReentrantLock linking = new ReentrantLock();

	/** Links a driver without an account in the transaction of the caller; the account he has already is fine. */
	@Transactional(propagation = Propagation.MANDATORY)
	public void link(Driver driver, String userId) {
		String account = valid(driver, userId);
		lock(driver);
		if (account.equals(driver.getDiscordUserId())) return;
		if (driver.getDiscordUserId() != null) {
			throw new BusinessRuleException(driver.getPsnId() + " has another Discord account. Change it on the driver page");
		}
		store(driver, account);
	}

	/**
	 * Sets, changes or clears the account.
	 *
	 * @param userId      the new account, blank for none
	 * @param shownUserId the account the page showed, blank for none
	 * @return the account the driver had before, if he lost it
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public Optional<String> change(UUID driverId, String userId, String shownUserId) {
		var driver = find(driverId);
		lock(driver);
		String previous = driver.getDiscordUserId();
		if (!Objects.equals(previous, blankToNull(shownUserId))) {
			throw new BusinessRuleException("The Discord account of " + driver.getPsnId() + " changed. Reload the page");
		}
		String account = blankToNull(userId) == null ? null : valid(driver, userId);
		if (Objects.equals(previous, account)) return Optional.empty();
		store(driver, account);
		return Optional.ofNullable(previous);
	}

	/** Remembers that the driver has no Discord account, or forgets it. */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public void markNotOnDiscord(UUID driverId, boolean marked) {
		var driver = find(driverId);
		lock(driver);
		if (marked && driver.getDiscordUserId() != null) throw new BusinessRuleException(driver.getPsnId() + " has a Discord account");
		driver.setNotOnDiscord(marked);
	}

	private void store(Driver driver, String account) {
		if (account != null) {
			drivers.findByDiscordUserId(account).ifPresent(owner -> {
				throw new BusinessRuleException("This Discord account belongs to " + owner.getPsnId());
			});
			driver.setNotOnDiscord(false);
		}
		driver.setDiscordUserId(account);
		try {
			drivers.saveAndFlush(driver);
		} catch (DataIntegrityViolationException taken) {
			throw new BusinessRuleException("This Discord account belongs to another driver");
		}
		log.info("Driver {} {} a Discord account", driver.getId(), account == null ? "no longer has" : "has");
	}

	/** Refuses a merge of two drivers with an account each. */
	static void requireOneAccount(Driver source, Driver target) {
		if (source.getDiscordUserId() != null && target.getDiscordUserId() != null) {
			throw new BusinessRuleException("Both drivers have a Discord account. Clear one on the driver page first");
		}
	}

	/** Keeps the accounts of both drivers as they are until the transaction of the caller ends, and checks them. */
	@Transactional(propagation = Propagation.MANDATORY)
	public void lockForMerge(Driver source, Driver target) {
		lockLinking();
		entityManager.flush();
		// A refresh would load the aliases of the source, and its removal would then delete them.
		source.setDiscordUserId(drivers.findDiscordUserIdById(source.getId()));
		target.setDiscordUserId(drivers.findDiscordUserIdById(target.getId()));
		requireOneAccount(source, target);
	}

	/** Gives the account of the source, if it has one, to the target after {@link #lockForMerge}. */
	@Transactional(propagation = Propagation.MANDATORY)
	public void moveAccount(Driver source, Driver target) {
		String account = source.getDiscordUserId();
		if (account == null) return;
		source.setDiscordUserId(null);
		drivers.saveAndFlush(source);
		store(target, account);
	}

	private Driver find(UUID driverId) {
		return drivers.findById(driverId).orElseThrow(() -> new EntityNotFoundException("Driver", driverId));
	}

	private void lock(Driver driver) {
		lockLinking();
		entityManager.flush();
		entityManager.refresh(driver, LockModeType.PESSIMISTIC_WRITE);
	}

	private void lockLinking() {
		try {
			if (!linking.tryLock(WAIT_SECONDS, TimeUnit.SECONDS)) throw new BusinessRuleException("Another Discord account is being linked. Try again");
		} catch (InterruptedException stopped) {
			Thread.currentThread().interrupt();
			throw new BusinessRuleException("Another Discord account is being linked. Try again");
		}
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCompletion(int status) {
				linking.unlock();
			}
		});
	}

	private static String valid(Driver driver, String userId) {
		String account = blankToNull(userId);
		if (!SignupText.isDiscordId(account)) {
			throw new BusinessRuleException("Discord user ID of " + driver.getPsnId() + " must have 17 to 20 digits");
		}
		return account;
	}

	private static String blankToNull(String value) {
		return value == null || value.isBlank() ? null : value.strip();
	}
}
