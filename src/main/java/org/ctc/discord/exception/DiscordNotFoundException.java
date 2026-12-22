package org.ctc.discord.exception;

public final class DiscordNotFoundException extends DiscordApiException {

	private final boolean unknownMessage;

	public DiscordNotFoundException(String message, Throwable cause) {
		this(message, cause, false);
	}

	public DiscordNotFoundException(String message, Throwable cause, boolean unknownMessage) {
		super(message, cause);
		this.unknownMessage = unknownMessage;
	}

	/** Whether only the message is gone, while its webhook and channel still exist. */
	public boolean isUnknownMessage() {
		return unknownMessage;
	}

	@Override
	public Category category() {
		return Category.NOT_FOUND;
	}
}
