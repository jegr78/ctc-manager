package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.discord.model.DiscordPostType;
import org.ctc.domain.exception.GraphicRenderException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.service.PhaseTestFixtures;
import org.ctc.domain.service.ScoringService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

class ProvisionalScoresGraphicServiceTest {

	private final ScoringService scoringService = mock(ScoringService.class);
	private final RaceLineupRepository raceLineupRepository = mock(RaceLineupRepository.class);
	private final TemplateEngine templateEngine = mock(TemplateEngine.class);
	private final PlaywrightScreenshotter screenshotter = mock(PlaywrightScreenshotter.class);

	@TempDir
	Path tempDir;

	private ProvisionalScoresGraphicService createService() {
		when(templateEngine.process(anyString(), any(Context.class))).thenReturn("<html><body>provisional</body></html>");
		when(screenshotter.apply(anyString())).thenReturn(new byte[]{0x01, 0x02, 0x03});
		return new ProvisionalScoresGraphicService(templateEngine, org.mockito.Mockito.mock(org.ctc.domain.service.StandingsService.class), scoringService, raceLineupRepository, org.ctc.testsupport.TestTeamCards.stub(), tempDir.toString(), screenshotter);
	}

	private Race createValidRace(UUID seasonId, Team homeTeam, Team awayTeam, int homeDrivers, int awayDrivers) throws IOException {
		Season season = new Season(String.valueOf(seasonId));
		season.setId(seasonId);
		Matchday matchday = PhaseTestFixtures.matchdayInRegularPhase(season, "MD 1", 1);
		Match match = new Match(matchday, homeTeam, awayTeam);
		match.setRaces(new ArrayList<>());

		Race race = new Race();
		race.setId(UUID.randomUUID());
		race.setMatchday(matchday);
		race.setMatch(match);
		match.getRaces().add(race);
		match.getRaces().add(new Race());

		for (int i = 0; i < homeDrivers; i++) {
			RaceResult r = newResult(race, i + 1, false, 25 - i, 5 - i, i == 0 ? 1 : 0);
			race.getResults().add(r);
			when(scoringService.isDriverInTeam(eq(r), any(), eq(homeTeam.getId()))).thenReturn(true);
		}
		for (int i = 0; i < awayDrivers; i++) {
			RaceResult r = newResult(race, homeDrivers + i + 1, false, 18 - i, 4 - i, 0);
			race.getResults().add(r);
			when(scoringService.isDriverInTeam(eq(r), any(), eq(homeTeam.getId()))).thenReturn(false);
		}

        when(scoringService.calculateRaceTotals(race, homeTeam.getId())).thenAnswer(call -> {
            int homePoints = 0, awayPoints = 0;
            for (var result : race.getResults()) {
                if (scoringService.isDriverInTeam(result, race.getId(), homeTeam.getId())) homePoints += result.getPointsTotal();
                else awayPoints += result.getPointsTotal();
            }
            return org.ctc.domain.model.RacePenaltyTotals.calculate(homePoints, awayPoints, 0, 0);
        });
		writeFakeCard(seasonId, homeTeam.getShortName());
		writeFakeCard(seasonId, awayTeam.getShortName());
		return race;
	}

	private Race createSingleRaceMatch(UUID seasonId, Team homeTeam, Team awayTeam) throws IOException {
		Season season = new Season(String.valueOf(seasonId));
		season.setId(seasonId);
		Matchday matchday = PhaseTestFixtures.matchdayInRegularPhase(season, "MD 1", 1);
		Match match = new Match(matchday, homeTeam, awayTeam);
		match.setRaces(new ArrayList<>());

		Race race = new Race();
		race.setId(UUID.randomUUID());
		race.setMatchday(matchday);
		race.setMatch(match);
		match.getRaces().add(race);

		RaceResult home = newResult(race, 1, false, 25, 5, 1);
		race.getResults().add(home);
		when(scoringService.isDriverInTeam(eq(home), any(), eq(homeTeam.getId()))).thenReturn(true);
		RaceResult away = newResult(race, 2, false, 18, 4, 0);
		race.getResults().add(away);
		when(scoringService.isDriverInTeam(eq(away), any(), eq(homeTeam.getId()))).thenReturn(false);

        when(scoringService.calculateRaceTotals(race, homeTeam.getId())).thenAnswer(call -> {
            int homePoints = 0, awayPoints = 0;
            for (var result : race.getResults()) {
                if (scoringService.isDriverInTeam(result, race.getId(), homeTeam.getId())) homePoints += result.getPointsTotal();
                else awayPoints += result.getPointsTotal();
            }
            return org.ctc.domain.model.RacePenaltyTotals.calculate(homePoints, awayPoints, 0, 0);
        });
		writeFakeCard(seasonId, homeTeam.getShortName());
		writeFakeCard(seasonId, awayTeam.getShortName());
		return race;
	}

