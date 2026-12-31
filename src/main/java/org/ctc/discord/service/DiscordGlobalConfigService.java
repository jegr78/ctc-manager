package org.ctc.discord.service;

import static org.springframework.util.StringUtils.hasText;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.PessimisticLockException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.Set;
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
	 * Saves the whole page and returns the webhooks that were stored since it was loaded and therefore kept.
	 * The save is refused once when the admin changed such a webhook too, or when it belongs to another channel or server.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public Set<DiscordWebhookTarget> save(DiscordConfigForm form) {
		DiscordGlobalConfig current = lockCurrent();
		var kept = keepNewerWebhooks(form, current);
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
		current.setTeamManagerRoleId(blankToNull(form.getTeamManagerRoleId()));
		DiscordGlobalConfig saved = repo.save(current);
		log.info("Updated discord_global_config (id={}, guildId={})", saved.getId(), saved.getGuildId());
		events.publishEvent(new DiscordGlobalConfigSavedEvent());
		return kept;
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

	private static Set<DiscordWebhookTarget> keepNewerWebhooks(DiscordConfigForm form, DiscordGlobalConfig current) {
		var kept = EnumSet.noneOf(DiscordWebhookTarget.class);
		var conflicts = new ArrayList<String>();
		for (DiscordWebhookTarget target : DiscordWebhookTarget.values()) {
			String stored = target.webhookUrl(current);
			String submitted = nullSafe(form.webhookUrl(target));
			if (submitted.equals(stored) || form.showsWebhook(target, stored) || stored.isEmpty() && !form.knowsWebhook(target)) {
				continue;
			}
			boolean untouched = form.showsWebhook(target, submitted);
			if (untouched && sameDestination(target, form, current)) {
				kept.add(target);
				continue;
			}
			conflicts.add(target.getLabel());
			if (untouched) {
				form.showWebhook(target, stored);
			} else {
				form.rememberStoredWebhook(target, stored);
			}
		}
		if (!conflicts.isEmpty()) {
			throw new BusinessRuleException("Nothing was saved, because these webhooks were changed after this page was loaded: "
					+ String.join(", ", conflicts) + ". Check the webhook URLs, the channel IDs and the Guild ID on this page and save again,"
					+ " or open Discord Config again to see what is stored.");
		}
		kept.forEach(target -> form.showWebhook(target, target.webhookUrl(current)));
		return kept;
	}

	private static boolean sameDestination(DiscordWebhookTarget target, DiscordConfigForm form, DiscordGlobalConfig current) {
		return nullSafe(form.getGuildId()).equals(nullSafe(current.getGuildId()))
				&& (!target.isForum() || nullSafe(form.channelId(target)).equals(target.savedChannelId(current)));
	}

	private static String nullSafe(String value) {
		return value == null ? "" : value;
	}

	private static String blankToNull(String value) {
		return !hasText(value) ? null : value;
	}
}
