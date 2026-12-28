package org.ctc.domain.exception;

import lombok.Getter;

/** A refused parent team, with the field of the team form it belongs to. */
@Getter
public class TeamParentException extends BusinessRuleException {

    public static final String PARENT = "parentTeamId";
    public static final String CONFIRMATION = "parentChangeConfirmed";

    private final String field;

    public TeamParentException(String message) {
        this(PARENT, message);
    }

    public TeamParentException(String field, String message) {
        super(message);
        this.field = field;
    }
}
