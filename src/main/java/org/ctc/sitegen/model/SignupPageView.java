package org.ctc.sitegen.model;

import java.util.List;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.model.TeamSignupPerson;

/** The public signup page: the address of the requests, the Discord invitation or null, the colors and the roles people take. */
public record SignupPageView(String endpoint, String invitation, List<Color> colors, List<Role> roles) {

    public SignupPageView {
        colors = List.copyOf(colors);
        roles = List.copyOf(roles);
    }

    /** {@code value} is the start of the color's name in the request, such as "primary" of "primaryColor". */
    public record Color(String value, String title) {
    }

    /** {@code value} is what the request calls the role, {@code person} one of its people, such as "Team manager". */
    public record Role(String value, String title, String person, boolean required) {
    }

    /** Own files, logos and the fonts of the preview as data URLs, and requests only to the own address and the two of the application. */
    public String contentPolicy() {
        return "default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self' data:; img-src 'self' data:; connect-src 'self' " + endpoint + " " + endpoint
                + "/state; form-action 'none'; base-uri 'none'";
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
