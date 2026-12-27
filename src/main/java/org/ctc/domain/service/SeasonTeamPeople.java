package org.ctc.domain.service;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.SeasonTeamPerson;

/** Adds people to those a team already has in a season. */
final class SeasonTeamPeople {

    private SeasonTeamPeople() {
    }

    static List<PersonInput> of(SeasonTeam place) {
        return place.getPeople().stream().map(SeasonTeamPeople::input).toList();
    }

    private static PersonInput input(SeasonTeamPerson person) {
        return new PersonInput(person.getId(), person.getRole(), person.getName(), person.getDiscordUserId());
    }

    /**
     * The people of the team, followed by the new ones without an ID; a known person only gains a missing user ID.
     *
     * @throws BusinessRuleException when the team would have too many people
     */
    static List<PersonInput> merged(SeasonTeam place, List<PersonInput> added) {
        var result = new ArrayList<>(of(place));
        int existing = result.size();
        for (var person : added) {
            int match = IntStream.range(0, existing).filter(index -> isSame(result.get(index), person)).findFirst().orElse(-1);
            if (match < 0) {
                result.add(new PersonInput(null, person.role(), person.name(), person.discordUserId()));
            } else if (result.get(match).discordUserId() == null) {
                var known = result.get(match);
                result.set(match, new PersonInput(known.id(), known.role(), known.name(), person.discordUserId()));
            }
        }
        if (result.size() > SeasonTeam.MAX_PEOPLE) {
            throw new BusinessRuleException("A team can have at most " + SeasonTeam.MAX_PEOPLE + " people. Shorten the list on the season page first.");
        }
        return result;
    }

    private static boolean isSame(PersonInput known, PersonInput person) {
        if (known.role() != person.role()) return false;
        if (known.discordUserId() != null && person.discordUserId() != null) return known.discordUserId().equals(person.discordUserId());
        return SignupText.key(known.name()).equals(SignupText.key(person.name()));
    }
}
