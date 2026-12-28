package org.ctc.domain.model;

import java.net.IDN;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** Web addresses that an admin typed and that may become links on public pages. */
public final class WebAddress {

	public static final int MAX_LENGTH = 500;
	public static final Set<String> HTTP_OR_HTTPS = Set.of("http", "https");
	public static final Set<String> HTTPS = Set.of("https");

	private static final Pattern PARTS = Pattern.compile("(?i)(https?)://([^/?#:@]+)(:\\d{1,5})?([/?#].*)?");
	private static final Pattern HOST = Pattern.compile("[A-Za-z0-9_.-]+");

	/** Names the way out for {@link #hasAmbiguousHost}. */
	public static final String AMBIGUOUS_HOST = "Some programs read \u00DF, \u03C2 or an invisible joiner in the host name as another website. "
			+ "Enter the host in the form that starts with xn--.";

	private static final Pattern AMBIGUOUS = Pattern.compile("[\u00DF\u1E9E\u03C2\u200C\u200D]");

	private WebAddress() {
	}

	/**
	 * The address in ASCII; empty when the text is no plain address with a host, has user info or another scheme. Umlauts
	 * and underscores in the host and the characters [ ] | in the path are accepted like in a browser.
	 */
	public static Optional<String> parse(String text, Set<String> schemes) {
		if (text == null || text.length() > MAX_LENGTH) return Optional.empty();
		return strict(text, schemes).or(() -> lenient(text, schemes)).filter(address -> address.length() <= MAX_LENGTH);
	}

	/** Whether the host has a character that {@link IDN} turns into another host than browsers do. */
	public static boolean hasAmbiguousHost(String text) {
		if (text == null) return false;
		var parts = PARTS.matcher(text.strip());
		return parts.matches() && AMBIGUOUS.matcher(parts.group(2)).find();
	}

	private static Optional<String> strict(String text, Set<String> schemes) {
		try {
			var uri = new URI(text);
			if (uri.getScheme() == null || !schemes.contains(uri.getScheme().toLowerCase(Locale.ROOT))
					|| uri.getHost() == null || uri.getRawUserInfo() != null) return Optional.empty();
			return Optional.of(uri.toASCIIString());
		} catch (URISyntaxException invalid) {
			return Optional.empty();
		}
	}

	private static Optional<String> lenient(String text, Set<String> schemes) {
		var parts = PARTS.matcher(text);
		if (!parts.matches() || !schemes.contains(parts.group(1).toLowerCase(Locale.ROOT))) return Optional.empty();
		try {
			if (AMBIGUOUS.matcher(parts.group(2)).find()) return Optional.empty();
			String host = IDN.toASCII(parts.group(2));
			if (!HOST.matcher(host).matches() || host.startsWith(".") || host.contains("..")) return Optional.empty();
			String rest = parts.group(4) == null ? "" : parts.group(4).replace("[", "%5B").replace("]", "%5D").replace("|", "%7C");
			String origin = parts.group(1) + "://" + host + (parts.group(3) == null ? "" : parts.group(3));
			String placeholder = parts.group(1) + "://host";
			return strict(placeholder + rest, schemes).map(address -> origin + address.substring(placeholder.length()));
		} catch (IllegalArgumentException noHostName) {
			return Optional.empty();
		}
	}
}
