package org.ctc.discord.exception;

import java.io.IOException;

public abstract sealed class DiscordApiException extends IOException
		permits DiscordTransientException,
				DiscordAuthException,
				DiscordMissingPermissionsException,
				DiscordNotFoundException,
				DiscordCategoryFullException,
				DiscordDisabledException {

	public enum Category {
		TRANSIENT,
		AUTH,
		MISSING_PERMISSIONS,
		NOT_FOUND,
		CATEGORY_FULL,
		DISABLED
	}

	/** {@code message} is shown to the admin as it is, so it never quotes Discord or a request URL. */
	protected DiscordApiException(String message, Throwable cause) {
		super(message, cause);
	}

	public abstract Category category();

	/** Whether Discord certainly did not carry out the request, so it can be sent again. */
	public boolean isConfirmedRejection() {
		return true;
	}
}
