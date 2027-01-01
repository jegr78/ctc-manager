package org.ctc.discord.exception;

public final class DiscordNotFoundException extends DiscordApiException {

	private static final int UNKNOWN_MEMBER = 10007;
	private static final int UNKNOWN_MESSAGE = 10008;
	private static final int UNKNOWN_USER = 10013;

	private final int code;

	public DiscordNotFoundException(String message, Throwable cause) {
		this(message, cause, 0);
	}

	/** {@code code} is Discord's own error code, 0 without one. */
	public DiscordNotFoundException(String message, Throwable cause, int code) {
		super(message, cause);
		this.code = code;
	}

	/** Whether only the message is gone, while its webhook and channel still exist. */
	public boolean isUnknownMessage() {
		return code == UNKNOWN_MESSAGE;
	}

	/** Whether the person is not on the server or does not exist. */
	public boolean isUnknownMember() {
		return code == UNKNOWN_MEMBER || code == UNKNOWN_USER;
	}

	@Override
	public Category category() {
		return Category.NOT_FOUND;
	}
}
