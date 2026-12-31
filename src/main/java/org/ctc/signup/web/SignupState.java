package org.ctc.signup.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Optional;
import org.ctc.domain.model.Season;

/** Whether teams can sign up, and for a season that is open its name, optional closing time in UTC and optional rulebook address. */
@JsonInclude(JsonInclude.Include.NON_NULL)
record SignupState(boolean open, String season, String closesAt, String rulebook) {

    private static final SignupState CLOSED = new SignupState(false, null, null, null);

    static SignupState of(Optional<Season> open) {
        return open.map(SignupState::open).orElse(CLOSED);
    }

    private static SignupState open(Season season) {
        var closesAt = season.getSignupClosesAt();
        return new SignupState(true, season.title(), closesAt == null ? null : closesAt.toString(), season.getRulebookUrl());
    }
}
