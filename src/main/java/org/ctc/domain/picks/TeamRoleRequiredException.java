package org.ctc.domain.picks;

import org.ctc.domain.exception.BusinessRuleException;

/** The member sees the private channel but holds no Discord role of a team bound to it. */
public class TeamRoleRequiredException extends BusinessRuleException {
    public TeamRoleRequiredException() {
        super("Picks and lineups need your team's Discord role");
    }
}
