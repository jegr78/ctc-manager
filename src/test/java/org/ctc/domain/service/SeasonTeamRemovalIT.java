package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Removes teams from a season whose phases still roster other teams and checks that only the
 * selected team's own phase places block the removal.
 */
@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class SeasonTeamRemovalIT {

	@Autowired private SeasonManagementService seasonManagementService;
	@Autowired private SeasonPhaseService seasonPhaseService;
	@Autowired private TestHelper testHelper;
	@Autowired private SeasonRepository seasonRepository;
	@Autowired private PhaseTeamRepository phaseTeamRepository;
	@Autowired private EntityManager entityManager;

	private final String id = UUID.randomUUID().toString().substring(0, 8);
	private Season season;
	private SeasonPhase regular;
	private Team alpha;
	private Team bravo;

	@BeforeEach
	void createSeasonWithTwoRosteredTeams() {
		season = testHelper.createSeason("Test_Removal_" + id);
		regular = seasonPhaseService.findRegularPhase(season.getId());
		alpha = testHelper.createTeam("Test Removal Alpha " + id, "Test_RMA_" + id);
		bravo = testHelper.createTeam("Test Removal Bravo " + id, "Test_RMB_" + id);
		seasonManagementService.addTeamToSeason(season.getId(), alpha.getId());
		seasonManagementService.addTeamToSeason(season.getId(), bravo.getId());
	}

	@Test
	void givenTeamWithoutPhasePlacesWhileAnotherTeamIsRostered_whenRemoved_thenItLeavesTheSeason() {
		// given
		unroster(alpha);

		// when
		assertThatCode(() -> seasonManagementService.removeTeamFromSeason(season.getId(), alpha.getId()))
				.as("only bravo is still rostered").doesNotThrowAnyException();

		// then
		var stored = reloadedSeason();
		assertThat(stored.containsTeam(alpha)).as("alpha left the season").isFalse();
		assertThat(stored.containsTeam(bravo)).as("bravo stays").isTrue();
		assertThat(phaseTeamRepository.findByPhaseIdAndTeamId(regular.getId(), bravo.getId()))
				.as("bravo keeps its phase place").isPresent();
	}

	@Test
	void givenTeamStillRostered_whenRemoved_thenRejectedAndItStays() {
		// when / then
		assertThatThrownBy(() -> seasonManagementService.removeTeamFromSeason(season.getId(), alpha.getId()))
				.isInstanceOf(BusinessRuleException.class)
				.hasMessage("Cannot remove team from season: team is still assigned to one or more phase rosters. "
						+ "Remove it from all phases first.");
		assertThat(reloadedSeason().containsTeam(alpha)).as("alpha stays in the season").isTrue();
	}

	@Test
	void givenUnrosteredTeamWithAPlayedMatch_whenRemoved_thenRejectedAndItStays() {
		// given
		unroster(alpha);
		testHelper.createMatch(testHelper.createMatchdayInRegularPhase(season, "Test_Removal MD " + id, 1), alpha, bravo);

		// when / then
		assertReferencedRejection(alpha);
	}

	@Test
	void givenUnrosteredTeamWithSeasonDrivers_whenRemoved_thenRejectedAndItStays() {
		// given
		unroster(alpha);
		testHelper.createSeasonDriver(season, testHelper.createDriver("Test_Removal_" + id + "_D", "Test Removal Driver"), alpha);

		// when / then
		assertReferencedRejection(alpha);
	}

	@Test
	void givenReplacedTeam_whenRemoved_thenRejectedAndTheSuccessionStays() {
		// given
		var successor = testHelper.createTeam("Test Removal Successor " + id, "Test_RMN_" + id);
		seasonManagementService.addTeamToSeason(season.getId(), successor.getId());
		unroster(successor);
		seasonManagementService.replaceTeam(season.getId(), alpha.getId(), successor.getId(), null);
		unroster(successor);

		// when / then
		assertReferencedRejection(alpha);
		assertReferencedRejection(successor);
		assertThat(reloadedSeason().findSeasonTeam(alpha).orElseThrow().isReplaced()).as("succession kept").isTrue();
	}

	@Test
	void givenLastSubTeamWhoseParentHasNoPhasePlace_whenRemoved_thenTheParentLeavesToo() {
		// given
		unroster(alpha);
		var sub = subTeamOf(alpha);
		unroster(sub);

		// when
		assertThatCode(() -> seasonManagementService.removeTeamFromSeason(season.getId(), sub.getId()))
				.as("the sub-team has no phase place").doesNotThrowAnyException();

		// then
		var stored = reloadedSeason();
		assertThat(stored.containsTeam(sub)).as("sub-team left").isFalse();
		assertThat(stored.containsTeam(alpha)).as("parent without sub-teams and phase place left").isFalse();
	}

	@Test
	void givenLastSubTeamWhoseParentStillHasAPhasePlace_whenRemoved_thenTheParentStays() {
		// given
		unroster(alpha);
		var sub = subTeamOf(alpha);
		unroster(sub);
		phaseTeamRepository.saveAndFlush(new PhaseTeam(regular, alpha));

		// when
		assertThatCode(() -> seasonManagementService.removeTeamFromSeason(season.getId(), sub.getId()))
				.as("the sub-team has no phase place").doesNotThrowAnyException();

		// then
		var stored = reloadedSeason();
		assertThat(stored.containsTeam(sub)).as("sub-team left").isFalse();
		assertThat(stored.containsTeam(alpha)).as("the rostered parent stays in the season").isTrue();
	}

	private void assertReferencedRejection(Team team) {
		assertThatThrownBy(() -> seasonManagementService.removeTeamFromSeason(season.getId(), team.getId()))
				.isInstanceOf(BusinessRuleException.class)
				.hasMessage("Cannot remove team from season: it has matches, lineups, drivers, playoff places "
						+ "or a team replacement in this season.");
		assertThat(reloadedSeason().containsTeam(team)).as(team.getShortName() + " stays in the season").isTrue();
	}

	private Team subTeamOf(Team parent) {
		var sub = testHelper.createSubTeam("Test Removal Sub " + id, "Test_RMS_" + id, parent);
		seasonManagementService.addTeamToSeason(season.getId(), sub.getId());
		return sub;
	}

	private void unroster(Team team) {
		phaseTeamRepository.findByPhaseIdAndTeamId(regular.getId(), team.getId()).ifPresent(phaseTeamRepository::delete);
		entityManager.flush();
	}

	private Season reloadedSeason() {
		entityManager.flush();
		entityManager.clear();
		return seasonRepository.findById(season.getId()).orElseThrow();
	}
}
