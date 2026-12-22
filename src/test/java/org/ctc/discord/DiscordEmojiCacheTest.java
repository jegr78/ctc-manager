package org.ctc.discord;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DiscordEmojiCacheTest {

	private static final Instant T0 = Instant.parse("2026-05-21T10:00:00Z");

	@Test
	void givenRefreshedCache_whenEmojiForKnownShortName_thenReturnsLongForm() {
		// given
		DiscordEmojiCache cache = new DiscordEmojiCache(Clock.fixed(T0, ZoneOffset.UTC));
		cache.refresh(Map.of("flag_de", "<:flag_de:123456789012345678>"));

		// when
		String actual = cache.emojiFor("flag_de");

		// then
		assertThat(actual).isEqualTo("<:flag_de:123456789012345678>");
	}

	@Test
	void givenCacheMiss_whenEmojiForUnknown_thenReturnsFallbackLiteral() {
		// given
		DiscordEmojiCache cache = new DiscordEmojiCache(Clock.fixed(T0, ZoneOffset.UTC));

		// when — never refreshed, lookup unknown
		String actual = cache.emojiFor("trophy");

		// then
		assertThat(actual).isEqualTo(":trophy:");
	}

	@Test
	void givenOneHourPassed_whenEmojiFor_thenKeepTheTagAndAskForAReload() {
		// given
		MutableClock clock = new MutableClock(T0);
		DiscordEmojiCache cache = new DiscordEmojiCache(clock);
		assertThat(cache.isFresh()).as("never loaded").isFalse();
		cache.refresh(Map.of("flag_de", "<:flag_de:123>"));

		// when / then
		clock.set(T0.plusSeconds(60L * 60L - 1));
		assertThat(cache.isFresh()).as("within the hour").isTrue();
		clock.set(T0.plusSeconds(60L * 60L));
		assertThat(cache.isFresh()).as("after one hour").isFalse();
		assertThat(cache.emojiFor("flag_de")).as("the old tag still works in Discord").isEqualTo("<:flag_de:123>");
	}

	@Test
	void givenRefresh_whenCalled_thenReturnsEntryCountAndReplacesMap() {
		// given
		DiscordEmojiCache cache = new DiscordEmojiCache(Clock.fixed(T0, ZoneOffset.UTC));
		cache.refresh(Map.of("a", "<:a:1>", "b", "<:b:2>"));

		// when — second refresh replaces all entries
		int count = cache.refresh(Map.of("c", "<:c:3>"));

		// then
		assertThat(count).isEqualTo(1);
		assertThat(cache.emojiFor("a")).isEqualTo(":a:"); // removed by refresh
		assertThat(cache.emojiFor("c")).isEqualTo("<:c:3>");
	}

	private static final class MutableClock extends Clock {
		private Instant now;

		MutableClock(Instant initial) {
			this.now = initial;
		}

		void set(Instant next) {
			this.now = next;
		}

		@Override
		public Instant instant() {
			return now;
		}

		@Override
		public java.time.ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(java.time.ZoneId zone) {
			return this;
		}
	}
}
