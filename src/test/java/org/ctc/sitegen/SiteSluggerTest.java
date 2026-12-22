package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.junit.jupiter.api.Test;

class SiteSluggerTest {

    private final SiteSlugger slugger = new SiteSlugger();
    private final Season season = new Season();

    @Test
    void givenRegularLeagueMatchday_whenNamingItsPage_thenUseTheLabelOnly() {
        // given
        var matchday = new Matchday(new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.LEAGUE, 0), "Matchday 4", 4);

        // when / then
        assertThat(slugger.matchdayFile(matchday)).isEqualTo("matchday-4.html");
    }

    @Test
    void givenSameLabelInTwoGroupsAndAnotherPhase_whenNamingTheirPages_thenEveryPageIsDistinct() {
        // given
        var regular = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.GROUPS, 0);
        var groupA = new Matchday(regular, "MD 1", 1);
        groupA.setGroup(new SeasonPhaseGroup(regular, "Group A", 0));
        var groupB = new Matchday(regular, "MD 1", 1);
        groupB.setGroup(new SeasonPhaseGroup(regular, "Group B", 1));
        var playoff = new Matchday(new SeasonPhase(season, PhaseType.PLAYOFF, PhaseLayout.LEAGUE, 1), "MD 1", 1);

        // when / then
        assertThat(slugger.matchdayFile(groupA)).isEqualTo("md-1-group-a.html");
        assertThat(slugger.matchdayFile(groupB)).isEqualTo("md-1-group-b.html");
        assertThat(slugger.matchdayFile(playoff)).isEqualTo("md-1-playoff.html");
    }

    @Test
    void givenLabelNamingItsGroupAndPhase_whenNamingItsPage_thenKeepTheLabel() {
        // given
        var regular = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.GROUPS, 0);
        var grouped = new Matchday(regular, "Group A Matchday 1", 1);
        grouped.setGroup(new SeasonPhaseGroup(regular, "Group A", 0));
        var playoff = new Matchday(new SeasonPhase(season, PhaseType.PLAYOFF, PhaseLayout.LEAGUE, 1), "2023 Playoffs", 1);

        // when / then
        assertThat(slugger.matchdayFile(grouped)).isEqualTo("group-a-matchday-1.html");
        assertThat(slugger.matchdayFile(playoff)).isEqualTo("2023-playoffs.html");
    }

    @Test
    void givenGroupNameInsideAnotherWord_whenNamingPages_thenGroupIsStillAdded() {
        // given
        var regular = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.GROUPS, 0);

        // when / then
        assertThat(slugger.matchdayFile(grouped(regular, "Matchday 1", "A"))).isEqualTo("matchday-1-a.html");
        assertThat(slugger.matchdayFile(grouped(regular, "Matchday 1", "C"))).isEqualTo("matchday-1-c.html");
        assertThat(slugger.matchdayFile(grouped(regular, "MD 12", "1"))).isEqualTo("md-12-1.html");
        assertThat(slugger.matchdayFile(grouped(regular, "MD 12", "2"))).isEqualTo("md-12-2.html");
        assertThat(slugger.matchdayFile(grouped(regular, "A Matchday 1", "A"))).as("a whole word names the group")
                .isEqualTo("a-matchday-1.html");
    }

    private static Matchday grouped(SeasonPhase phase, String label, String group) {
        var matchday = new Matchday(phase, label, 1);
        matchday.setGroup(new SeasonPhaseGroup(phase, group, 0));
        return matchday;
    }
}
