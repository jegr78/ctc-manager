package org.ctc.domain.exception;

import java.io.IOException;

/** The browser did not draw a graphic; the message is written for the admin. */
public class GraphicRenderException extends IOException {

	public GraphicRenderException(String message, Throwable cause) {
		super(message, cause);
	}
}