	private RaceResult newResult(Race race, int position, boolean fastestLap, int ptsRace, int ptsQuali, int ptsFl) {
		Driver driver = new Driver();
		driver.setId(UUID.randomUUID());
		driver.setPsnId("Driver" + position);
		RaceResult result = new RaceResult(race, driver, position, position, fastestLap);
		result.setPointsRace(ptsRace);
		result.setPointsQuali(ptsQuali);
		result.setPointsFl(ptsFl);
		result.setPointsTotal(ptsRace + ptsQuali + ptsFl);
		return result;
	}

	private void writeFakeCard(UUID seasonId, String shortName) throws IOException {
		Path cardDir = tempDir.resolve("team-cards").resolve(seasonId.toString());
		Files.createDirectories(cardDir);
		Files.write(cardDir.resolve(shortName + ".png"), new byte[]{(byte) 0x89, 'P', 'N', 'G'});
	}

	private Team team(String name, String shortName) {
		Team t = new Team(name, shortName);
		t.setId(UUID.randomUUID());
		return t;
	}

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void givenHistoricalPlayoffWalkover_whenRenderingProvisionalScores_thenRejectTeamOnlyResult(boolean file) {
        var race = new Race(); var matchup = new org.ctc.domain.model.PlayoffMatchup();
        matchup.setWalkoverTeam(new Team("Test forfeiter", "Test forfeiter")); race.setPlayoffMatchup(matchup);
        assertThatThrownBy(() -> { if (file) createService().generateProvisionalFile(race); else createService().generateProvisional(race, 1); })
                .isInstanceOf(org.ctc.domain.exception.BusinessRuleException.class).hasMessageContaining("Walkover");
    }

	@Test
	void whenRaceHasNoResults_thenThrowsIllegalStateException() {
		// given
		var service = createService();
		Race race = new Race();
		race.setId(UUID.randomUUID());

		// when / then
		assertThatThrownBy(() -> service.generateProvisional(race, 1))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("No results for this race");
	}

	@Test
	void whenRaceHasNoHomeTeam_thenThrowsIllegalStateException() throws IOException {
		// given
		var service = createService();
		Team awayTeam = team("Away", "AWY");
		Race race = new Race();
		race.setId(UUID.randomUUID());
		Season season = new Season("S");
		season.setId(UUID.randomUUID());
		Matchday matchday = PhaseTestFixtures.matchdayInRegularPhase(season, "MD 1", 1);
		race.setMatchday(matchday);
		race.setAwayTeamOverride(awayTeam);
		race.getResults().add(newResult(race, 1, false, 25, 5, 1));

		// when / then
		assertThatThrownBy(() -> service.generateProvisional(race, 1))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("Race has no home team");
	}

	@Test
	void whenRaceHasNoAwayTeam_thenThrowsIllegalStateException() {
		// given
		var service = createService();
		Team homeTeam = team("Home", "HOM");
		Race race = new Race();
		race.setId(UUID.randomUUID());
		Season season = new Season("S");
		season.setId(UUID.randomUUID());
		Matchday matchday = PhaseTestFixtures.matchdayInRegularPhase(season, "MD 1", 1);
		race.setMatchday(matchday);
		race.setHomeTeamOverride(homeTeam);
		race.getResults().add(newResult(race, 1, false, 25, 5, 1));

		// when / then
		assertThatThrownBy(() -> service.generateProvisional(race, 1))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("Race has no away team");
	}

	@Test
	void givenBrowserThatDrawsNothing_whenGenerated_thenTheMessageForTheAdminStays() throws IOException {
		// given
		var service = createService();
		var notDrawn = new GraphicRenderException("The browser could not draw the graphic. Try again.", null);
		when(screenshotter.apply(anyString())).thenThrow(new UncheckedIOException(notDrawn));
		Race race = createValidRace(UUID.randomUUID(), team("Home", "HOM"), team("Away", "AWY"), 2, 2);

		// when / then
		assertThatThrownBy(() -> service.generateProvisional(race, 1)).isSameAs(notDrawn);
	}

