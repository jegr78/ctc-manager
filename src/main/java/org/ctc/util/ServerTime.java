package org.ctc.util;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;

public final class ServerTime {

	private ServerTime() {}

	/** The current wall time in the JVM zone, which JPA auditing also uses for created and updated times. */
	public static LocalDateTime now(Clock clock) {
		return LocalDateTime.ofInstant(clock.instant(), ZoneId.systemDefault());
	}
}
