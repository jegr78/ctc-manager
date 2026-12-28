package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.ctc.TestHelper;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonFormat;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.service.SeasonPhaseService.Assignment;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/** In a season a community enters either its main team or only sub-teams. */
@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class MainTeamPlaceIT {

    @Autowired private SeasonManagementService seasonService;
    @Autowired private SeasonPhaseService phases;
    @Autowired private PhaseTeamRepository places;
    @Autowired private SeasonRepository seasons;
    @Autowired private TestHelper helper;

    private final String id = UUID.randomUUID().toString().substring(0, 5);
    private Season season;
    private SeasonPhase regular;
    private Team main;
    private Team sub;
    private Team rival;

    @BeforeEach
    void createSeason() {
        season = helper.createSeason("Test_Place_" + id);
        regular = phases.findRegularPhase(season.getId());
        main = helper.createTeam("Test Place Main " + id, "TM" + id);
        sub = helper.createSubTeam("Test Place Sub " + id, "TS" + id, main);
        rival = helper.createTeam("Test Place Rival " + id, "TR" + id);
    }

    @Test
    void givenMainTeamWithAPlace_whenItsSubTeamEnters_thenItIsRefusedAndNothingChanges() {
        // given
        enter(main);

        // when / then
        assertThatThrownBy(() -> enter(sub)).isInstanceOf(BusinessRuleException.class).hasMessage(refusal(sub, "main team", main));
        assertThatThrownBy(() -> seasonService.ensureRegularPhasePlace(season.getId(), sub.getId())).hasMessage(refusal(sub, "main team", main));
        assertThat(placed()).containsExactly(main.getId());
        assertThat(season.containsTeam(sub)).isFalse();
    }

    @Test
    void givenSubTeamWithAPlace_whenTheMainTeamEnters_thenItIsOnlyRegistered() {
        // given
        enter(sub);
        season.removeTeam(main);

        // when
        enter(main);

        // then
        assertThat(season.containsTeam(main)).isTrue();
        assertThat(placed()).containsExactly(sub.getId());
        assertThatThrownBy(() -> seasonService.ensureRegularPhasePlace(season.getId(), main.getId())).hasMessage(refusal(main, "sub-team", sub));
    }

    @Test
    void givenRosterEditor_whenBothAreChosen_thenItIsRefusedButTheySwapInOneStep() {
        // given
        enter(sub);
        enter(rival);

        // when / then
        assertThatThrownBy(() -> phases.assignTeamsToPhase(regular.getId(), roster(main, sub, rival))).hasMessage(refusal(main, "sub-team", sub));
        assertThat(placed()).containsExactlyInAnyOrder(sub.getId(), rival.getId());

        // when
        phases.assignTeamsToPhase(regular.getId(), roster(main, rival));

        // then
        assertThat(placed()).containsExactlyInAnyOrder(main.getId(), rival.getId());
    }

    @Test
    void givenPlaceInAnotherPhase_whenAssigningTheOtherTeam_thenItIsRefusedToo() {
        // given
        enter(sub);
        var placement = phases.create(season.getId(), PhaseType.PLACEMENT, PhaseLayout.LEAGUE, 5, "Placement", null, null,
                SeasonFormat.LEAGUE, null, null, null, 1, null);

        // when / then
        assertThatThrownBy(() -> phases.assignTeamsToPhase(placement.getId(), roster(main))).hasMessage(refusal(main, "sub-team", sub));
        assertThatThrownBy(() -> phases.assignTeamToPhase(placement.getId(), main.getId(), null)).hasMessage(refusal(main, "sub-team", sub));
    }

    @Test
    void givenHistoricSeasonWithBoth_whenSavingOtherTeams_thenTheOldPlacesDoNotBlockIt() {
        // given
        enter(sub);
        places.save(new PhaseTeam(regular, main));

        // when
        assertThatCode(() -> phases.assignTeamsToPhase(regular.getId(), roster(main, sub, rival))).doesNotThrowAnyException();

        // then
        assertThat(placed()).containsExactlyInAnyOrder(main.getId(), sub.getId(), rival.getId());
    }

    @Test
    void givenReplacement_whenTheSuccessorBelongsToAMainTeamWithAPlace_thenItIsRefused() {
        // given
        enter(main);
        enter(rival);

        // when / then
        assertThatThrownBy(() -> seasonService.replaceTeam(season.getId(), rival.getId(), sub.getId(), null)).hasMessage(refusal(sub, "main team", main));

        // when
        seasonService.replaceTeam(season.getId(), main.getId(), sub.getId(), null);

        // then
        assertThat(placed()).as("the sub-team takes over from its own main team").containsExactlyInAnyOrder(sub.getId(), rival.getId());
    }

    @Test
    void givenReplacedSubTeam_whenItsMainTeamGetsAPlace_thenItDoesNotCountAsEntered() {
        // given
        enter(sub);
        seasonService.replaceTeam(season.getId(), sub.getId(), rival.getId(), null);

        // when
        phases.assignTeamsToPhase(regular.getId(), roster(main, rival));

        // then
        assertThat(placed()).containsExactlyInAnyOrder(main.getId(), rival.getId());
    }

    @Test
    void givenSeasonWithSubTeams_whenTheRegularPhaseIsCreated_thenTheMainTeamGetsNoPlace() {
        // given
        var bare = new Season("Test_Place_Bare_" + id, 2094, 1);
        Stream.of(main, sub, rival).forEach(bare::addTeam);
        var stored = helper.created(seasons.save(bare));

        // when
        var phase = phases.create(stored.getId(), PhaseType.REGULAR, PhaseLayout.LEAGUE, 0, null, null, null, null, null, null, null, 1, null);

        // then
        assertThat(places.findByPhaseId(phase.getId())).extracting(place -> place.getTeam().getId()).containsExactlyInAnyOrder(sub.getId(), rival.getId());
    }

    private void enter(Team team) {
        seasonService.addTeamToSeason(season.getId(), team.getId());
    }

    private static List<Assignment> roster(Team... teams) {
        return Stream.of(teams).map(team -> new Assignment(team.getId(), true, null)).toList();
    }

    private List<UUID> placed() {
        return places.findByPhaseId(regular.getId()).stream().map(place -> place.getTeam().getId()).toList();
    }

    private String refusal(Team refused, String role, Team holder) {
        return refused.getShortName() + " cannot get a place in " + season.title() + ", because its " + role + " " + holder.getShortName()
                + " already takes part. In a season a community enters either its main team or only sub-teams.";
    }
}
