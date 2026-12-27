package org.ctc.admin.service;

import java.time.Duration;
import org.ctc.domain.service.PngConverter;

/** Opens the converter's decode step to the browser tests. */
public final class PngConverterFixtures {

	private PngConverterFixtures() {
	}

	public static PngConverter decodingWith(String script, Duration deadline) {
		return new ChromiumPngConverter(script, deadline, deadline);
	}

	/** Keeps the deadlines of the application. */
	public static PngConverter decodingWith(String script) {
		return new ChromiumPngConverter(script, ChromiumPngConverter.DEADLINE, ChromiumPngConverter.REENCODE_DEADLINE);
	}
}
