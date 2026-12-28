package org.ctc.domain.exception;

import java.util.HashMap;
import java.util.Map;

/** Refused values of a recorded incident, with one message per field. */
public class RecordedIncidentException extends BusinessRuleException {

	private static final long serialVersionUID = 1L;

	private final HashMap<String, String> errors;

	public RecordedIncidentException(Map<String, String> errors) {
		super(String.join(" ", errors.values()));
		this.errors = new HashMap<>(errors);
	}

	public Map<String, String> getErrors() {
		return Map.copyOf(errors);
	}
}
