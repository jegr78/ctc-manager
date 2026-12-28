package org.ctc.discord.dto;

import static org.springframework.util.StringUtils.hasText;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonIgnoreProperties(ignoreUnknown = true)
public record Webhook(
		String id,
		String name,
		String token,
		String url,
		@JsonProperty("channel_id") String channelId,
		@JsonProperty("application_id") String applicationId,
		Creator user) {

	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Creator(String id) {
	}

	public Webhook(String id, String name, String token, String url, String channelId) {
		this(id, name, token, url, channelId, null, null);
	}

	/** Whether this bot created the webhook. The application ID decides only when Discord names no creator. */
	public boolean belongsTo(String botUserId) {
		return botUserId != null && botUserId.equals(user != null ? user.id() : applicationId);
	}

	/** The address for posting, or null when Discord keeps it back, as it does for webhooks of other apps. */
	public String executableUrl() {
		if (hasText(url)) {
			return url;
		}
		return hasText(id) && hasText(token) ? "https://discord.com/api/webhooks/" + id + "/" + token : null;
	}

	@Override
	public String toString() {
		return "Webhook[opaque]";
	}
}
