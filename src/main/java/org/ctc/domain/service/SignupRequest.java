package org.ctc.domain.service;

import java.util.List;
import org.ctc.domain.model.TeamRole;

/** What a team enters in the signup form. Colors and Discord names are optional. */
public record SignupRequest(String name, String shortName, String primaryColor, String secondaryColor, String accentColor,
                            List<Person> people) {

    public record Person(TeamRole role, String name, String discordName) {

        /** Leaves the names out, because they must not reach a log. */
        @Override
        public String toString() {
            return "Person[role=" + role + "]";
        }
    }
}
