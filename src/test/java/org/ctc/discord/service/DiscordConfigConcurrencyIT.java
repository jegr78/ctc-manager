package org.ctc.discord.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.ctc.TestHelper;
import org.ctc.discord.dto.DiscordConfigForm;
import org.ctc.discord.model.DiscordWebhookTarget;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@Tag("integration")
class DiscordConfigConcurrencyIT {

	private static final String URL = "https://discord.com/api/webhooks/400000000000000005/Synthetic-token";
	private static final String OTHER_URL = "https://discord.com/api/webhooks/500000000000000006/Other-token";

	@Autowired
	JdbcTemplate jdbc;
	@Autowired
	private DiscordGlobalConfigService service;
	@Autowired
	private DiscordGlobalConfigRepository configs;
	@Autowired
	private TestHelper helper;
	@Autowired
	private PlatformTransactionManager transactionManager;

	@BeforeEach
	void setUp() {
		service.getOrInitialize();
		helper.resetDiscordConfig();
	}

	@AfterEach
	void tearDown() {
		helper.resetDiscordConfig();
	}

	@Test
	void givenOpenChangeOfAnotherAdmin_whenSaving_thenItWaitsAndKeepsTheirWebhook() throws Exception {
		// given
		var form = loadedForm();
		form.setVsEmojiName("Saved");

		// when
		whileAnotherAdminStores(OTHER_URL, () -> service.save(form));

		// then
		assertThat(webhook()).isEqualTo(OTHER_URL);
		assertThat(configs.findFirstByOrderByIdAsc().getVsEmojiName()).isEqualTo("Saved");
	}

	@Test
	void givenOpenChangeOfTheSameWebhook_whenStoringAWebhook_thenItWaitsAndIsRefused() throws Exception {
		// given
		var before = WebhookDestination.of(configs.findFirstByOrderByIdAsc(), DiscordWebhookTarget.ANNOUNCEMENT);

		// when
		var written = whileAnotherAdminStores(OTHER_URL, () -> service.storeWebhook(DiscordWebhookTarget.ANNOUNCEMENT, before, URL));

		// then
		assertThat(written).isEqualTo(false);
		assertThat(webhook()).isEqualTo(OTHER_URL);
	}

	@Test
	void givenOpenChangeOfAnotherSetting_whenStoringAWebhook_thenBothAreKept() throws Exception {
		// given
		var before = WebhookDestination.of(configs.findFirstByOrderByIdAsc(), DiscordWebhookTarget.STANDINGS_FORUM);

		// when
		var written = whileAnotherAdminStores(OTHER_URL, () -> service.storeWebhook(DiscordWebhookTarget.STANDINGS_FORUM, before, URL));

		// then
		assertThat(written).isEqualTo(true);
		assertThat(webhook()).isEqualTo(OTHER_URL);
		assertThat(configs.findFirstByOrderByIdAsc().getStandingsForumWebhookUrl()).isEqualTo(URL);
	}

	@Test
	void givenLockThatIsNotReleased_whenSaving_thenAnotherRequestIsNamed() throws Exception {
		// given
		var form = loadedForm();
		var held = new CountDownLatch(1);
		var release = new CountDownLatch(1);

		// when / then
		try (var worker = Executors.newVirtualThreadPerTaskExecutor()) {
			var open = worker.submit(() -> { holdLock(OTHER_URL, held, release); return null; });
			try {
				assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
				assertThatThrownBy(() -> readCommitted().executeWithoutResult(status -> {
					shortenLockWait();
					try {
						service.save(form);
					} finally {
						restoreLockWait();
					}
				})).isInstanceOf(BusinessRuleException.class).hasMessageContaining("Another request is changing the Discord configuration");
			} finally {
				release.countDown();
			}
			open.get(10, TimeUnit.SECONDS);
		}
	}

	void shortenLockWait() {
		jdbc.execute("SET LOCK_TIMEOUT 250");
	}

	void restoreLockWait() {
		jdbc.execute("SET LOCK_TIMEOUT 2000");
	}

	private Object whileAnotherAdminStores(String url, Callable<?> change) throws Exception {
		var held = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
			var open = workers.submit(() -> { holdLock(url, held, release); return null; });
			try {
				assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
				var waiting = workers.submit(change);
				assertThatThrownBy(() -> waiting.get(500, TimeUnit.MILLISECONDS)).as("the change waits for the row").isInstanceOf(TimeoutException.class);
				release.countDown();
				open.get(10, TimeUnit.SECONDS);
				return waiting.get(10, TimeUnit.SECONDS);
			} finally {
				release.countDown();
			}
		}
	}

	private void holdLock(String url, CountDownLatch held, CountDownLatch release) {
		readCommitted().executeWithoutResult(status -> {
			jdbc.update("UPDATE discord_global_config SET announcement_webhook_url = ?", url);
			held.countDown();
			try {
				if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("The test never released the lock");
			} catch (InterruptedException e) {
				throw new IllegalStateException(e);
			}
		});
	}

	private TransactionTemplate readCommitted() {
		var template = new TransactionTemplate(transactionManager);
		template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
		return template;
	}

	private DiscordConfigForm loadedForm() {
		var form = new DiscordConfigForm();
		var config = configs.findFirstByOrderByIdAsc();
		for (var target : DiscordWebhookTarget.values()) form.showWebhook(target, target.webhookUrl(config));
		return form;
	}

	private String webhook() {
		return configs.findFirstByOrderByIdAsc().getAnnouncementWebhookUrl();
	}
}
