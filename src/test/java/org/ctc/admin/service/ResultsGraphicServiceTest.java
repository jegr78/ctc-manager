package org.ctc.admin.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.service.ScoringService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ResultsGraphicServiceTest {

	private final ScoringService scoringService = mock(ScoringService.class);
	private final RaceLineupRepository raceLineupRepository = mock(RaceLineupRepository.class);
	@TempDir
	Path tempDir;

	private ResultsGraphicService createService() {
		return new ResultsGraphicService(null, org.mockito.Mockito.mock(org.ctc.domain.service.StandingsService.class), scoringService, raceLineupRepository, org.ctc.testsupport.TestTeamCards.stub(), tempDir.toString());
	}

	private RaceResult createResult(Race race, String psnId, String nickname, Team team, int position, int pointsTotal) {
		var driver = new Driver();
		driver.setId(UUID.randomUUID());
		driver.setPsnId(psnId);
		driver.setNickname(nickname);
		var result = new RaceResult(race, driver, position, position, false);
		result.setPointsTotal(pointsTotal);
		return result;
	}

    @Test void givenPlayoffWalkoverWithDetachedForfeiter_whenRenderingReversedRace_thenMarkCorrectParticipantWithoutDrivers() throws Exception {
        var season = new Season("Test playoff graphic"); season.setId(UUID.randomUUID());
        var phase = new SeasonPhase(season, PhaseType.PLAYOFF, PhaseLayout.BRACKET, 0);
        var day = new Matchday(phase, "Test final", 1);
        var home = new Team("Test home", "TestH"); home.setId(UUID.randomUUID());
        var away = new Team("Test away", "TestA"); away.setId(UUID.randomUUID());
        var forfeiter = new Team("Test home copy", "TestH"); forfeiter.setId(home.getId());
        var playoff = new Playoff(); playoff.setName("Test playoff"); playoff.setPhase(phase);
        var matchup = new PlayoffMatchup(new PlayoffRound(playoff, "Test final", 1), 0);
        matchup.setTeam1(home); matchup.setTeam2(away); matchup.setWalkoverTeam(forfeiter);
        var race = new Race(); race.setMatchday(day); race.setPlayoffMatchup(matchup);
        race.setHomeTeamOverride(away); race.setAwayTeamOverride(home); race.setMatch(new Match(day, home, away));
        var cards = tempDir.resolve("team-cards").resolve(season.getId().toString()); Files.createDirectories(cards);
        Files.write(cards.resolve("TestH.png"), new byte[]{1}); Files.write(cards.resolve("TestA.png"), new byte[]{1});
        Files.writeString(tempDir.resolve("results-template.html"), "<span th:text=\"${homeIsWalkover}\"></span><span th:text=\"${awayIsWalkover}\"></span><span th:text=\"${homeTotal}\"></span><span th:text=\"${awayTotal}\"></span><span th:text=\"${resultRows.size()}\"></span>");
        when(scoringService.calculateRaceTotals(race, away.getId())).thenReturn(RacePenaltyTotals.calculate(81,0,0,0));
        assertThat(createService().buildHtml(race)).contains("<span>false</span><span>true</span><span>81</span><span>0</span><span>0</span>");
    }

    @Test
    void givenDecidingLegTie_whenBuildHtml_thenWinnerAndTieBreakBadge() throws Exception {
        // given
        var fixture = tiedRace();
        when(scoringService.singleLegTieBreakWinner(fixture.race())).thenReturn(Optional.of(fixture.away()));
        Files.copy(Path.of("src/main/resources/templates/admin/results-render.html"), tempDir.resolve("results-template.html"));
        // when
        var html = createService().buildHtml(fixture.race());
        // then
        assertThat(html).as("badge on the away card").contains("TIE-BREAK");
        assertThat(html).as("cards including the matchday").contains(org.ctc.testsupport.TestTeamCards.AFTER).doesNotContain(org.ctc.testsupport.TestTeamCards.BEFORE);
        assertThat(org.jsoup.Jsoup.parse(html).select(".footer .team-total.winner").text()).as("away total marked").isEqualTo("40");
        assertThat(org.jsoup.Jsoup.parse(html).select(".footer .team-total.winner")).hasSize(1);
    }

    @Test
    void givenOtherLegOfTieBreakMatch_whenBuildHtml_thenNoBadge() throws Exception {
        // given
        var fixture = tiedRace();
        when(scoringService.singleLegTieBreakWinner(fixture.race())).thenReturn(Optional.empty());
        Files.writeString(tempDir.resolve("results-template.html"), "<span th:text=\"${homeIsWinner}\"></span><span th:text=\"${awayIsWinner}\"></span><span th:text=\"${homeIsTieBreakWinner}\"></span><span th:text=\"${awayIsTieBreakWinner}\"></span>");
        // when / then
        assertThat(createService().buildHtml(fixture.race())).contains("<span>false</span><span>false</span><span>false</span><span>false</span>");
    }

    private record TiedRace(Race race, Team away) { }

    private TiedRace tiedRace() throws IOException {
        var season = new Season("Test tie-break graphic"); season.setId(UUID.randomUUID());
        var day = org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(season, "Test round", 1);
        var home = new Team("Test home", "TBH"); home.setId(UUID.randomUUID());
        var away = new Team("Test away", "TBA"); away.setId(UUID.randomUUID());
        var race = new Race(); race.setId(UUID.randomUUID()); race.setMatchday(day); race.setMatch(new Match(day, home, away));
        race.getResults().add(createResult(race, "tb_away", "Away", away, 1, 20));
        race.getResults().add(createResult(race, "tb_home", "Home", home, 2, 20));
        var cards = tempDir.resolve("team-cards").resolve(season.getId().toString()); Files.createDirectories(cards);
        Files.write(cards.resolve("TBH.png"), new byte[]{1}); Files.write(cards.resolve("TBA.png"), new byte[]{1});
        when(scoringService.calculateRaceTotals(race, home.getId())).thenReturn(RacePenaltyTotals.calculate(40, 40, 0, 0));
        return new TiedRace(race, away);
    }

	@Test
	void givenRaceWithEvenTeams_whenBuildResultRows_thenRowsSortedByPointsDescending() {
		// given
		var service = createService();
		var homeTeam = new Team("Home", "HOM");
		homeTeam.setId(UUID.randomUUID());
		var awayTeam = new Team("Away", "AWY");
		awayTeam.setId(UUID.randomUUID());

		var race = new Race();
		race.setMatchday(seasonDay());
		race.setId(UUID.randomUUID());
		var match = new Match(org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(new Season("S"), "MD 1", 1), homeTeam, awayTeam);
		race.setMatch(match);

		var r1 = createResult(race, "HomeTop", "Nick_HT", homeTeam, 1, 20);
		var r2 = createResult(race, "HomeMid", "Nick_HM", homeTeam, 3, 14);
		var r3 = createResult(race, "AwayTop", "Nick_AT", awayTeam, 2, 17);
		var r4 = createResult(race, "AwayMid", "Nick_AM", awayTeam, 4, 12);
		race.getResults().addAll(List.of(r1, r2, r3, r4));

		when(scoringService.isDriverInTeam(eq(r1), any(), eq(homeTeam.getId()))).thenReturn(true);
		when(scoringService.isDriverInTeam(eq(r2), any(), eq(homeTeam.getId()))).thenReturn(true);
		when(scoringService.isDriverInTeam(eq(r3), any(), eq(homeTeam.getId()))).thenReturn(false);
		when(scoringService.isDriverInTeam(eq(r4), any(), eq(homeTeam.getId()))).thenReturn(false);

		// when
		var rows = service.buildResultRows(race);

		// then
		assertThat(rows).hasSize(6);
		assertThat(rows.get(0).homeDriver()).isEqualTo("HomeTop");
		assertThat(rows.get(0).homeNickname()).isEqualTo("Nick_HT");
		assertThat(rows.get(0).homePoints()).isEqualTo(20);
		assertThat(rows.get(0).awayDriver()).isEqualTo("AwayTop");
		assertThat(rows.get(0).awayNickname()).isEqualTo("Nick_AT");
		assertThat(rows.get(0).awayPoints()).isEqualTo(17);
		assertThat(rows.get(1).homeDriver()).isEqualTo("HomeMid");
		assertThat(rows.get(1).homeNickname()).isEqualTo("Nick_HM");
		assertThat(rows.get(1).homePoints()).isEqualTo(14);
		assertThat(rows.get(1).awayDriver()).isEqualTo("AwayMid");
		assertThat(rows.get(1).awayNickname()).isEqualTo("Nick_AM");
		assertThat(rows.get(1).awayPoints()).isEqualTo(12);
		assertThat(rows.get(2).homeDriver()).isEqualTo("n/a");
		assertThat(rows.get(2).awayDriver()).isEqualTo("n/a");
		assertThat(rows.get(2).homePoints()).isZero();
		assertThat(rows.get(2).awayPoints()).isZero();
	}

	@Test
	void givenDriversWithEqualPoints_whenBuildResultRows_thenTiebreakerByPosition() {
		// given
		var service = createService();
		var homeTeam = new Team("Home", "HOM");
		homeTeam.setId(UUID.randomUUID());
		var awayTeam = new Team("Away", "AWY");
		awayTeam.setId(UUID.randomUUID());

		var race = new Race();
		race.setMatchday(seasonDay());
		race.setId(UUID.randomUUID());
		var match = new Match(org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(new Season("S"), "MD 1", 1), homeTeam, awayTeam);
		race.setMatch(match);

		// Same points, different positions — lower position should come first
		var r1 = createResult(race, "HomeP3", "Nick_P3", homeTeam, 3, 15);
		var r2 = createResult(race, "HomeP1", "Nick_P1", homeTeam, 1, 15);
		race.getResults().addAll(List.of(r1, r2));

		when(scoringService.isDriverInTeam(eq(r1), any(), eq(homeTeam.getId()))).thenReturn(true);
		when(scoringService.isDriverInTeam(eq(r2), any(), eq(homeTeam.getId()))).thenReturn(true);

		// when
		var rows = service.buildResultRows(race);

		// then
		assertThat(rows).hasSize(6);
		assertThat(rows.get(0).homeDriver()).isEqualTo("HomeP1");
		assertThat(rows.get(1).homeDriver()).isEqualTo("HomeP3");
		assertThat(rows.get(2).homeDriver()).isEqualTo("n/a");
		assertThat(rows.get(2).homePoints()).isZero();
	}

	@Test
	void givenRaceWithUnevenTeams_whenBuildResultRows_thenLastRowHasEmptyAwaySlot() {
		// given
		var service = createService();
		var homeTeam = new Team("Home", "HOM");
		homeTeam.setId(UUID.randomUUID());
		var awayTeam = new Team("Away", "AWY");
		awayTeam.setId(UUID.randomUUID());

		var race = new Race();
		race.setMatchday(seasonDay());
		race.setId(UUID.randomUUID());
		var match = new Match(org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(new Season("S"), "MD 1", 1), homeTeam, awayTeam);
		race.setMatch(match);

		var r1 = createResult(race, "H1", "Nick_H1", homeTeam, 1, 20);
		var r2 = createResult(race, "H2", "Nick_H2", homeTeam, 2, 17);
		var r3 = createResult(race, "H3", "Nick_H3", homeTeam, 3, 14);
		var r4 = createResult(race, "A1", "Nick_A1", awayTeam, 4, 12);
		var r5 = createResult(race, "A2", "Nick_A2", awayTeam, 5, 10);
		race.getResults().addAll(List.of(r1, r2, r3, r4, r5));

		when(scoringService.isDriverInTeam(eq(r1), any(), eq(homeTeam.getId()))).thenReturn(true);
		when(scoringService.isDriverInTeam(eq(r2), any(), eq(homeTeam.getId()))).thenReturn(true);
		when(scoringService.isDriverInTeam(eq(r3), any(), eq(homeTeam.getId()))).thenReturn(true);
		when(scoringService.isDriverInTeam(eq(r4), any(), eq(homeTeam.getId()))).thenReturn(false);
		when(scoringService.isDriverInTeam(eq(r5), any(), eq(homeTeam.getId()))).thenReturn(false);

		// when
		var rows = service.buildResultRows(race);

		// then
		assertThat(rows).hasSize(6);
		assertThat(rows.get(2).homeDriver()).isEqualTo("H3");
		assertThat(rows.get(2).homeNickname()).isEqualTo("Nick_H3");
		assertThat(rows.get(2).homePoints()).isEqualTo(14);
		assertThat(rows.get(2).awayDriver()).isEqualTo("n/a");
		assertThat(rows.get(2).awayNickname()).isEmpty();
		assertThat(rows.get(2).awayPoints()).isZero();
		assertThat(rows.get(3).homeDriver()).isEqualTo("n/a");
		assertThat(rows.get(3).awayDriver()).isEqualTo("n/a");
		assertThat(rows.get(5).homeDriver()).isEqualTo("n/a");
		assertThat(rows.get(5).awayDriver()).isEqualTo("n/a");
	}

	@Test
	void givenDriverWithoutNickname_whenBuildResultRows_thenFallsBackToPsnId() {
		// given
		var service = createService();
		var homeTeam = new Team("Home", "HOM");
		homeTeam.setId(UUID.randomUUID());
		var awayTeam = new Team("Away", "AWY");
		awayTeam.setId(UUID.randomUUID());

		var race = new Race();
		race.setMatchday(seasonDay());
		race.setId(UUID.randomUUID());
		var match = new Match(org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(new Season("S"), "MD 1", 1), homeTeam, awayTeam);
		race.setMatch(match);

		var r1 = createResult(race, "HomeNoNick", "", homeTeam, 1, 20);
		var r2 = createResult(race, "AwayNoNick", "", awayTeam, 2, 17);
		race.getResults().addAll(List.of(r1, r2));

		when(scoringService.isDriverInTeam(eq(r1), any(), eq(homeTeam.getId()))).thenReturn(true);
		when(scoringService.isDriverInTeam(eq(r2), any(), eq(homeTeam.getId()))).thenReturn(false);

		// when
		var rows = service.buildResultRows(race);

		// then
		assertThat(rows).hasSize(6);
		assertThat(rows.get(0).homeNickname()).isEqualTo("HomeNoNick");
		assertThat(rows.get(0).awayNickname()).isEqualTo("AwayNoNick");
	}

	@Test
	void givenGuestResult_whenBuildResultRows_thenGuestFlagSetFromRaceLineup() {
		// given
		var service = createService();
		var homeTeam = new Team("Home", "HOM");
		homeTeam.setId(UUID.randomUUID());
		var awayTeam = new Team("Away", "AWY");
		awayTeam.setId(UUID.randomUUID());

		var race = new Race();
		race.setMatchday(seasonDay());
		race.setId(UUID.randomUUID());
		var match = new Match(org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(new Season("S"), "MD 1", 1), homeTeam, awayTeam);
		race.setMatch(match);

		var r1 = createResult(race, "HomeGuest", "Nick_HG", homeTeam, 1, 20);
		var r2 = createResult(race, "AwayReg", "Nick_AR", awayTeam, 2, 17);
		race.getResults().addAll(List.of(r1, r2));

		when(scoringService.isDriverInTeam(eq(r1), any(), eq(homeTeam.getId()))).thenReturn(true);
		when(scoringService.isDriverInTeam(eq(r2), any(), eq(homeTeam.getId()))).thenReturn(false);

		when(raceLineupRepository.findByRaceId(race.getId())).thenReturn(List.of(
				new RaceLineup(race, r1.getDriver(), homeTeam, true), new RaceLineup(race, r2.getDriver(), awayTeam, false)));

		// when
		var rows = service.buildResultRows(race);

		// then
		assertThat(rows.get(0).homeIsGuest()).isTrue();
		assertThat(rows.get(0).awayIsGuest()).isFalse();
		assertThat(rows.get(1).homeIsGuest()).isFalse();
		assertThat(rows.get(1).awayIsGuest()).isFalse();
	}

	@Test
	void givenRaceWithNoTeams_whenGenerateResults_thenThrowsIllegalState() {
		// given
		var service = createService();
		var race = new Race();
		race.setMatchday(seasonDay());

		// when / then
		assertThatThrownBy(() -> service.generateResults(race))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("no teams");
	}

	@Test
	void whenNoCustomTemplate_thenHasCustomTemplateReturnsFalse() {
		// when / then
		var service = createService();
		assertThat(service.hasCustomTemplate()).isFalse();
	}

	@Test
	void givenCustomTemplate_whenHasCustomTemplate_thenReturnsTrue() throws IOException {
		// given
		var service = createService();
		Files.writeString(tempDir.resolve("results-template.html"), "<html>custom</html>");

		// when / then
		assertThat(service.hasCustomTemplate()).isTrue();
	}

	@Test
	void whenLoadTemplate_thenReturnsDefaultTemplate() throws IOException {
		// when
		var service = createService();
		String template = service.loadTemplate();

		// then
		assertThat(template).contains("resultRows");
	}

	@Test
	void givenCustomTemplate_whenLoadTemplate_thenReturnsCustomContent() throws IOException {
		// given
		var service = createService();
		String customContent = "<html>custom results template</html>";
		Files.writeString(tempDir.resolve("results-template.html"), customContent);

		// when
		String template = service.loadTemplate();

		// then
		assertThat(template).isEqualTo(customContent);
	}

	@Test
	void givenTemplateContent_whenSaveTemplate_thenWritesFile() throws IOException {
		// given
		var service = createService();
		String content = "<html>saved template</html>";

		// when
		service.saveTemplate(content);

		// then
		assertThat(Files.readString(tempDir.resolve("results-template.html"))).isEqualTo(content);
	}

	@Test
	void givenCustomTemplate_whenResetTemplate_thenDeletesFile() throws IOException {
		// given
		var service = createService();
		Files.writeString(tempDir.resolve("results-template.html"), "<html>custom</html>");

		// when
		service.resetTemplate();

		// then
		assertThat(service.hasCustomTemplate()).isFalse();
	}

	private static Matchday seasonDay() {
		var day = new Matchday();
		day.setPhase(new SeasonPhase(new Season(), PhaseType.REGULAR, PhaseLayout.LEAGUE, 0));
		return day;
	}
}
