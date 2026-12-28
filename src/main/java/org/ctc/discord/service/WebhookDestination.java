package org.ctc.discord.service;

import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.model.DiscordWebhookTarget;

/** The stored settings one webhook depends on; {@code channelId} is empty for a target without a saved channel. */
record WebhookDestination(String guildId, String channelId, String webhookUrl) {

	static WebhookDestination of(DiscordGlobalConfig config, DiscordWebhookTarget target) {
		return new WebhookDestination(config.getGuildId() == null ? "" : config.getGuildId(),
				target.savedChannelId(config), target.webhookUrl(config));
	}

	@Override
	public String toString() {
		return "WebhookDestination[opaque]";
	}
}
