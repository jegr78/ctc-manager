package org.ctc.signup.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.ctc.domain.model.Season;

/** Whether teams can sign up, and for a season that is open its name and optional closing time in UTC. */
@JsonInclude(JsonInclude.Include.NON_NULL)
record SignupState(boolean open, String season, String closesAt) {

    static final SignupState CLOSED = new SignupState(false, null, null);

    static SignupState open(Season season) {
        var closesAt = season.getSignupClosesAt();
        return new SignupState(true, season.title(), closesAt == null ? null : closesAt.toString());
    }
}
