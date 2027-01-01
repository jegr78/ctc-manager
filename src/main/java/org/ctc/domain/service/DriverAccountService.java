package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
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

/** Links drivers to Discord accounts. An account belongs to one driver, and its ID never reaches a log or a message. */
@Slf4j
@Service
@RequiredArgsConstructor
public class DriverAccountService {

	private final DriverRepository drivers;
	private final EntityManager entityManager;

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

	private Driver find(UUID driverId) {
		return drivers.findById(driverId).orElseThrow(() -> new EntityNotFoundException("Driver", driverId));
	}

	private void lock(Driver driver) {
		entityManager.flush();
		entityManager.refresh(driver, LockModeType.PESSIMISTIC_WRITE);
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
