package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import org.ctc.TestHelper;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.testsupport.ConcurrentAttempts;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@Tag("integration")
@ExtendWith(OutputCaptureExtension.class)
class DriverAccountServiceIT {

	@Autowired DriverAccountService accounts;
	@Autowired DriverMergeService merges;
	@Autowired DriverRepository drivers;
	@Autowired TestHelper helper;
	@Autowired TransactionTemplate tx;

	private final String account = "9" + ThreadLocalRandom.current().nextLong(10_000_000_000_000_000L, 99_999_999_999_999_999L);
	private Driver first;
	private Driver second;

	@BeforeEach
	void createDrivers() {
		String suffix = UUID.randomUUID().toString().substring(0, 6);
		first = helper.createDriver("Test_Da1_" + suffix, "Test First");
		second = helper.createDriver("Test_Da2_" + suffix, "Test Second");
	}

	@AfterEach
	void deleteDrivers() {
		drivers.findAllById(java.util.List.of(first.getId(), second.getId())).forEach(drivers::delete);
	}

	@Test
	void givenFreeAccount_whenLink_thenStoredAndRepeatable() {
		link(first, account);
		link(first, account);

		assertThat(stored(first).getDiscordUserId()).isEqualTo(account);
		assertThat(stored(first).toString()).as("no account in logs").doesNotContain(account);
	}

	@Test
	void givenNoSnowflake_whenLink_thenRefused() {
		assertThatThrownBy(() -> link(first, "Private")).isInstanceOf(BusinessRuleException.class)
				.hasMessage("Discord user ID of " + first.getPsnId() + " must have 17 to 20 digits");
	}

	@Test
	void givenAccountOfOtherDriver_whenLink_thenNamesHim() {
		link(first, account);

		assertThatThrownBy(() -> link(second, account)).isInstanceOf(BusinessRuleException.class)
				.hasMessage("This Discord account belongs to " + first.getPsnId());
	}

	@Test
	void givenDriverWithOtherAccount_whenLink_thenRefused() {
		link(first, account);

		assertThatThrownBy(() -> link(first, other())).isInstanceOf(BusinessRuleException.class)
				.hasMessage(first.getPsnId() + " has another Discord account. Change it on the driver page");
	}

	@Test
	void givenLinkedDriver_whenChange_thenReturnsThePreviousAccount() {
		assertThat(accounts.change(first.getId(), " " + account + " ", "")).isEmpty();
		assertThat(accounts.change(first.getId(), account, account)).as("nothing changed").isEmpty();

		assertThat(accounts.change(first.getId(), other(), account)).contains(account);
		assertThat(accounts.change(first.getId(), " ", other())).contains(other());

		assertThat(stored(first).getDiscordUserId()).isNull();
	}

	@Test
	void givenStaleShownAccount_whenChange_thenRefused() {
		link(first, account);

		assertThatThrownBy(() -> accounts.change(first.getId(), other(), null)).isInstanceOf(BusinessRuleException.class)
				.hasMessage("The Discord account of " + first.getPsnId() + " changed. Reload the page");
	}

	@Test
	void givenMark_whenLinkingTheDriver_thenTheMarkEnds() {
		accounts.markNotOnDiscord(first.getId(), true);
		assertThat(stored(first).isNotOnDiscord()).isTrue();

		link(first, account);

		assertThat(stored(first).isNotOnDiscord()).isFalse();
		assertThatThrownBy(() -> accounts.markNotOnDiscord(first.getId(), true)).isInstanceOf(BusinessRuleException.class)
				.hasMessage(first.getPsnId() + " has a Discord account");
	}

	@Test
	void givenTwoAdminsWithOneAccount_whenChangingAtTheSameTime_thenTheSecondIsRefusedWithoutLoggingTheAccount(CapturedOutput output) throws Exception {
		var refused = ConcurrentAttempts.second(tx, () -> accounts.change(first.getId(), account, null),
				() -> accounts.change(second.getId(), account, null));

		assertThat(refused).isInstanceOf(BusinessRuleException.class).hasMessage("This Discord account belongs to " + first.getPsnId());
		assertThat(output).doesNotContain(account);
		assertThat(stored(second).getDiscordUserId()).isNull();
	}

	@Test
	void givenDriverLoadedBeforeTheLink_whenSavingHisNickname_thenTheAccountStays() {
		var currentReads = new TransactionTemplate(tx.getTransactionManager());
		currentReads.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
		currentReads.executeWithoutResult(status -> {
			var stale = drivers.findById(first.getId()).orElseThrow();
			CompletableFuture.runAsync(() -> accounts.change(first.getId(), account, null)).join();
			stale.setNickname("Test Renamed");
		});

		assertThat(stored(first).getNickname()).isEqualTo("Test Renamed");
		assertThat(stored(first).getDiscordUserId()).isEqualTo(account);
	}

	@Test
	void givenTargetLinkedDuringTheMerge_whenMerging_thenRefusedAndBothStay() throws Exception {
		link(first, account);

		var refused = ConcurrentAttempts.second(tx, () -> accounts.change(second.getId(), other(), null),
				() -> merges.merge(first.getId(), second.getId()));

		assertThat(refused).isInstanceOf(BusinessRuleException.class).hasMessageStartingWith("Both drivers have a Discord account");
		assertThat(stored(first).getDiscordUserId()).isEqualTo(account);
		assertThat(stored(second).getDiscordUserId()).isEqualTo(other());
	}

	@Test
	void givenSourceWithAccount_whenMerge_thenTheTargetTakesItOver() {
		link(first, account);
		accounts.markNotOnDiscord(second.getId(), true);

		merges.merge(first.getId(), second.getId());

		assertThat(stored(second).getDiscordUserId()).isEqualTo(account);
		assertThat(stored(second).isNotOnDiscord()).isFalse();
	}

	@Test
	void givenSourceWithEarlierPsnId_whenMerge_thenTheTargetKeepsIt() {
		String earlier = first.getPsnId() + "_old";
		tx.executeWithoutResult(status -> drivers.findById(first.getId()).orElseThrow().addAlias(earlier));

		merges.merge(first.getId(), second.getId());

		assertThat(drivers.findByAliasIgnoreCase(earlier)).get().extracting(Driver::getId).isEqualTo(second.getId());
	}

	@Test
	void givenTwoAccounts_whenMerge_thenRefused() {
		link(first, account);
		link(second, other());
		String text = "Both drivers have a Discord account. Clear one on the driver page first";

		assertThatThrownBy(() -> merges.previewMerge(first.getId(), second.getId())).isInstanceOf(BusinessRuleException.class).hasMessage(text);
		assertThatThrownBy(() -> merges.merge(first.getId(), second.getId())).isInstanceOf(BusinessRuleException.class).hasMessage(text);
	}

	private void link(Driver driver, String userId) {
		tx.executeWithoutResult(status -> accounts.link(drivers.findById(driver.getId()).orElseThrow(), userId));
	}

	private Driver stored(Driver driver) {
		return drivers.findById(driver.getId()).orElseThrow();
	}

	private String other() {
		return "8" + account.substring(1);
	}
}
