package org.ctc.admin.dto;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.ctc.domain.model.TeamRole;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.model.TeamSignupPerson;

/** The owner's corrections and decision for one signup. It has no {@code toString}, because names must not reach a log. */
@Getter
@Setter
@NoArgsConstructor
public class SignupReviewForm {

    public static final String NEW_TEAM = "new";

    private String name;
    private String shortName;
    private String primaryColor;
    private String secondaryColor;
    private String accentColor;

    /** The ID of a known team, {@link #NEW_TEAM}, or blank while nothing is chosen. */
    private String teamChoice;

    /** The IDs of the teams the page offered as matches, so that a new one can be noticed. */
    private List<UUID> shownMatches = new ArrayList<>();

    /** The parent of a new team; ignored for a known one. */
    private UUID parentTeamId;

    /** Both take the signup's look over into the season of a known team, preselected when the signup gives one; a new team always takes it. */
    private boolean useColors;
    private boolean useLogo;

    /** Everyone of the signup in its order. They carry no ID, because 200 people would then exceed the 1000 parameters Tomcat takes. */
    private List<Person> people = new ArrayList<>();
    private String reason;

    public static SignupReviewForm of(TeamSignup signup, List<UUID> matches) {
        var form = new SignupReviewForm();
        form.setName(signup.getName());
        form.setShortName(signup.getShortName());
        form.setPrimaryColor(signup.getPrimaryColor());
        form.setSecondaryColor(signup.getSecondaryColor());
        form.setAccentColor(signup.getAccentColor());
        form.setTeamChoice(matches.isEmpty() ? NEW_TEAM : "");
        form.setShownMatches(matches);
        form.setUseColors(Stream.of(signup.getPrimaryColor(), signup.getSecondaryColor(), signup.getAccentColor()).anyMatch(Objects::nonNull));
        form.setUseLogo(signup.getLogoUrl() != null);
        signup.getPeople().forEach(person -> form.getPeople().add(new Person(person)));
        return form;
    }

    /** Whether "New team" was chosen although a team matches that the page had not offered. */
    public boolean overlooksMatch(SignupTeamOptions options) {
        return NEW_TEAM.equals(teamChoice) && !shownMatches.containsAll(options.matchIds());
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class Person {
        private TeamRole role;
        private String name;
        private String discordName;
        private String discordUserId;

        Person(TeamSignupPerson person) {
            role = person.getRole();
            name = person.getName();
            discordName = person.getDiscordName();
            discordUserId = person.getDiscordUserId();
        }

        boolean isEmpty() {
            return Stream.of(name, discordName, discordUserId).allMatch(text -> text == null || text.isBlank());
        }
    }
}
