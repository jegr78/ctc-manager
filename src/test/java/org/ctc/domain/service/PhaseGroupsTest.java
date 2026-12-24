package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.ctc.domain.model.Team;
import org.junit.jupiter.api.Test;

class PhaseGroupsTest {

    private final Season season = new Season("Test_Groups", 2023, 1);
    private final SeasonPhase phase = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.GROUPS, 0);
    private final SeasonPhaseGroup first = group("Group 1", 0);
    private final SeasonPhaseGroup second = group("Group 2", 1);
    private final Team home = team("T-HOM");
    private final Team away = team("T-AWY");
    private final Team other = team("T-OTH");
    private final Matchday matchday = new Matchday(phase, "MD 1", 1);
    private final PhaseGroups groups = PhaseGroups.of(phase, List.of(place(home, first), place(away, first), place(other, second)));

    @Test
    void givenSharedMatchday_whenGroupRead_thenItComesFromTheTeams() {
        // when / then
        assertThat(groups.of(new Match(matchday, home, away))).isSameAs(first);
        assertThat(groups.of(new Match(matchday, other, null))).as("unknown opponent").isSameAs(second);
        assertThat(groups.of(new Match(matchday, team("T-NEW"), away))).as("home team without a place").isSameAs(first);
    }

    @Test
    void givenMatchdayOfTheWrongGroup_whenGroupRead_thenTheTeamsDecide() {
        // given
        matchday.setGroup(second);

        // when / then
        assertThat(groups.of(new Match(matchday, home, away))).isSameAs(first);
        assertThat(groups.of(new Match(matchday, team("T-NEW"), team("T-NEW2")))).as("teams without a place").isSameAs(second);
    }

    @Test
    void givenTeamsOfTwoGroups_whenChecked_thenTheMatchIsRejected() {
        // when / then
        assertThat(groups.rejection(matchday, home, other))
                .isEqualTo("T-HOM plays in Group 1 and T-OTH in Group 2. A match needs two teams of one group");
        assertThat(groups.rejection(matchday, home, away)).isNull();
        assertThat(groups.rejection(matchday, home, null)).isNull();
        matchday.setGroup(second);
        assertThat(groups.rejection(matchday, home, away)).isEqualTo("This matchday belongs to Group 2, the teams play in Group 1");
    }

    private PhaseTeam place(Team team, SeasonPhaseGroup group) {
        var place = new PhaseTeam(phase, team);
        place.setGroup(group);
        return place;
    }

    private SeasonPhaseGroup group(String name, int sortIndex) {
        var group = new SeasonPhaseGroup(phase, name, sortIndex);
        group.setId(UUID.randomUUID());
        return group;
    }

    private static Team team(String shortName) {
        var team = new Team(shortName, shortName);
        team.setId(UUID.randomUUID());
        return team;
    }
}
