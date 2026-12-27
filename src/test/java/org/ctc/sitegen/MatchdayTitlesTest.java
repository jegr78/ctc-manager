package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.junit.jupiter.api.Test;

class MatchdayTitlesTest {

    private final MatchdayTitles titles = new MatchdayTitles();
    private final Season season = new Season();
    private final SeasonPhase phase = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.GROUPS, 0);

    @Test
    void givenLabelNamingItsGroup_whenTitling_thenKeepTheLabel() {
        // when / then
        assertThat(titles.matchdayTitle(grouped("Group A Matchday 1", "Group A"))).isEqualTo("Group A Matchday 1");
        assertThat(titles.matchdayTitle(grouped("MD 1", "Group A"))).isEqualTo("MD 1 · Group A");
        assertThat(titles.matchdayTitle(grouped("Matchday 1", "A"))).as("a letter inside a word").isEqualTo("Matchday 1 · A");
        assertThat(titles.matchdayTitle(new Matchday(phase, "Matchday 4", 4))).isEqualTo("Matchday 4");
    }

    private Matchday grouped(String label, String group) {
        var matchday = new Matchday(phase, label, 1);
        matchday.setGroup(new SeasonPhaseGroup(phase, group, 0));
        return matchday;
    }
}
