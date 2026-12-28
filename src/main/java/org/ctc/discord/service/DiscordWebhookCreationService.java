package org.ctc.discord.service;

import static org.springframework.util.StringUtils.hasText;

import jakarta.persistence.PersistenceException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.ctc.discord.DiscordBotIdentityCache;
import org.ctc.discord.DiscordHostValidator;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.DiscordWebhookUrls;
import org.ctc.discord.dto.DiscordConfigForm;
import org.ctc.discord.dto.DiscordSnowflake;
import org.ctc.discord.dto.DiscordWebhookUrlValidator;
import org.ctc.discord.dto.Webhook;
import org.ctc.discord.exception.DiscordApiException;
import org.ctc.discord.exception.DiscordApiExceptionMapper;
import org.ctc.discord.exception.DiscordAuthException;
import org.ctc.discord.exception.DiscordMissingPermissionsException;
import org.ctc.discord.exception.DiscordNotFoundException;
import org.ctc.discord.exception.DiscordTransientException;
import org.ctc.discord.model.DiscordWebhookTarget;
import org.ctc.domain.exception.BusinessRuleException;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Creates the webhooks of the Discord configuration through the bot and stores their addresses. */
@Slf4j
@Service
@RequiredArgsConstructor
public class DiscordWebhookCreationService {

	public enum Outcome { CREATED, REUSED, UNCHANGED }

	private static final int MAX_URL_LENGTH = 500;
	private static final String CREATED_BUT_NOT_STORED =
			"The webhook exists in Discord, but could not be stored. Choose \"Create webhook\" again, the app then uses the existing one.";
	private static final String UNCONFIRMED =
			"Discord did not confirm the new webhook. Choose \"Create webhook\" again. If the webhook exists by then, the app uses it.";
	private static final String NO_MANAGE_WEBHOOKS =
			"The bot is missing the \"Manage Webhooks\" permission in this channel. Grant it to the bot role and try again.";
	private static final String NO_ACCESS =
			"The bot cannot see this channel. Check the channel ID and give the bot role \"View Channel\" there.";
	private static final String UNKNOWN_CHANNEL = "Discord does not know this channel ID. Copy the ID of the channel again.";

	private final DiscordGlobalConfigService configs;
	private final DiscordRestClient discord;
	private final DiscordBotIdentityCache botIdentity;
	private final DiscordHostValidator hosts;
	/** Makes a double click wait, so that it finds the webhook of the first one. */
	private final ReentrantLock oneAtATime = new ReentrantLock();
	@Setter(AccessLevel.PACKAGE)
	private Duration waitLimit = Duration.ofSeconds(20);

	/**
	 * Uses the bot's own webhook of the channel, or creates it, and stores its address in this one field.
	 * The form then shows the stored webhook and keeps everything else that was typed.
	 */
	@Transactional(propagation = Propagation.NEVER)
	public Outcome create(DiscordWebhookTarget target, DiscordConfigForm form, boolean replace) throws DiscordApiException {
		waitForOtherCreation();
		try {
			var outcome = createAlone(target, form, replace);
			form.clearTypedChannelId(target);
			return outcome;
		} finally {
			oneAtATime.unlock();
		}
	}

	private void waitForOtherCreation() {
		try {
			if (oneAtATime.tryLock(waitLimit.toMillis(), TimeUnit.MILLISECONDS)) {
				return;
			}
		} catch (InterruptedException _) {
			Thread.currentThread().interrupt();
		}
		throw new BusinessRuleException("Another \"Create webhook\" request is still running. Wait a moment, then try again.");
	}

	private Outcome createAlone(DiscordWebhookTarget target, DiscordConfigForm form, boolean replace) throws DiscordApiException {
		var stored = WebhookDestination.of(configs.current(), target);
		String channelId = requireChannelId(target, form, stored);
		requireNoUnsavedWebhook(target, form, stored);
		boolean storedIsShown = form.showsWebhook(target, stored.webhookUrl());
		if (hasText(stored.webhookUrl()) && storedIsShown && !replace) {
			throw new BusinessRuleException("The " + target.getLabel()
					+ " webhook is already set. Tick \"Replace the stored webhook\" to replace it.");
		}

		requireFittingChannel(target, stored.guildId(), channelId);
		String url = findOwnWebhook(channelId, stored.webhookUrl());
		if (DiscordWebhookUrls.sameWebhook(url, stored.webhookUrl())) {
			form.showWebhook(target, stored.webhookUrl());
			return Outcome.UNCHANGED;
		}
		if (hasText(stored.webhookUrl()) && !storedIsShown) {
			throw changedMeanwhile(target, form, stored.webhookUrl(), "");
		}
		var outcome = url == null ? Outcome.CREATED : Outcome.REUSED;
		if (url == null) {
			url = createWebhook(channelId);
		}
		store(target, form, stored, url);
		return outcome;
	}

