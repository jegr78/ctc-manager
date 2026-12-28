package org.ctc.domain.model;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/** Web addresses that an admin typed and that may become links on public pages. */
public final class WebAddress {

	public static final int MAX_LENGTH = 500;
	public static final Set<String> HTTP_OR_HTTPS = Set.of("http", "https");
	public static final Set<String> HTTPS = Set.of("https");

	private WebAddress() {
	}

	/** The address in ASCII; empty when the text is no plain address with a host, has user info or another scheme. */
	public static Optional<String> parse(String text, Set<String> schemes) {
		if (text == null || text.length() > MAX_LENGTH) return Optional.empty();
		try {
			var uri = new URI(text);
			if (uri.getScheme() == null || !schemes.contains(uri.getScheme().toLowerCase(Locale.ROOT))
					|| uri.getHost() == null || uri.getRawUserInfo() != null) return Optional.empty();
			return Optional.of(uri.toASCIIString()).filter(address -> address.length() <= MAX_LENGTH);
		} catch (URISyntaxException invalid) {
			return Optional.empty();
		}
	}
}
