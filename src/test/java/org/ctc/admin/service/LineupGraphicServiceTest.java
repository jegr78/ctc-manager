package org.ctc.admin.service;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.PlayoffSeedRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.service.PhaseTestFixtures;
import org.ctc.domain.service.StandingsService;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.api.io.TempDir;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class LineupGraphicServiceTest {

	@TempDir
	Path tempDir;

	private LineupGraphicService createService() {
		return new LineupGraphicService(null, null, null, null, org.ctc.testsupport.TestTeamCards.stub(), tempDir.toString());
	}

	@Test
	void givenRaceWithNoTeams_whenGenerateLineup_thenThrowsIllegalState() {
		// given
		var service = createService();
		var race = new Race();

		// when / then
		assertThatThrownBy(() -> service.generateLineup(race))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("no teams");
	}

	@Test
	void givenEvenLineupWithHomeAndAwayDrivers_whenBuildPairings_thenMatchesByIndex() {
		// given
		var service = createService();
		var homeTeam = new Team("Home", "HOM");
		homeTeam.setId(UUID.randomUUID());
		var awayTeam = new Team("Away", "AWY");
		awayTeam.setId(UUID.randomUUID());

		var race = new Race();
		var driverA = new Driver();
		driverA.setPsnId("HomeDriver1");
		driverA.setNickname("Nick_H1");
		var driverB = new Driver();
		driverB.setPsnId("HomeDriver2");
		driverB.setNickname("Nick_H2");
		var driverC = new Driver();
		driverC.setPsnId("AwayDriver1");
		driverC.setNickname("Nick_A1");
		var driverD = new Driver();
		driverD.setPsnId("AwayDriver2");
		driverD.setNickname("Nick_A2");

		var lineups = List.of(
				new RaceLineup(race, driverA, homeTeam),
				new RaceLineup(race, driverB, homeTeam),
				new RaceLineup(race, driverC, awayTeam),
				new RaceLineup(race, driverD, awayTeam)
		);

		// when
		var pairings = service.buildPairings(lineups, homeTeam, awayTeam, 6);

		// then
		assertThat(pairings).hasSize(6);
		assertThat(pairings.get(0).homeDriver()).isEqualTo("HomeDriver1");
		assertThat(pairings.get(0).homeNickname()).isEqualTo("Nick_H1");
		assertThat(pairings.get(0).awayDriver()).isEqualTo("AwayDriver1");
		assertThat(pairings.get(0).awayNickname()).isEqualTo("Nick_A1");
		assertThat(pairings.get(1).homeDriver()).isEqualTo("HomeDriver2");
		assertThat(pairings.get(1).homeNickname()).isEqualTo("Nick_H2");
		assertThat(pairings.get(1).awayDriver()).isEqualTo("AwayDriver2");
		assertThat(pairings.get(1).awayNickname()).isEqualTo("Nick_A2");
		assertThat(pairings.get(2).homeDriver()).isEqualTo("n/a");
		assertThat(pairings.get(2).awayDriver()).isEqualTo("n/a");
	}

	@Test
	void givenPsnIdChosenForTheMatch_whenBuildPairings_thenItReplacesTheCurrentIdAndTheNicknameStays() {
		// given
		var service = createService();
		var homeTeam = new Team("Home", "HOM");
		homeTeam.setId(UUID.randomUUID());
		var awayTeam = new Team("Away", "AWY");
		awayTeam.setId(UUID.randomUUID());
		var home = new RaceLineup(new Race(), new Driver("Current_1", "Nick"), homeTeam);
		home.setPsnId("Former_1");
		var away = new RaceLineup(new Race(), new Driver("Current_2", "Current_2"), awayTeam);
		away.setPsnId("Former_2");

		// when
		var pairing = service.buildPairings(List.of(home, away), homeTeam, awayTeam, 1).getFirst();

		// then
		assertThat(List.of(pairing.homeDriver(), pairing.homeNickname())).containsExactly("Former_1", "Nick");
		assertThat(List.of(pairing.awayDriver(), pairing.awayNickname())).containsExactly("Former_2", "Current_2");
	}

	@ParameterizedTest
	@NullAndEmptySource
	void givenPsnIdChosenForTheMatchAndNoNickname_whenBuildPairings_thenTheChosenIdIsShownForBoth(String nickname) {
		// given
		var service = createService();
		var homeTeam = new Team("Home", "HOM");
		homeTeam.setId(UUID.randomUUID());
		var awayTeam = new Team("Away", "AWY");
		awayTeam.setId(UUID.randomUUID());
		var home = new RaceLineup(new Race(), new Driver("Current_1", nickname), homeTeam);
		home.setPsnId("Former_1");

		// when
		var pairing = service.buildPairings(List.of(home), homeTeam, awayTeam, 1).getFirst();

		// then
		assertThat(List.of(pairing.homeDriver(), pairing.homeNickname())).containsExactly("Former_1", "Former_1");
	}

	@Test
	void givenGuestLineupEntry_whenBuildPairings_thenGuestFlagsSet() {
		// given
		var service = createService();
		var homeTeam = new Team("Home", "HOM");
		homeTeam.setId(UUID.randomUUID());
		var awayTeam = new Team("Away", "AWY");
		awayTeam.setId(UUID.randomUUID());

		var race = new Race();
		var homeGuest = new Driver();
		homeGuest.setPsnId("HomeGuest");
		var awayReg = new Driver();
		awayReg.setPsnId("AwayReg");

		var lineups = List.of(
				new RaceLineup(race, homeGuest, homeTeam, true),
				new RaceLineup(race, awayReg, awayTeam, false)
		);

		// when
		var pairings = service.buildPairings(lineups, homeTeam, awayTeam, 6);

		// then
		assertThat(pairings.get(0).homeDriver()).isEqualTo("HomeGuest");
		assertThat(pairings.get(0).homeIsGuest()).isTrue();
		assertThat(pairings.get(0).awayDriver()).isEqualTo("AwayReg");
		assertThat(pairings.get(0).awayIsGuest()).isFalse();
		assertThat(pairings.get(1).homeIsGuest()).isFalse();
		assertThat(pairings.get(1).awayIsGuest()).isFalse();
	}

	@Test
	void givenSubTeamLineup_whenBuildPairings_thenSubTeamDriverMatchedToParent() {
		// given
		var service = createService();
		var parentHome = new Team("Parent Home", "PH");
		parentHome.setId(UUID.randomUUID());
		var subHome = new Team("Sub Home", "PH 1", parentHome);
		subHome.setId(UUID.randomUUID());
		var awayTeam = new Team("Away", "AWY");
		awayTeam.setId(UUID.randomUUID());

		var race = new Race();
		var driverA = new Driver();
		driverA.setPsnId("SubDriver1");
		driverA.setNickname("Nick_Sub1");
		var driverB = new Driver();
		driverB.setPsnId("AwayDriver1");
		driverB.setNickname("Nick_Away1");

		var lineups = List.of(
				new RaceLineup(race, driverA, subHome),
				new RaceLineup(race, driverB, awayTeam)
		);

		// when
		var pairings = service.buildPairings(lineups, parentHome, awayTeam, 6);

		// then
		assertThat(pairings).hasSize(6);
		assertThat(pairings.get(0).homeDriver()).isEqualTo("SubDriver1");
		assertThat(pairings.get(0).homeNickname()).isEqualTo("Nick_Sub1");
		assertThat(pairings.get(0).awayDriver()).isEqualTo("AwayDriver1");
		assertThat(pairings.get(0).awayNickname()).isEqualTo("Nick_Away1");
		assertThat(pairings.get(1).homeDriver()).isEqualTo("n/a");
		assertThat(pairings.get(1).awayDriver()).isEqualTo("n/a");
	}

	@Test
	void givenUnevenTeamSizes_whenBuildPairings_thenPairsUpToMinimumWithEmptySlots() {
		// given
		var service = createService();
		var homeTeam = new Team("Home", "HOM");
		homeTeam.setId(UUID.randomUUID());
		var awayTeam = new Team("Away", "AWY");
		awayTeam.setId(UUID.randomUUID());

		var race = new Race();
		var d1 = new Driver();
		d1.setPsnId("H1");
		d1.setNickname("Nick_H1");
		var d2 = new Driver();
		d2.setPsnId("H2");
		d2.setNickname("Nick_H2");
		var d3 = new Driver();
		d3.setPsnId("H3");
		d3.setNickname("Nick_H3");
		var d4 = new Driver();
		d4.setPsnId("A1");
		d4.setNickname("Nick_A1");
		var d5 = new Driver();
		d5.setPsnId("A2");
		d5.setNickname("Nick_A2");

		var lineups = List.of(
				new RaceLineup(race, d1, homeTeam),
				new RaceLineup(race, d2, homeTeam),
				new RaceLineup(race, d3, homeTeam),
				new RaceLineup(race, d4, awayTeam),
				new RaceLineup(race, d5, awayTeam)
		);

		// when
		var pairings = service.buildPairings(lineups, homeTeam, awayTeam, 6);

		// then
		assertThat(pairings).hasSize(6);
		assertThat(pairings.get(2).homeDriver()).isEqualTo("H3");
		assertThat(pairings.get(2).homeNickname()).isEqualTo("Nick_H3");
		assertThat(pairings.get(2).awayDriver()).isEqualTo("n/a");
		assertThat(pairings.get(2).awayNickname()).isEmpty();
		assertThat(pairings.get(3).homeDriver()).isEqualTo("n/a");
		assertThat(pairings.get(3).awayDriver()).isEqualTo("n/a");
		assertThat(pairings.get(5).homeDriver()).isEqualTo("n/a");
		assertThat(pairings.get(5).awayDriver()).isEqualTo("n/a");
	}

	@Test
	void givenDriverWithoutNickname_whenBuildPairings_thenFallsBackToPsnId() {
		// given
		var service = createService();
		var homeTeam = new Team("Home", "HOM");
		homeTeam.setId(UUID.randomUUID());
		var awayTeam = new Team("Away", "AWY");
		awayTeam.setId(UUID.randomUUID());

		var race = new Race();
		var driverA = new Driver();
		driverA.setPsnId("HomeDriver1"); // no nickname set
		var driverB = new Driver();
		driverB.setPsnId("AwayDriver1");
		driverB.setNickname("");

		var lineups = List.of(
				new RaceLineup(race, driverA, homeTeam),
				new RaceLineup(race, driverB, awayTeam)
		);

		// when
		var pairings = service.buildPairings(lineups, homeTeam, awayTeam, 6);

		// then
		assertThat(pairings).hasSize(6);
		assertThat(pairings.get(0).homeNickname()).isEqualTo("HomeDriver1");
		assertThat(pairings.get(0).awayNickname()).isEqualTo("AwayDriver1");
	}

	@Test
	void givenExistingCardFile_whenEncodeCardBase64_thenReturnsDataUri() throws IOException {
		// given
		var service = createService();
		Path cardDir = tempDir.resolve("team-cards").resolve("season1");
		Files.createDirectories(cardDir);
		Path cardFile = cardDir.resolve("TST.png");
		var img = new BufferedImage(10, 10, BufferedImage.TYPE_INT_ARGB);
		ImageIO.write(img, "png", cardFile.toFile());

		// when
		String result = service.encodeCardBase64("/uploads/team-cards/season1/TST.png");

		// then
		assertThat(result).startsWith("data:image/png;base64,");
	}

	@ParameterizedTest
	@CsvSource({"opaque.avif, image/avif", "alpha.webp, image/webp"})
	void givenLogoFile_whenEncodeCardBase64_thenTheDataUriNamesItsFormat(String name, String type) throws IOException {
		// given
		var service = createService();
		Files.write(Files.createDirectories(tempDir.resolve("teams")).resolve(name), TestImages.fixture(name));

		// when
		String result = service.encodeCardBase64("/uploads/teams/" + name);

		// then
		assertThat(result).startsWith("data:" + type + ";base64,");
	}

	@Test
	void givenMissingCardFile_whenEncodeCardBase64_thenReturnsNull() {
		// given
		var service = createService();

		// when
		String result = service.encodeCardBase64("/uploads/team-cards/season1/MISSING.png");

		// then
		assertThat(result).isNull();
	}

	@Test
	void givenLeagueRace_whenGenerateLineup_thenStandingsCalledWithPhaseIdAndNullGroup() throws Exception {
		// given
		var standingsService = mock(StandingsService.class);
		var raceLineupRepository = mock(RaceLineupRepository.class);
		var playoffSeedRepository = mock(PlayoffSeedRepository.class);
		var templateEngine = mock(TemplateEngine.class);
		when(templateEngine.process(anyString(), any(Context.class))).thenReturn("<html></html>");
		var cards = org.ctc.testsupport.TestTeamCards.stub();
		var service = new LineupGraphicService(templateEngine, standingsService, raceLineupRepository, playoffSeedRepository, cards, tempDir.toString());

		var season = new Season("Test", 2026, 1);
		season.setId(UUID.randomUUID());
		var home = new Team("H", "H"); home.setId(UUID.randomUUID());
		var away = new Team("A", "A"); away.setId(UUID.randomUUID());
		var matchday = PhaseTestFixtures.matchdayInRegularPhase(season, "MD1", 1);
		matchday.setId(UUID.randomUUID());
		var race = new Race();
		race.setId(UUID.randomUUID());
		race.setMatchday(matchday);
		race.setHomeTeamOverride(home);
		race.setAwayTeamOverride(away);

		// create team-card files so encodeCardBase64 does not return null before the standings call
		Path cardDir = tempDir.resolve("team-cards").resolve(season.getId().toString());
		Files.createDirectories(cardDir);
		var img = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
		ImageIO.write(img, "png", cardDir.resolve("H.png").toFile());
		ImageIO.write(img, "png", cardDir.resolve("A.png").toFile());

		var driver = new Driver();
		driver.setPsnId("TestDriver");
		var lineup = new RaceLineup(race, driver, home);
		when(raceLineupRepository.findByRaceId(race.getId())).thenReturn(List.of(lineup));

		// when — renderScreenshot may throw after standings call; catch and verify standings fired
		try { service.generateLineup(race); } catch (Exception ignored) {}

		// then
		verify(standingsService).positionBefore(race, race.getHomeTeam());
		verify(standingsService).positionBefore(race, race.getAwayTeam());
		verify(cards).cardsBefore(race.getMatchday(), home, away);
	}

	@Test
	void givenPlayoffWalkoverLegWithoutLineup_whenGenerateLineup_thenTheForfeitIsShown() throws Exception {
		// given
		var templateEngine = mock(TemplateEngine.class);
		when(templateEngine.process(anyString(), any(Context.class))).thenReturn("<html></html>");
		var service = new LineupGraphicService(templateEngine, mock(StandingsService.class), mock(RaceLineupRepository.class),
				mock(PlayoffSeedRepository.class), org.ctc.testsupport.TestTeamCards.stub(), tempDir.toString()) {
			@Override
			protected void renderScreenshot(String html, Path outputFile) {
			}
		};
		var season = new Season("Test", 2026, 1);
		season.setId(UUID.randomUUID());
		var home = new Team("H", "H"); home.setId(UUID.randomUUID());
		var away = new Team("A", "A"); away.setId(UUID.randomUUID());
		var phase = PhaseTestFixtures.playoffPhase(season, "Test Playoffs", null, null);
		var matchup = new PlayoffMatchup();
		matchup.setRound(new PlayoffRound(new Playoff(phase, "Test Playoffs"), "Final", 0));
		matchup.setTeam1(home);
		matchup.setTeam2(away);
		matchup.setWalkoverTeam(away);
		var race = new Race();
		race.setId(UUID.randomUUID());
		race.setMatchday(new Matchday(phase, "Final - Race 1", 0));
		race.setPlayoffMatchup(matchup);
		Path cardDir = tempDir.resolve("team-cards").resolve(season.getId().toString());
		Files.createDirectories(cardDir);
		var img = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
		ImageIO.write(img, "png", cardDir.resolve("H.png").toFile());
		ImageIO.write(img, "png", cardDir.resolve("A.png").toFile());

		// when
		service.generateLineup(race);

		// then
		var context = org.mockito.ArgumentCaptor.forClass(Context.class);
		verify(templateEngine).process(anyString(), context.capture());
		assertThat(context.getValue().getVariable("awayIsWalkover")).as("the forfeiting side").isEqualTo(true);
		assertThat(context.getValue().getVariable("homeIsWalkover")).as("the other side").isEqualTo(false);
	}

	@Test
	void givenNoCustomTemplate_whenHasCustomTemplate_thenReturnsFalse() throws IOException {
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
		service.saveTemplate("<html>custom</html>");

		// then
		assertThat(service.hasCustomTemplate()).isTrue();
		assertThat(service.loadTemplate()).isEqualTo("<html>custom</html>");
	}

	@Test
	void givenSavedCustomTemplate_whenResetTemplate_thenNoCustomTemplateExists() throws IOException {
		// given
		var service = createService();
		service.saveTemplate("<html>custom</html>");

		// when
		service.resetTemplate();

		// then
		assertThat(service.hasCustomTemplate()).isFalse();
	}
}