	private static String requireChannelId(DiscordWebhookTarget target, DiscordConfigForm form, WebhookDestination stored) {
		requireSaved("Guild ID", stored.guildId(), form.getGuildId());
		if (target.isForum()) {
			requireSaved(target.getLabel() + " Channel ID", stored.channelId(), form.channelId(target));
			return stored.channelId();
		}
		String typed = form.channelId(target);
		if (!hasText(typed) || !typed.matches(DiscordSnowflake.PATTERN)) {
			throw new BusinessRuleException("Enter the channel ID for the " + target.getLabel() + " webhook. It has 17 to 20 digits.");
		}
		return typed;
	}

	private static void requireSaved(String setting, String stored, String shown) {
		if (!hasText(stored)) {
			throw new BusinessRuleException("The " + setting + " is not configured. Enter and save it first.");
		}
		if (!stored.equals(shown)) {
			throw new BusinessRuleException("The " + setting + " on this page differs from the saved one. Save it, or open Discord Config again.");
		}
	}

	private static void requireNoUnsavedWebhook(DiscordWebhookTarget target, DiscordConfigForm form, WebhookDestination stored) {
		String typed = form.webhookUrl(target);
		if (hasText(typed) && !typed.equals(stored.webhookUrl()) && !form.showsWebhook(target, typed)) {
			throw new BusinessRuleException("The " + target.getLabel()
					+ " Webhook URL on this page is not saved. Save or clear it before the app creates a webhook.");
		}
	}

	private void requireFittingChannel(DiscordWebhookTarget target, String guildId, String channelId) throws DiscordApiException {
		DiscordRestClient.AccessChannel channel;
		try {
			channel = discord.fetchAccessChannel(channelId);
		} catch (DiscordApiException e) {
			throw explain(e);
		}
		if (channel == null || channel.type() == null) {
			throw new DiscordTransientException(DiscordApiExceptionMapper.TRANSIENT_MESSAGE, null);
		}
		if (!guildId.equals(channel.guildId())) {
			throw new BusinessRuleException("This channel does not belong to the configured server.");
		}
		if (!target.accepts(channel.type())) {
			throw new BusinessRuleException("The channel of the " + target.getLabel() + " webhook must be "
					+ (target.isForum() ? "a forum channel." : "a text or announcement channel."));
		}
	}

	/** The stored webhook when it is one of the bot's own in the channel, else the first own one, or null. */
	private String findOwnWebhook(String channelId, String storedUrl) throws DiscordApiException {
		String botUserId = botIdentity.getBotUserId();
		try {
			List<String> own = discord.listWebhooks(channelId).stream()
					.filter(webhook -> DiscordChannelService.WEBHOOK_NAME.equals(webhook.name()) && webhook.belongsTo(botUserId))
					.map(Webhook::executableUrl)
					.filter(this::isStorable)
					.toList();
			return own.stream().filter(url -> DiscordWebhookUrls.sameWebhook(url, storedUrl)).findFirst()
					.orElse(own.isEmpty() ? null : own.getFirst());
		} catch (DiscordApiException e) {
			throw explain(e);
		}
	}

	private String createWebhook(String channelId) throws DiscordApiException {
		Webhook created;
		try {
			created = discord.createWebhook(channelId, DiscordChannelService.WEBHOOK_NAME, DiscordChannelService.WEBHOOK_AVATAR);
		} catch (DiscordTransientException e) {
			throw e.isConfirmedRejection() ? e : new DiscordTransientException(UNCONFIRMED, e);
		} catch (DiscordApiException e) {
			throw explain(e);
		}
		if (created == null || !isStorable(created.executableUrl())) {
			throw new DiscordTransientException(UNCONFIRMED, null);
		}
		return created.executableUrl();
	}

	private void store(DiscordWebhookTarget target, DiscordConfigForm form, WebhookDestination before, String url) {
		boolean written;
		try {
			written = configs.storeWebhook(target, before, url);
		} catch (BusinessRuleException | DataAccessException | PersistenceException | TransactionException e) {
			log.warn("The new {} webhook was not stored: {}", target, e.getClass().getSimpleName());
			throw new BusinessRuleException(CREATED_BUT_NOT_STORED);
		}
		if (!written) {
			throw changedMeanwhile(target, form, target.webhookUrl(configs.current()),
					" The bot's webhook exists in Discord and is used when you try again for the same channel.");
		}
		form.showWebhook(target, url);
	}

	private static BusinessRuleException changedMeanwhile(DiscordWebhookTarget target, DiscordConfigForm form, String storedUrl, String remoteState) {
		form.showWebhook(target, storedUrl);
		return new BusinessRuleException("The Discord configuration was changed in the meantime, so nothing was stored. The page shows the current "
				+ target.getLabel() + " webhook. Check it before you try again." + remoteState);
	}

	private boolean isStorable(String url) {
		return hasText(url) && url.length() <= MAX_URL_LENGTH && new DiscordWebhookUrlValidator(hosts).isValid(url, null);
	}

	private static DiscordApiException explain(DiscordApiException e) {
		return switch (e) {
			case DiscordMissingPermissionsException _ -> new DiscordMissingPermissionsException(NO_MANAGE_WEBHOOKS, e);
			case DiscordAuthException auth when auth.isMissingAccess() -> new DiscordMissingPermissionsException(NO_ACCESS, e);
			case DiscordNotFoundException _ -> new DiscordNotFoundException(UNKNOWN_CHANNEL, e);
			default -> e;
		};
	}
}