	@Test
	void whenValidRace_thenReturnsNonEmptyByteArray() throws IOException {
		// given
		var service = createService();
		Team homeTeam = team("Home", "HOM");
		Team awayTeam = team("Away", "AWY");
		Race race = createValidRace(UUID.randomUUID(), homeTeam, awayTeam, 2, 2);

		// when
		byte[] result = service.generateProvisional(race, 1);

		// then
		assertThat(result).isNotEmpty();
		verify(screenshotter, atLeastOnce()).apply(anyString());
	}

	@Test
	@SuppressWarnings("unchecked")
	void whenValidRace_thenTemplateContextIncludesRaceLabelAndExpectedVariables() throws IOException {
		// given
		var service = createService();
		Team homeTeam = team("Home", "HOM");
		Team awayTeam = team("Away", "AWY");
		Race race = createValidRace(UUID.randomUUID(), homeTeam, awayTeam, 2, 2);

		// when
		service.generateProvisional(race, 3);

		// then
		ArgumentCaptor<Context> captor = ArgumentCaptor.forClass(Context.class);
		verify(templateEngine).process(eq("admin/provisional-scores-render"), captor.capture());
		Context ctx = captor.getValue();
		assertThat(ctx.getVariable("raceLabel")).isEqualTo("Race 3");
		var homeRows = (List<ProvisionalScoresGraphicService.ProvisionalRow>) ctx.getVariable("homeRows");
		var awayRows = (List<ProvisionalScoresGraphicService.ProvisionalRow>) ctx.getVariable("awayRows");
		assertThat(homeRows).hasSize(6);
		assertThat(awayRows).hasSize(6);
		assertThat(homeRows.get(5).driverName()).isEqualTo("n/a");
		assertThat(homeRows.get(5).total()).isZero();
		assertThat(awayRows.get(5).driverName()).isEqualTo("n/a");
		assertThat(awayRows.get(5).total()).isZero();
		assertThat((int) ctx.getVariable("homeOverallTotal")).isEqualTo(59);
		assertThat((int) ctx.getVariable("awayOverallTotal")).isEqualTo(42);
		assertThat(ctx.getVariable("homeTeamName")).isEqualTo("Home");
		assertThat(ctx.getVariable("awayTeamName")).isEqualTo("Away");
		assertThat(ctx.getVariable("homeCardBase64")).as("card before the matchday").isEqualTo(org.ctc.testsupport.TestTeamCards.BEFORE);
		assertThat(ctx.getVariable("awayCardBase64")).as("card before the matchday").isEqualTo(org.ctc.testsupport.TestTeamCards.BEFORE);
		assertThat(ctx.getVariable("ctcLogoBase64")).isNotNull();
		assertThat(ctx.getVariable("fontBase64")).isNotNull();
		assertThat(ctx.getVariable("seasonYear")).isNotNull();
		assertThat(ctx.getVariable("matchdayName")).isEqualTo("MD 1");
	}

	@Test
	@SuppressWarnings("unchecked")
	void givenGuestResult_whenBuildContext_thenProvisionalRowGuestFlagSet() throws IOException {
		// given
		var service = createService();
		Team homeTeam = team("Home", "HOM");
		Team awayTeam = team("Away", "AWY");
		Race race = createValidRace(UUID.randomUUID(), homeTeam, awayTeam, 2, 2);
		RaceResult firstHome = race.getResults().get(0);
		when(raceLineupRepository.findByRaceIdAndDriverId(race.getId(), firstHome.getDriver().getId()))
				.thenReturn(Optional.of(new RaceLineup(race, firstHome.getDriver(), homeTeam, true)));

		// when
		Context ctx = service.buildContext(race, 1, homeTeam, awayTeam);

		// then
		var homeRows = (List<ProvisionalScoresGraphicService.ProvisionalRow>) ctx.getVariable("homeRows");
		var awayRows = (List<ProvisionalScoresGraphicService.ProvisionalRow>) ctx.getVariable("awayRows");
		assertThat(homeRows.get(0).isGuest()).isTrue();
		assertThat(homeRows.get(1).isGuest()).isFalse();
		assertThat(awayRows.get(0).isGuest()).isFalse();
		assertThat(homeRows.get(5).isGuest()).isFalse();
	}

