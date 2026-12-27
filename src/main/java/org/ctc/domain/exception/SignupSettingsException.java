package org.ctc.domain.exception;

import lombok.Getter;

/** A rejected signup setting of a season, with the form field it belongs to. */
@Getter
public class SignupSettingsException extends BusinessRuleException {

    private final String field;

    public SignupSettingsException(String field, String message) {
        super(message);
        this.field = field;
    }
}
