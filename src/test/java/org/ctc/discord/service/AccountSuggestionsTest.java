package org.ctc.discord.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.ctc.dataimport.DriverMatchingService;
import org.ctc.dataimport.DriverNameComparison;
import org.ctc.discord.service.AccountSuggestions.Wanted;
import org.ctc.discord.service.GuildMemberDirectory.Member;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.PsnAliasRepository;
import org.ctc.domain.repository.TeamRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AccountSuggestionsTest {
    private static final String ROLE = "role";

    private final TeamRepository teams = mock(TeamRepository.class);
    private final AccountSuggestions suggestions = new AccountSuggestions(
            new DriverNameComparison(new DriverMatchingService(mock(DriverRepository.class), mock(PsnAliasRepository.class))), teams);

    @BeforeEach
    void knowTheTeamTag() {
        when(teams.findAll()).thenReturn(List.of(new Team("Test Team", "TMN")));
    }

    @Test
    void givenEqualNameWithRole_whenSuggesting_thenItBeatsASimilarOneAndOneWithoutRole() {
        var equal = member("1", true, "falken");
        assertThat(suggest(wanted("TMN_Falken"), member("2", true, "falkens"), equal, member("3", false, "Falken"))).containsExactly(Map.entry("A", equal));
    }

    @Test
    void givenSimilarNameWithRole_whenSuggesting_thenItBeatsAnEqualOneWithoutRole() {
        var similar = member("2", true, "falkens");
        assertThat(suggest(wanted("TMN_Falken"), similar, member("3", false, "Falken"))).containsExactly(Map.entry("A", similar));
    }

    @Test
    void givenOnlyAMemberWithoutRole_whenSuggesting_thenOnlyAnEqualNameCounts() {
        var equal = member("3", false, "Falken");
        assertThat(suggest(wanted("TMN_Falken"), equal)).containsExactly(Map.entry("A", equal));
        assertThat(suggest(wanted("TMN_Falken"), member("2", false, "falkens"))).isEmpty();
    }

    @Test
    void givenAnyKnownName_whenSuggesting_thenItCounts() {
        var member = member("1", true, "somebody", "Old Falken");
        assertThat(suggest(wanted("TMN_Renamed", "Nickname", "Old_Falken"), member)).containsExactly(Map.entry("A", member));
    }

    @Test
    void givenTwoFittingMembers_whenSuggesting_thenNone() {
        assertThat(suggest(wanted("TMN_Falken"), member("1", true, "falken"), member("2", true, "Falken_"))).isEmpty();
    }

    @Test
    void givenLinkedMember_whenSuggesting_thenHeIsLeftOut() {
        assertThat(suggestions.suggest(Map.of("A", wanted("TMN_Falken")), List.of(member("1", true, "falken")), Set.of("1"))).isEmpty();
    }

    @Test
    void givenTwoDriversForOneMember_whenSuggesting_thenTheEqualNameWinsAndATieGivesNone() {
        var member = member("1", true, "falken");
        assertThat(suggestions.suggest(Map.of("A", wanted("TMN_Falken"), "B", wanted("TMN_Falkens")), List.of(member), Set.of()))
                .containsExactly(Map.entry("A", member));
        assertThat(suggestions.suggest(Map.of("A", wanted("TMN_Falken"), "B", wanted("Falken")), List.of(member), Set.of())).isEmpty();
    }

    @Test
    void givenMembers_whenOrdering_thenSimilarNamesComeFirstAndTheRestByName() {
        var far = member("1", true, "Zebra");
        var near = member("2", true, "falkens");
        var other = member("3", true, "alpha");
        assertThat(suggestions.bySimilarity(wanted("TMN_Falken"), List.of(far, near, other)))
                .extracting(AccountSuggestions.Ranked::member, AccountSuggestions.Ranked::similar)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(near, true), org.assertj.core.groups.Tuple.tuple(other, false),
                        org.assertj.core.groups.Tuple.tuple(far, false));
    }

    private Map<String, Member> suggest(Wanted wanted, Member... members) {
        return suggestions.suggest(Map.of("A", wanted), List.of(members), Set.of());
    }

    private static Wanted wanted(String... names) {
        return new Wanted(Set.of(names), Set.of(ROLE));
    }

    private static Member member(String id, boolean role, String... names) {
        return new Member(id, names[0], names[0], Set.copyOf(Arrays.asList(names)), role ? Set.of(ROLE) : Set.of());
    }
}
