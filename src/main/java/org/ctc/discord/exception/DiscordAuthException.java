package org.ctc.discord.exception;

public final class DiscordAuthException extends DiscordApiException {

	private final boolean missingAccess;

	public DiscordAuthException(String message, Throwable cause) {
		this(message, cause, false);
	}

	public DiscordAuthException(String message, Throwable cause, boolean missingAccess) {
		super(message, cause);
		this.missingAccess = missingAccess;
	}

	/** Whether Discord knows the bot but does not let it see the channel or server. */
	public boolean isMissingAccess() {
		return missingAccess;
	}

	@Override
	public Category category() {
		return Category.AUTH;
	}
}
