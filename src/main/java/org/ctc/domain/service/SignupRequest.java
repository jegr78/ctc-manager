package org.ctc.domain.service;

import java.util.List;
import java.util.Objects;
import org.ctc.domain.model.TeamRole;

/** What a team enters in the signup form. Colors and Discord names are optional; a missing person becomes an empty one. */
public record SignupRequest(String name, String shortName, String primaryColor, String secondaryColor, String accentColor,
                            List<Person> people) {

    public SignupRequest {
        people = List.copyOf(withoutGaps(people));
    }

    private static List<Person> withoutGaps(List<Person> people) {
        if (people == null) return List.of();
        return people.stream().map(person -> Objects.requireNonNullElse(person, Person.EMPTY)).toList();
    }

    public record Person(TeamRole role, String name, String discordName) {

        private static final Person EMPTY = new Person(null, null, null);

        /** Leaves the names out, because they must not reach a log. */
        @Override
        public String toString() {
            return "Person[role=" + role + "]";
        }
    }
}
