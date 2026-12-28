package org.ctc.sitegen.model;

import java.util.List;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.model.TeamSignupPerson;

/** The public signup page: the address of the requests, the Discord invitation or null, and the roles people take. */
public record SignupPageView(String endpoint, String invitation, List<Role> roles) {

    public SignupPageView {
        roles = List.copyOf(roles);
    }

    /** {@code value} is what the request calls the role, {@code person} one of its people, such as "Team manager". */
    public record Role(String value, String title, String person, boolean required) {
    }

    public int maxName() {
        return TeamSignup.MAX_NAME;
    }

    public int maxShortName() {
        return TeamSignup.MAX_SHORT_NAME;
    }

    public int maxPersonName() {
        return TeamSignupPerson.MAX_NAME;
    }
}