	@Test
	void discordPostType_containsProvisionalScores() {
		// when / then
		assertThat(DiscordPostType.valueOf("PROVISIONAL_SCORES")).isEqualTo(DiscordPostType.PROVISIONAL_SCORES);
	}

	@Test
	void givenALegThatStartsAfterItsSuccessorInTheList_whenTheFileIsGenerated_thenItsLabelFollowsTheSharedLegOrder() throws IOException {
		// given
		var service = createService();
		Race race = createValidRace(UUID.randomUUID(), team("Home", "HOM"), team("Away", "AWY"), 1, 1);
		race.getMatch().getRaces().getLast().setDateTime(java.time.Instant.parse("2035-01-10T20:00:00Z"));

		// when
		service.generateProvisionalFile(race);

		// then
		ArgumentCaptor<Context> captor = ArgumentCaptor.forClass(Context.class);
		verify(templateEngine).process(eq("admin/provisional-scores-render"), captor.capture());
		assertThat(captor.getValue().getVariable("raceLabel")).as("undated race after the dated one").isEqualTo("Race 2");
	}

	@Test
	void givenSameRaceTwice_whenGenerateProvisionalWithSameIndex_thenSameRaceLabel() throws IOException {
		// given
		var service = createService();
		Team homeTeam = team("Home", "HOM");
		Team awayTeam = team("Away", "AWY");
		Race race = createValidRace(UUID.randomUUID(), homeTeam, awayTeam, 2, 2);

		// when
		service.generateProvisional(race, 2);
		service.generateProvisional(race, 2);

		// then
		ArgumentCaptor<Context> captor = ArgumentCaptor.forClass(Context.class);
		verify(templateEngine, times(2)).process(eq("admin/provisional-scores-render"), captor.capture());
		List<Context> contexts = captor.getAllValues();
		assertThat(contexts).hasSize(2);
		assertThat(contexts.get(0).getVariable("raceLabel")).isEqualTo("Race 2");
		assertThat(contexts.get(1).getVariable("raceLabel")).isEqualTo("Race 2");
	}

	@Test
	void givenSecondLegOfPlayoffMatchup_whenRendering_thenRaceLabelNamesTheLeg() throws IOException {
		// given
		var service = createService();
		var seasonId = UUID.randomUUID();
		var home = team("Home Team", "HOM");
		var away = team("Away Team", "AWY");
		var race = createSingleRaceMatch(seasonId, home, away);
		race.setMatch(null);
		race.setDateTime(java.time.Instant.parse("2026-12-06T20:00:00Z"));
		var first = new Race();
		first.setId(UUID.randomUUID());
		first.setDateTime(java.time.Instant.parse("2026-12-05T20:00:00Z"));
		var matchup = new org.ctc.domain.model.PlayoffMatchup(new org.ctc.domain.model.PlayoffRound(), 0);
		matchup.getRaces().addAll(List.of(first, race));
		race.setPlayoffMatchup(matchup);
		race.setHomeTeamOverride(home);
		race.setAwayTeamOverride(away);

		// when
		service.draftHtml(race, race.getResults());

		// then
		ArgumentCaptor<Context> captor = ArgumentCaptor.forClass(Context.class);
		verify(templateEngine).process(anyString(), captor.capture());
		assertThat(captor.getValue().getVariable("raceLabel")).as("leg of the playoff matchup").isEqualTo("Race 2");
		assertThat(captor.getValue().getVariable("matchdayContext")).isEqualTo(race.getMatchday().getLabel() + " · Race 2");
	}

	@Test
	void givenSingleRaceMatch_whenBuildContext_thenRaceLabelIsNull() throws IOException {
		// given
		var service = createService();
		Team homeTeam = team("Home", "HOM");
		Team awayTeam = team("Away", "AWY");
		Race race = createSingleRaceMatch(UUID.randomUUID(), homeTeam, awayTeam);

		// when
		service.generateProvisional(race, 1);

		// then
		ArgumentCaptor<Context> captor = ArgumentCaptor.forClass(Context.class);
		verify(templateEngine).process(eq("admin/provisional-scores-render"), captor.capture());
		assertThat(captor.getValue().getVariable("raceLabel")).isNull();
	}
}
