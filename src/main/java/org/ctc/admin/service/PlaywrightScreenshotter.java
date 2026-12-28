package org.ctc.admin.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.function.Function;
import org.springframework.stereotype.Component;

@Component
public class PlaywrightScreenshotter implements Function<String, byte[]> {

	@Override
	public byte[] apply(String html) {
		try {
			return SandboxedHtmlRenderer.png(html, 1920, 1080, false);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
