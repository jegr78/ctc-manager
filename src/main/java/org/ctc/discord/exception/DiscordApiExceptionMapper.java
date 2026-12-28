package org.ctc.discord.exception;

import static org.springframework.util.StringUtils.hasText;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import java.io.IOException;
import org.ctc.domain.exception.GraphicRenderException;
import org.ctc.integration.ExternalIntegrationDisabledException;
import org.springframework.web.client.RestClientResponseException;

public final class DiscordApiExceptionMapper {

	public static final String DISABLED_MESSAGE = ExternalIntegrationDisabledException.MESSAGE;
	public static final String TRANSIENT_MESSAGE = "Discord connection problem — retry";
	public static final String REJECTED_MESSAGE = "Discord rejected the request — check its content before you retry";
	public static final String UNCONFIRMED_CREATION_MESSAGE =
			"Discord may have accepted this. Check Discord for the new message or channel before you retry.";
	public static final String AUTH_MESSAGE = "Discord authentication problem — check bot token";
	public static final String MISSING_PERMISSIONS_MESSAGE =
			"Discord bot is missing one or more permissions in the guild or target category."
					+ " Check the bot role's permissions (not the token); in Community-mode guilds the"
					+ " bot role must sit above auto-generated onboarding roles and explicitly hold every"
					+ " permission referenced in channel PermissionOverwrites.";
	public static final String AUDIT_MISMATCH_MESSAGE =
			"Channel permission audit failed - an unexpected role had View permission.";
	public static final String AUDIT_FAIL_MESSAGE =
			AUDIT_MISMATCH_MESSAGE + " Channel was deleted; verify Discord server-role setup and retry.";
	public static final String NOT_FOUND_MESSAGE = "Discord resource not found — verify guild/channel/webhook ID";
	public static final String CATEGORY_FULL_MESSAGE =
			"The Discord category is full (50 channels). Choose or create another category.";
	public static final String SERVER_FULL_MESSAGE =
			"The Discord server has reached its limit of 500 channels. Delete channels you no longer need.";

	public static final String WEBHOOK_LIMIT_MESSAGE =
			"The channel has reached Discord's limit of 15 webhooks. Delete one you no longer need in the channel settings.";

	public static final String SERVER_WEBHOOK_LIMIT_MESSAGE =
			"The Discord server has reached its limit of 1000 webhooks. Delete webhooks you no longer need in the server settings.";
	public static final String TWO_FACTOR_MESSAGE =
			"The Discord server requires two-factor authentication for this. Switch it on for the Discord account that owns the bot.";

	private static final int SERVER_WEBHOOK_LIMIT_CODE = 30058;
	private static final int TWO_FACTOR_CODE = 60003;
	private static final int WEBHOOK_LIMIT_CODE = 30007;
	private static final int MISSING_ACCESS_CODE = 50001;
	private static final int SERVER_FULL_CODE = 30013;
	private static final String CATEGORY_FULL_ERROR = "CHANNEL_PARENT_MAX_CHANNELS";
	private static final int MISSING_PERMISSIONS_CODE = 50013;
	private static final int UNKNOWN_MESSAGE_CODE = 10008;
	private static final ObjectMapper JSON = new ObjectMapper();

	private DiscordApiExceptionMapper() {
	}

	public static DiscordApiException from(RestClientResponseException e) {
		int status = e.getStatusCode().value();
		return switch (status) {
			case 401 -> new DiscordAuthException(AUTH_MESSAGE, e);
			case 403 -> from403(e);
			case 404 -> new DiscordNotFoundException(NOT_FOUND_MESSAGE, e,
					Integer.valueOf(UNKNOWN_MESSAGE_CODE).equals(parseDiscordErrorCode(e.getResponseBodyAsString())));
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
		if (e instanceof GraphicRenderException) {
			return new DiscordTransientException(e.getMessage(), e);
		}
		return new DiscordTransientException(TRANSIENT_MESSAGE, e);
	}

	/** For an answer without a readable body: the request may have been carried out. The cause keeps no body text, which can hold tokens. */
	public static DiscordTransientException fromUnreadableAnswer(RuntimeException e) {
		return new DiscordTransientException(TRANSIENT_MESSAGE,
				new IOException("Unreadable Discord answer: " + e.getClass().getSimpleName()));
	}

	/** Tells the admin to look before repeating a creation whose outcome is unknown; a confirmed rejection stays as it is. */
	public static DiscordTransientException fromCreation(DiscordTransientException e) {
		return e.isConfirmedRejection() ? e : new DiscordTransientException(UNCONFIRMED_CREATION_MESSAGE, e);
	}

	private static DiscordApiException from403(RestClientResponseException e) {
		Integer code = parseDiscordErrorCode(e.getResponseBodyAsString());
		if (code != null && code == MISSING_PERMISSIONS_CODE) {
			return new DiscordMissingPermissionsException(MISSING_PERMISSIONS_MESSAGE, e);
		}
		if (code != null && code == TWO_FACTOR_CODE) {
			return new DiscordAuthException(TWO_FACTOR_MESSAGE, e);
		}
		return new DiscordAuthException(AUTH_MESSAGE, e, code != null && code == MISSING_ACCESS_CODE);
	}

	private static DiscordApiException from400(RestClientResponseException e) {
		JsonNode body = parseBody(e.getResponseBodyAsString());
		if (body.path("errors").findValuesAsText("code").contains(CATEGORY_FULL_ERROR)) {
			return new DiscordCategoryFullException(CATEGORY_FULL_MESSAGE, e);
		}
		if (body.path("code").asInt() == SERVER_FULL_CODE) {
			return new DiscordTransientException(SERVER_FULL_MESSAGE, e, true);
		}
		if (body.path("code").asInt() == WEBHOOK_LIMIT_CODE) {
			return new DiscordTransientException(WEBHOOK_LIMIT_MESSAGE, e, true);
		}
		if (body.path("code").asInt() == SERVER_WEBHOOK_LIMIT_CODE) {
			return new DiscordTransientException(SERVER_WEBHOOK_LIMIT_MESSAGE, e, true);
		}
		return new DiscordTransientException(REJECTED_MESSAGE, e, true);
	}

	private static Integer parseDiscordErrorCode(String body) {
		JsonNode code = parseBody(body).path("code");
		return code.isInt() ? code.asInt() : null;
	}

	private static JsonNode parseBody(String body) {
		if (hasText(body)) {
			try {
				return JSON.readTree(body);
			} catch (IOException _) {
				// no JSON body — caller treats as no-code
			}
		}
		return MissingNode.getInstance();
	}
}
