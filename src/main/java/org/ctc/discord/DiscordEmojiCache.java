package org.ctc.discord;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class DiscordEmojiCache {

	private static final Duration TTL = Duration.ofMinutes(60);

	private volatile Map<String, String> tags = Map.of();
	private volatile Instant expiresAt = Instant.MIN;
	private final Clock clock;

	/** The last loaded tag, also after the cache expired, or {@code :name:} for an unknown emoji. */
	public String emojiFor(String shortName) {
		String tag = tags.get(shortName);
		return tag != null ? tag : ":" + shortName + ":";
	}

	/** Whether the emoji were loaded within the last hour. */
	public boolean isFresh() {
		return clock.instant().isBefore(expiresAt);
	}

	public int refresh(Map<String, String> shortNameToTag) {
		tags = Map.copyOf(shortNameToTag);
		expiresAt = clock.instant().plus(TTL);
		log.debug("Discord emoji cache refreshed with {} entries", shortNameToTag.size());
		return shortNameToTag.size();
	}
}
