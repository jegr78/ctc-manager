package org.ctc.sitegen;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.ctc.TestHelper;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.*;
import org.ctc.domain.service.SeasonPhaseService;
import org.ctc.domain.service.StandingsService;
import org.ctc.sitegen.model.GenerationContext;
import org.ctc.sitegen.model.PhaseBreakdownEntry;
import org.ctc.sitegen.model.SiteSlugs;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import org.thymeleaf.context.Context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class SwissTeamProfileRankIT {

	@Autowired private TestHelper testHelper;
	@Autowired private StandingsService standingsService;
	@Autowired private SeasonPhaseService seasonPhaseService;
	@Autowired private SeasonRepository seasonRepository;
	@Autowired private SeasonTeamRepository seasonTeamRepository;
	@Autowired private SeasonDriverRepository seasonDriverRepository;
	@Autowired private TeamRepository teamRepository;
	@Autowired private MatchRepository matchRepository;
	@Autowired private MatchdayRepository matchdayRepository;
	@Autowired private PhaseTeamRepository phaseTeamRepository;
	@Autowired private RaceLineupRepository raceLineupRepository;
	@Autowired private RaceResultRepository raceResultRepository;
	@TempDir Path out;

	private final String id = UUID.randomUUID().toString().substring(0, 8);

	@Test
	void givenBuchholzDecidesATie_whenGeneratingTeamProfiles_thenThePhaseRankFollowsThePublishedOrder() throws Exception {
		// given
		var season = testHelper.createSeason("Test_ProfileRank_" + id);
		var alpha = testHelper.createTeam("Test Profile Rank Alpha " + id, "Test_PRA_" + id);
		var bravo = testHelper.createTeam("Test Profile Rank Bravo " + id, "Test_PRB_" + id);
		var charlie = testHelper.createTeam("Test Profile Rank Charlie " + id, "Test_PRC_" + id);
		var delta = testHelper.createTeam("Test Profile Rank Delta " + id, "Test_PRD_" + id);
		var teams = List.of(alpha, bravo, charlie, delta);
		teams.forEach(season::addTeam);
		seasonRepository.save(season);
		var regular = seasonPhaseService.findRegularPhase(season.getId());
		regular.setFormat(SeasonFormat.SWISS);
		var placement = seasonPhaseService.create(season.getId(), PhaseType.PLACEMENT, PhaseLayout.LEAGUE, 5,
				"Placement", regular.getRaceScoring(), regular.getMatchScoring(), SeasonFormat.LEAGUE,
				null, null, null, 1, null);
		teams.forEach(team -> phaseTeamRepository.save(new PhaseTeam(regular, team)));
		List.of(alpha, bravo).forEach(team -> phaseTeamRepository.save(new PhaseTeam(placement, team)));
		var round = matchdayRepository.save(new Matchday(regular, "Test_ProfileRank MD " + id, 1));
		play(round, alpha, charlie, 21, 20);
		play(round, charlie, delta, 30, 10);
		play(round, bravo, delta, 60, 10);
		play(matchdayRepository.save(new Matchday(placement, "Test_ProfileRank PL " + id, 50)), alpha, bravo, 30, 10);
		matchRepository.flush();
		var writer = mock(TemplateWriter.class);
		var generator = new TeamProfilePageGenerator(writer, new SiteSlugger(), teamRepository, raceLineupRepository,
				seasonDriverRepository, raceResultRepository, standingsService, seasonPhaseService, phaseTeamRepository,
				mock(SharedProfilePageGenerator.class), seasonTeamRepository,
				mock(org.ctc.domain.service.TeamStatsService.class));
		generator.setUploadDir(out.toString());
		var slugs = new SiteSlugs(teams.stream().collect(Collectors.toMap(Team::getId, team -> "team-" + team.getId())), Map.of(), List.of());

		// when
		generator.generate(new GenerationContext(out, season, "", "", false, null, slugs), new SiteGeneratorService.GenerationResult());

		// then
		var pages = ArgumentCaptor.forClass(Context.class);
		verify(writer, atLeastOnce()).write(eq("site/team-profile"), pages.capture(), any(), eq(out), eq(""), eq(""));
		assertThat(regularSummary(pages.getAllValues(), alpha)).as("Alpha ranks before Bravo on Buchholz").isEqualTo("2nd place, 3 pts");
		assertThat(regularSummary(pages.getAllValues(), bravo)).as("Bravo leads only on point difference").isEqualTo("3rd place, 3 pts");
	}

	private static String regularSummary(List<Context> pages, Team team) {
		var page = pages.stream().filter(context -> ((Team) context.getVariable("team")).getId().equals(team.getId()))
				.findFirst().orElseThrow();
		return ((List<?>) page.getVariable("phaseBreakdown")).stream().map(PhaseBreakdownEntry.class::cast)
				.filter(entry -> "Regular".equals(entry.label())).map(PhaseBreakdownEntry::summary).findFirst().orElseThrow();
	}

	private void play(Matchday matchday, Team home, Team away, int homeScore, int awayScore) {
		var match = testHelper.createMatch(matchday, home, away);
		match.setHomeScore(homeScore);
		match.setAwayScore(awayScore);
		matchRepository.save(match);
		testHelper.createRace(matchday, match);
	}
}
