package org.ctc.admin.service;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.service.BracketSeeds;
import org.ctc.domain.service.PhaseTestFixtures;
import org.ctc.domain.service.StandingsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class OverlayGraphicServiceTest {

	@TempDir
	Path tempDir;

	private final BracketSeeds bracketSeeds = mock(BracketSeeds.class);

	private OverlayGraphicService createService() {
		return new OverlayGraphicService(null, null, null, null, tempDir.toString());
	}

	private OverlayGraphicService createServiceWithoutBrowser(TemplateEngine templateEngine,
	                                                          StandingsService standingsService,
	                                                          SeasonTeamRepository seasonTeamRepository) {
		return new OverlayGraphicService(templateEngine, standingsService, seasonTeamRepository, bracketSeeds, tempDir.toString()) {
			@Override
			protected void renderScreenshotTransparent(String html, Path outputFile) {
			}
		};
	}

	@Test
	void givenTeamNameWithMarkup_whenFormattedForTheOverlay_thenMarkupIsEscapedAndLineBreaksStay() {
		// when
		String html = OverlayGraphicService.formatTeamNameHtml("<img src=x onerror=alert(1)> R&D \"Racing\" Team");

		// then
		assertThat(html).as("escaped words, one per line for the first two")
				.isEqualTo("&lt;img<br>src=x<br>onerror=alert(1)&gt; R&amp;D &quot;Racing&quot; Team");
	}

	@Test
	void givenShortTeamName_whenFormattedForTheOverlay_thenEachWordIsOnItsOwnLine() {
		// when / then
		assertThat(OverlayGraphicService.formatTeamNameHtml("Team <b>Red</b>")).as("short name")
				.isEqualTo("Team<br>&lt;b&gt;Red&lt;/b&gt;");
	}

	@Test
	void givenRaceWithNoTeams_whenGenerateOverlay_thenThrowsIllegalState() {
		// given
		var service = createService();
		var race = new Race();

		// when / then
		assertThatThrownBy(() -> service.generateOverlay(race))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("no teams");
	}

	@Test
	void givenNoCustomTemplate_whenHasCustomTemplate_thenReturnsFalse() {
		// given
		var service = createService();

		// when / then
		assertThat(service.hasCustomTemplate()).isFalse();
	}

	@Test
	void givenNoCustomTemplate_whenSaveTemplate_thenCustomTemplateExistsAndCanBeLoaded() throws IOException {
		// given
		var service = createService();

		// when
		service.saveTemplate("<html>custom overlay</html>");

		// then
		assertThat(service.hasCustomTemplate()).isTrue();
		assertThat(service.loadTemplate()).isEqualTo("<html>custom overlay</html>");
	}

	@Test
	void givenSavedCustomTemplate_whenResetTemplate_thenNoCustomTemplateExists() throws IOException {
		// given
		var service = createService();
		service.saveTemplate("<html>custom overlay</html>");

		// when
		service.resetTemplate();

		// then
		assertThat(service.hasCustomTemplate()).isFalse();
	}

	@Test
	void whenLoadDefaultTemplate_thenReturnsNonEmptyHtml() throws IOException {
		// given
		var service = createService();

		// when
		String template = service.loadDefaultTemplate();

		// then
		assertThat(template).isNotEmpty();
		assertThat(template).contains("transparent");
		assertThat(template).contains("1920px");
	}

	@Test
	void givenLeagueRace_whenGenerateOverlay_thenStandingsCalledWithPhaseIdAndNullGroup() throws Exception {
		// given
		var standingsService = mock(StandingsService.class);
		var seasonTeamRepository = mock(SeasonTeamRepository.class);
		var templateEngine = mock(TemplateEngine.class);
		when(templateEngine.process(anyString(), any(Context.class))).thenReturn("<html></html>");
		var service = createServiceWithoutBrowser(templateEngine, standingsService, seasonTeamRepository);

		var season = new Season("Test", 2026, 1);
		season.setId(UUID.randomUUID());
		var home = new Team("H", "H"); home.setId(UUID.randomUUID());
		var away = new Team("A", "A"); away.setId(UUID.randomUUID());
		season.addTeam(home); season.addTeam(away);
		var matchday = PhaseTestFixtures.matchdayInRegularPhase(season, "MD1", 1);
		matchday.setId(UUID.randomUUID());
		var race = new Race();
		race.setId(UUID.randomUUID());
		race.setMatchday(matchday);
		race.setHomeTeamOverride(home);
		race.setAwayTeamOverride(away);
		when(seasonTeamRepository.findBySeasonId(season.getId())).thenReturn(List.copyOf(season.getSeasonTeams()));
		when(standingsService.standingsBefore(eq(matchday), isNull())).thenReturn(List.of());

		// when
		service.generateOverlay(race);

		// then
		verify(standingsService).standingsBefore(eq(matchday), isNull());
	}

	@Test
	void givenReplacedTeamAndNewTeam_whenGenerateOverlay_thenOnlyTheSuccessorsRecordIsShown() throws Exception {
		// given
		var standingsService = mock(StandingsService.class);
		var templateEngine = mock(TemplateEngine.class);
		when(templateEngine.process(anyString(), any(Context.class))).thenReturn("<html></html>");
		var service = createServiceWithoutBrowser(templateEngine, standingsService, mock(SeasonTeamRepository.class));
		var season = new Season("Test", 2026, 1);
		season.setId(UUID.randomUUID());
		var teams = java.util.stream.Stream.of("OLD", "AWY", "NEW").map(name -> new Team(name, name)).toList();
		teams.forEach(team -> team.setId(UUID.randomUUID()));
		teams.forEach(season::addTeam);
		season.getSeasonTeams().get(0).setSuccessor(season.getSeasonTeams().get(2));
		var race = new Race();
		race.setId(UUID.randomUUID());
		race.setMatchday(PhaseTestFixtures.matchdayInRegularPhase(season, "MD2", 2));
		race.setHomeTeamOverride(teams.get(0));
		race.setAwayTeamOverride(teams.get(1));
		var record = new StandingsService.TeamStanding(teams.get(2));
		record.addWin();
		when(standingsService.standingsBefore(race.getMatchday(), null)).thenReturn(List.of(record));

		// when
		service.generateOverlay(race);

		// then
		var context = org.mockito.ArgumentCaptor.forClass(Context.class);
		verify(templateEngine).process(anyString(), context.capture());
		assertThat(context.getValue().getVariable("homeTeamLine")).as("record of the successor").isEqualTo("1-0-0");
		assertThat(context.getValue().getVariable("homeRecord")).as("saved custom templates").isEqualTo("1-0-0");
		assertThat(context.getValue().getVariable("awayTeamLine")).as("team without a result").isNull();
	}

	@Test
	void givenBracketRace_whenGenerateOverlay_thenTheStoredSeedIsShownAndNeverARecord() throws Exception {
		// given
		var standingsService = mock(StandingsService.class);
		var seasonTeamRepository = mock(SeasonTeamRepository.class);
		var templateEngine = mock(TemplateEngine.class);
		when(templateEngine.process(anyString(), any(Context.class))).thenReturn("<html></html>");
		var service = createServiceWithoutBrowser(templateEngine, standingsService, seasonTeamRepository);

		var season = new Season("Test", 2026, 1);
		season.setId(UUID.randomUUID());
		var home = new Team("H", "H"); home.setId(UUID.randomUUID());
		var away = new Team("A", "A"); away.setId(UUID.randomUUID());
		var regular = PhaseTestFixtures.groupsRegularPhase(season, null, null, "Group A", "Group B");
		var playoff = PhaseTestFixtures.playoffPhase(season, "Test Playoffs", null, null);
		season.getPhases().addAll(List.of(regular, playoff));
		var round = new org.ctc.domain.model.PlayoffRound();
		round.setBestOfLegs(2);
		var matchup = new PlayoffMatchup(round, 0);
		matchup.setTeam1(home);
		matchup.setTeam2(away);
		var race = new Race();
		race.setId(UUID.randomUUID());
		race.setMatchday(new Matchday(playoff, "Final - Race 1", 0));
		race.setPlayoffMatchup(matchup);
		when(bracketSeeds.of(race.getMatchday())).thenReturn(java.util.Map.of(home.getId(), 10));

		// when
		service.generateOverlay(race);

		// then
		var context = org.mockito.ArgumentCaptor.forClass(Context.class);
		verify(templateEngine).process(anyString(), context.capture());
		assertThat(context.getValue().getVariable("homeTeamLine")).as("stored seed").isEqualTo("Seed 10");
		assertThat(context.getValue().getVariable("awayTeamLine")).as("team without a stored seed").isNull();
		verify(standingsService, never()).standingsBefore(any(), any());
		verify(standingsService, never()).calculateStandings(any(), any());
		assertThat(context.getValue().getVariable("matchdayTitle")).isEqualTo("Final");
		assertThat(context.getValue().getVariable("raceNumber")).isEqualTo("Race 1");
	}

	@Test
	void givenGroupsLayoutRace_whenGenerateOverlay_thenStandingsCalledWithPhaseAndMatchdayGroup() throws Exception {
		// given
		var standingsService = mock(StandingsService.class);
		var seasonTeamRepository = mock(SeasonTeamRepository.class);
		var templateEngine = mock(TemplateEngine.class);
		when(templateEngine.process(anyString(), any(Context.class))).thenReturn("<html></html>");
		var service = createServiceWithoutBrowser(templateEngine, standingsService, seasonTeamRepository);

		var season = new Season("Test", 2026, 1);
		season.setId(UUID.randomUUID());
		var home = new Team("H", "H"); home.setId(UUID.randomUUID());
		var away = new Team("A", "A"); away.setId(UUID.randomUUID());
		season.addTeam(home); season.addTeam(away);
		var matchday = PhaseTestFixtures.matchdayInRegularPhase(season, "MD1", 1);
		matchday.setId(UUID.randomUUID());
		var group = new SeasonPhaseGroup(matchday.getPhase(), "Group A", 0);
		group.setId(UUID.randomUUID());
		matchday.setGroup(group);
		var race = new Race();
		race.setId(UUID.randomUUID());
		race.setMatchday(matchday);
		race.setHomeTeamOverride(home);
		race.setAwayTeamOverride(away);
		when(seasonTeamRepository.findBySeasonId(season.getId())).thenReturn(List.copyOf(season.getSeasonTeams()));
		when(standingsService.standingsBefore(eq(matchday), isNull())).thenReturn(List.of());
		when(standingsService.groupNameOf(race)).thenReturn("Group A");

		// when
		service.generateOverlay(race);

		// then
		verify(standingsService).standingsBefore(eq(matchday), isNull());
		var context = org.mockito.ArgumentCaptor.forClass(Context.class);
		verify(templateEngine).process(anyString(), context.capture());
		assertThat(context.getValue().getVariable("matchdayTitle")).isEqualTo("MD1 · Group A");
		assertThat(context.getValue().getVariable("raceNumber")).as("only race").isNull();
	}

	@ParameterizedTest
	@CsvSource({"MD 1,,large", "Quarterfinal 4,,alone", "MD 1,Race 2,''", "Places 9-12 - Match 2,,alone counted", "Places 5-8 - Match 2,Race 2,counted", "Test-Season Relegation Matchday 10 · Group 1,Race 2,long",
			"Test-Season Relegation Playoff - Match 10 · Group 1,Race 2,long", "Night - Match 2,Race 2,''"})
	void givenHeader_whenTitleClass_thenTheSizeFollowsLengthAndNumber(String matchday, String race, String expected) {
		// given
		var header = new AbstractGraphicService.RaceHeader(matchday, race);

		// when / then
		assertThat(OverlayGraphicService.titleClass(header)).isEqualTo(expected);
	}
}
