package org.ctc.admin.dto;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.ctc.domain.model.TeamRole;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.service.SignupRequest;

/** A signup that an admin enters for a team. It has no {@code toString}, because names must not reach a log. */
@Getter
@Setter
@NoArgsConstructor
public class SignupEntryForm {

    private UUID seasonId;
    private String name;
    private String shortName;
    private String primaryColor;
    private String secondaryColor;
    private String accentColor;

    /** The image as a data URL: a multipart form would exceed the 50 parts Tomcat takes, and a file input cannot keep its choice. */
    private String logo;

    /** UTC wall-clock time, or null for now. */
    private LocalDateTime submittedAt;
    private List<SignupReviewForm.Person> people = new ArrayList<>();

    public static SignupEntryForm of(UUID seasonId, Instant now) {
        var form = new SignupEntryForm();
        form.setSeasonId(seasonId);
        form.setSubmittedAt(LocalDateTime.ofInstant(now, ZoneOffset.UTC).truncatedTo(ChronoUnit.MINUTES));
        return form;
    }

    public Instant submittedInstant() {
        return submittedAt == null ? null : submittedAt.toInstant(ZoneOffset.UTC);
    }

    /** The value of a date and time input, empty without a time. */
    public String submittedInput() {
        return submittedAt == null ? "" : submittedAt.truncatedTo(ChronoUnit.MINUTES).toString();
    }

    /** Adds an empty row for every role that nobody has yet, so that the page offers all of them. */
    public void offerMissingRoles() {
        for (var role : TeamRole.values()) {
            if (people.stream().anyMatch(person -> person.getRole() == role)) continue;
            var empty = new SignupReviewForm.Person();
            empty.setRole(role);
            people.add(empty);
        }
    }

    /** Removes rows without any text, so that the numbers of the others match those in a refusal. */
    public void dropEmptyPeople() {
        people.removeIf(SignupReviewForm.Person::isEmpty);
    }

    public SignupRequest toRequest() {
        return new SignupRequest(name, shortName, primaryColor, secondaryColor, accentColor,
                people.stream().map(person -> new SignupRequest.Person(person.getRole(), person.getName(), person.getDiscordName())).toList());
    }

    public int maxPeople() {
        return TeamSignup.MAX_PEOPLE;
    }
}
