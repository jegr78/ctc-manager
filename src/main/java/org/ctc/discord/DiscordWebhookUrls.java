package org.ctc.discord;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

public final class DiscordWebhookUrls {

	private static final Pattern TOKEN = Pattern.compile("(/webhooks/[^/?#\\s]+/)[^/?#\\s]+", Pattern.CASE_INSENSITIVE);
	private static final Pattern ID_AND_TOKEN = Pattern.compile("/webhooks/(\\d+/[^/?#\\s]+)");

	private DiscordWebhookUrls() {
	}

	/** Replaces the executable token of a webhook URL with {@code ***}, keeping host, version and id. */
	public static String redact(String url) {
		return url == null ? null : TOKEN.matcher(url).replaceAll("$1***");
	}

	/** Whether both URLs post through the same webhook, whatever host, API version or query they use. */
	public static boolean sameWebhook(String first, String second) {
		if (first == null || second == null) {
			return false;
		}
		var one = ID_AND_TOKEN.matcher(first);
		var other = ID_AND_TOKEN.matcher(second);
		return one.find() && other.find() && one.group(1).equals(other.group(1));
	}

	/** Lets a page say which stored webhook it showed without repeating the token; null counts as empty. */
	public static String fingerprint(String url) {
		try {
			var digest = MessageDigest.getInstance("SHA-256");
			return HexFormat.of().formatHex(digest.digest((url == null ? "" : url).getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
