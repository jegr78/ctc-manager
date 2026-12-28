package org.ctc.discord.service;

import static org.springframework.util.StringUtils.hasText;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.PessimisticLockException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.discord.dto.DiscordConfigForm;
import org.ctc.discord.event.DiscordGlobalConfigSavedEvent;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.model.DiscordWebhookTarget;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.domain.exception.BusinessRuleException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@RequiredArgsConstructor
@Service
@Slf4j
public class DiscordGlobalConfigService {

	private final DiscordGlobalConfigRepository repo;
	private final ApplicationEventPublisher events;
	private final EntityManager entityManager;

	@Transactional
	public DiscordGlobalConfig getOrInitialize() {
		DiscordGlobalConfig existing = repo.findFirstByOrderByIdAsc();
		if (existing != null) {
			return existing;
		}
		log.warn("discord_global_config seed row missing — inserting empty defaults");
		DiscordGlobalConfig fresh = new DiscordGlobalConfig();
		return repo.save(fresh);
	}

	/** The configuration as stored now, also when this request already read an older state. */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public DiscordGlobalConfig current() {
		DiscordGlobalConfig config = getOrInitialize();
		entityManager.flush();
		entityManager.refresh(config);
		return config;
	}

	/** Stores one webhook, or returns {@code false} when the settings it depends on are no longer the expected ones. */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public boolean storeWebhook(DiscordWebhookTarget target, WebhookDestination expected, String url) {
		DiscordGlobalConfig current = lockCurrent();
		if (!WebhookDestination.of(current, target).equals(expected)) {
			return false;
		}
		target.setWebhookUrl(current, url);
		repo.save(current);
		log.info("Stored the {} webhook in discord_global_config (id={})", target, current.getId());
		return true;
	}

	/**
	 * Saves the whole page. A webhook field the admin left alone keeps what is stored by now, and one that
	 * both the admin and somebody else changed refuses the save once.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public DiscordGlobalConfig save(DiscordConfigForm form) {
		DiscordGlobalConfig current = lockCurrent();
		keepNewerWebhooks(form, current);
		current.setGuildId(nullSafe(form.getGuildId()));
		current.setAnnouncementWebhookUrl(nullSafe(form.getAnnouncementWebhookUrl()));
		current.setRaceResultsForumChannelId(nullSafe(form.getRaceResultsForumChannelId()));
		current.setStandingsForumChannelId(nullSafe(form.getStandingsForumChannelId()));
		current.setRaceResultsForumWebhookUrl(nullSafe(form.getRaceResultsForumWebhookUrl()));
		current.setStandingsForumWebhookUrl(nullSafe(form.getStandingsForumWebhookUrl()));
		current.setInfoGraphicsWebhookUrl(nullSafe(form.getInfoGraphicsWebhookUrl()));
		current.setVsEmojiName(nullSafe(form.getVsEmojiName()));
		current.setBotApplicationId(form.getBotApplicationId());
		current.setCurrentMatchCategoryId(nullSafe(form.getCurrentMatchCategoryId()));
		current.setMatchdayPairingsTemplate(blankToNull(form.getMatchdayPairingsTemplate()));
		current.setStewardsChannelId(nullSafe(form.getStewardsChannelId()));
		current.setIncidentStaffRoleIds(nullSafe(form.getIncidentStaffRoleIds()));
		current.setStewardsForumTagIds(nullSafe(form.getStewardsForumTagIds()));
		current.setSignupChannelId(blankToNull(form.getSignupChannelId()));
		DiscordGlobalConfig saved = repo.save(current);
		log.info("Updated discord_global_config (id={}, guildId={})", saved.getId(), saved.getGuildId());
		events.publishEvent(new DiscordGlobalConfigSavedEvent());
		return saved;
	}

	private DiscordGlobalConfig lockCurrent() {
		DiscordGlobalConfig config = getOrInitialize();
		try {
			entityManager.flush();
			entityManager.refresh(config, LockModeType.PESSIMISTIC_WRITE);
		} catch (LockTimeoutException | PessimisticLockException | PessimisticLockingFailureException _) {
			throw new BusinessRuleException("Another request is changing the Discord configuration. Try again.");
		}
		return config;
	}

	private static void keepNewerWebhooks(DiscordConfigForm form, DiscordGlobalConfig current) {
		for (DiscordWebhookTarget target : DiscordWebhookTarget.values()) {
			String stored = target.webhookUrl(current);
			String submitted = nullSafe(form.webhookUrl(target));
			if (!form.getLoadedWebhooks().containsKey(target.name()) || submitted.equals(stored) || form.showsWebhook(target, stored)) {
				continue;
			}
			if (!form.showsWebhook(target, submitted)) {
				form.rememberStoredWebhook(target, stored);
				throw new BusinessRuleException("The " + target.getLabel() + " webhook was changed after this page was loaded. Nothing was saved."
						+ " Save again to replace it with your entry, or reload the page to keep it.");
			}
			form.showWebhook(target, stored);
		}
	}

	private static String nullSafe(String value) {
		return value == null ? "" : value;
	}

	private static String blankToNull(String value) {
		return !hasText(value) ? null : value;
	}
}
