package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.UUID;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SiteSluggerTest {

    private final SiteSlugger slugger = new SiteSlugger();
    private final Season season = new Season();
    private final SeasonPhase phase = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.GROUPS, 0);

    @BeforeEach
    void setUp() {
        season.getPhases().add(phase);
    }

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
    void givenGroupNameInsideAnotherWord_whenNamingPage_thenKeepPublishedAddressAndNameTheGroupVisibly() {
        // given
        var matchday = grouped("Matchday 1", "A", 1);

        // when / then
        assertThat(slugger.matchdayFile(matchday)).as("the published address stays").isEqualTo("matchday-1.html");
        assertThat(slugger.matchdayTitle(matchday)).isEqualTo("Matchday 1 · A");
    }

    @Test
    void givenTwoGroupsWithTheSamePublishedAddress_whenNamingPages_thenOnlyTheLaterOneGetsItsGroup() {
        // given
        var later = grouped("Matchday 1", "C", 2);
        var first = grouped("Matchday 1", "A", 1);

        // when / then
        assertThat(slugger.matchdayFile(first)).isEqualTo("matchday-1.html");
        assertThat(slugger.matchdayFile(later)).isEqualTo("matchday-1-c.html");
    }

    @Test
    void givenAddressOfAMatchdayThatCannotMove_whenNamingPages_thenTheHiddenGroupIsAdded() {
        // given
        var hidden = grouped("MD 12", "2", 1);
        var fixed = new Matchday(phase, "MD 12", 1);
        fixed.setId(UUID.randomUUID());
        fixed.setCreatedAt(LocalDateTime.of(2026, 1, 2, 12, 0));
        phase.getMatchdays().add(fixed);

        // when / then
        assertThat(slugger.matchdayFile(fixed)).isEqualTo("md-12.html");
        assertThat(slugger.matchdayFile(hidden)).isEqualTo("md-12-2.html");
    }

    @Test
    void givenLabelNamingItsGroup_whenTitling_thenKeepTheLabel() {
        // when / then
        assertThat(slugger.matchdayTitle(grouped("Group A Matchday 1", "Group A", 1))).isEqualTo("Group A Matchday 1");
        assertThat(slugger.matchdayTitle(grouped("MD 1", "Group A", 1))).isEqualTo("MD 1 · Group A");
        assertThat(slugger.matchdayTitle(new Matchday(phase, "Matchday 4", 4))).isEqualTo("Matchday 4");
    }

    private Matchday grouped(String label, String group, int createdOrder) {
        var matchday = new Matchday(phase, label, 1);
        matchday.setId(UUID.randomUUID());
        matchday.setCreatedAt(LocalDateTime.of(2026, 1, createdOrder, 12, 0));
        matchday.setGroup(new SeasonPhaseGroup(phase, group, 0));
        phase.getMatchdays().add(matchday);
        return matchday;
    }
}
