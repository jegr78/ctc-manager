package org.ctc.discord.exception;

import static org.springframework.util.StringUtils.hasText;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import org.ctc.integration.ExternalIntegrationDisabledException;
import org.springframework.web.client.RestClientResponseException;

public final class DiscordApiExceptionMapper {

	public static final String DISABLED_MESSAGE = ExternalIntegrationDisabledException.MESSAGE;
	public static final String TRANSIENT_MESSAGE = "Discord connection problem — retry";
	public static final String REJECTED_MESSAGE = "Discord rejected the request — check its content before you retry";
	public static final String AUTH_MESSAGE = "Discord authentication problem — check bot token";
	public static final String MISSING_PERMISSIONS_MESSAGE =
			"Discord bot is missing one or more permissions in the guild or target category."
					+ " Check the bot role's permissions (not the token); in Community-mode guilds the"
					+ " bot role must sit above auto-generated onboarding roles and explicitly hold every"
					+ " permission referenced in channel PermissionOverwrites.";
	public static final String AUDIT_FAIL_MESSAGE =
			"Channel permission audit failed - an unexpected role had View permission."
					+ " Channel was deleted; verify Discord server-role setup and retry.";
	public static final String NOT_FOUND_MESSAGE = "Discord resource not found — verify guild/channel/webhook ID";
	public static final String CATEGORY_FULL_MESSAGE =
			"Discord archive category is full (50 channels). Create a new archive category.";

	private static final int CATEGORY_FULL_CODE = 30013;
	private static final int MISSING_PERMISSIONS_CODE = 50013;
	private static final ObjectMapper JSON = new ObjectMapper();

	private DiscordApiExceptionMapper() {
	}

	public static DiscordApiException from(RestClientResponseException e) {
		int status = e.getStatusCode().value();
		return switch (status) {
			case 401 -> new DiscordAuthException(AUTH_MESSAGE, e);
			case 403 -> from403(e);
			case 404 -> new DiscordNotFoundException(NOT_FOUND_MESSAGE, e);
            case 429 -> new DiscordTransientException(TRANSIENT_MESSAGE, e, true);
			case 400 -> from400(e);
			default -> status >= 400 && status < 500 && status != 408
					? new DiscordTransientException(REJECTED_MESSAGE, e, true)
					: new DiscordTransientException(TRANSIENT_MESSAGE, e);
		};
	}

	public static DiscordApiException from(IOException e) {
		if (e instanceof DiscordApiException dae) {
			return dae;
		}
		return new DiscordTransientException(TRANSIENT_MESSAGE, e);
	}

	/** A confirmed rejection names its own reason, any other failure may be a connection problem. */
	public static String transientMessage(DiscordApiException failure) {
		return failure.isConfirmedRejection() ? failure.getMessage() : TRANSIENT_MESSAGE;
	}

	private static DiscordApiException from403(RestClientResponseException e) {
		Integer code = parseDiscordErrorCode(e.getResponseBodyAsString());
		if (code != null && code == MISSING_PERMISSIONS_CODE) {
			return new DiscordMissingPermissionsException(MISSING_PERMISSIONS_MESSAGE, e);
		}
		return new DiscordAuthException(AUTH_MESSAGE, e);
	}

	private static DiscordApiException from400(RestClientResponseException e) {
		Integer code = parseDiscordErrorCode(e.getResponseBodyAsString());
		if (code != null && code == CATEGORY_FULL_CODE) {
			return new DiscordCategoryFullException(CATEGORY_FULL_MESSAGE, e);
		}
		return new DiscordTransientException(REJECTED_MESSAGE, e, true);
	}

	private static Integer parseDiscordErrorCode(String body) {
		if (!hasText(body)) {
			return null;
		}
		try {
			JsonNode root = JSON.readTree(body);
			JsonNode codeNode = root.get("code");
			if (codeNode != null && codeNode.isInt()) {
				return codeNode.asInt();
			}
		} catch (IOException _) {
			// no JSON body — caller treats as no-code
		}
		return null;
	}
}
