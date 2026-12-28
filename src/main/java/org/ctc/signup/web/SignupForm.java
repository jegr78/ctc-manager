package org.ctc.signup.web;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.ctc.domain.service.SignupRequest;
import org.ctc.domain.service.SignupRequest.Person;

/** The JSON part of a signup. The page hides {@code ctcNote} from people, so only bots
 * fill it in; its name means nothing to a browser that fills in forms. */
record SignupForm(String name, String shortName, String primaryColor, String secondaryColor, String accentColor,
                  List<Person> people, String ctcNote) {

    SignupForm {
        people = people == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(people));
    }

    boolean comesFromABot() {
        return ctcNote != null && !ctcNote.isBlank();
    }

    SignupRequest toRequest() {
        return new SignupRequest(name, shortName, primaryColor, secondaryColor, accentColor, people);
    }

    /** Leaves everything out, because the names of people must not reach a log. */
    @Override
    public String toString() {
        return "SignupForm[people=" + people.size() + "]";
    }
}
