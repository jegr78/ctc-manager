package org.ctc.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.TimeZone;
import org.junit.jupiter.api.Test;

class ServerTimeTest {

	@Test
	void givenUtcClockAndBerlinServer_whenReadingTheTime_thenReturnBerlinWallTime() {
		// given
		var clock = Clock.fixed(Instant.parse("2026-07-01T18:00:00Z"), ZoneOffset.UTC);
		var original = TimeZone.getDefault();
		try {
			TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"));
			// when / then
			assertThat(ServerTime.now(clock)).as("18:00Z in summer").isEqualTo(LocalDateTime.of(2026, 7, 1, 20, 0));
		} finally {
			TimeZone.setDefault(original);
		}
	}
}
