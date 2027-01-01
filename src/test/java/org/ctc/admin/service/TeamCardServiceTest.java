package org.ctc.admin.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.PlayoffRound;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.service.BracketSeeds;
import org.ctc.domain.service.MatchdayFigures;
import org.ctc.domain.service.PhaseTestFixtures;
import org.ctc.domain.service.PowerRankingService;
import org.ctc.domain.service.SeasonPhaseService;
import org.ctc.domain.service.StandingsService;
import org.ctc.domain.service.StandingsService.TeamStanding;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class TeamCardServiceTest {

	@TempDir
	Path tempDir;

	private final TeamCardService service = new TeamCardService(null, null, null, null, null, null, null, null, null, null, "uploads");

	@ParameterizedTest
	@CsvSource({
			"RA, Race Asylum, eRA, eSports Race Asylum",
			"CLR, Community League Racing, CLR 1, Community League Racing 1",
			", , AHR, Apex Hunter Racing"
	})
	void givenTeam_whenCardIsRendered_thenItShowsNameAndShortNameUnchanged(
			String parentShort, String parentName, String shortName, String name) throws Exception {
		// given
		var resolver = new ClassLoaderTemplateResolver();
		resolver.setPrefix("templates/");
		resolver.setSuffix(".html");
		var templates = new SpringTemplateEngine();
		templates.setTemplateResolver(resolver);
		var renderer = mock(TeamCardRenderer.class);
		when(renderer.render(anyString())).thenReturn(new byte[]{1});
		var phases = mock(SeasonPhaseService.class);
		var season = new Season("Test", 2026, 1);
		season.setId(UUID.randomUUID());
		when(phases.findRegularPhase(season.getId())).thenReturn(PhaseTestFixtures.regularPhase(season, null, null));
		var cards = new TeamCardService(templates, mock(StandingsService.class), phases, null, null, null, renderer,
				mock(PowerRankingService.class), mock(MatchdayFigures.class), null, tempDir.toString());
		var team = new Team(name, shortName);
		team.setId(UUID.randomUUID());
		team.setPrimaryColor("#ff8000");
		if (parentShort != null) team.setParentTeam(new Team(parentName, parentShort));

		// when
		cards.generateCard(new SeasonTeam(season, team));

		// then
		var html = ArgumentCaptor.forClass(String.class);
		verify(renderer).render(html.capture());
		assertThat(html.getValue())
				.contains("<div class=\"team-name\">" + name + "</div>")
				.contains("<div class=\"short-name\">" + shortName + "</div>");
	}

	@Test
	void givenTeamWithSimpleShortName_whenGetCardPath_thenReturnsExpectedPath() {
		// given
		var season = new Season("Season 4 - 2026");
		season.setId(UUID.randomUUID());
		var team = new Team("Test Team", "TST");
		team.setPrimaryColor("#ff0000");

		var seasonTeam = new SeasonTeam(season, team);

		// when / then
		assertThat(service.getCardPath(seasonTeam))
				.isEqualTo("/uploads/team-cards/" + season.getId() + "/TST.png");
	}

	@Test
	void givenTeamShortNameWithSpaces_whenGetCardPath_thenSpacesAreSanitized() {
		// given
		var season = new Season("Season 4");
		season.setId(UUID.randomUUID());
		var team = new Team("Community League Racing 1", "CLR 1");
		team.setPrimaryColor("#2196f3");

		var seasonTeam = new SeasonTeam(season, team);

		// when / then
		assertThat(service.getCardPath(seasonTeam))
				.contains("CLR_1.png");
	}

	@Test
	void givenThreeColorsWithOneDark_whenComputeGradientColor_thenPicksDarkestColor() {
		// given
		// Dark blue is darkest (lowest luminance)

		// when / then
		assertThat(service.computeGradientColor("#1a1a2e", "#e0e0e0", "#ff6600"))
				.isEqualTo("#1a1a2e");
	}

	@Test
	void givenThreeBrightColors_whenComputeGradientColor_thenPicksLowestLuminance() {
		// given
		// Red (#ff0000) has lower luminance than yellow (#ffff00) and cyan (#00ffff)

		// when / then
		assertThat(service.computeGradientColor("#ffff00", "#00ffff", "#ff0000"))
				.isEqualTo("#ff0000");
	}

	@Test
	void givenTwoNullColors_whenComputeGradientColor_thenReturnsOnlyNonNullColor() {
		// when / then
		assertThat(service.computeGradientColor("#336699", null, null))
				.isEqualTo("#336699");
	}

	@Test
	void givenNoCardFileOnDisk_whenCardExists_thenReturnsFalse() {
		// given
		var season = new Season("Season 4");
		season.setId(UUID.randomUUID());
		var team = new Team("Test", "TST");

		var seasonTeam = new SeasonTeam(season, team);

		// when / then
		assertThat(service.cardExists(seasonTeam)).isFalse();
	}

	@Test
	void givenLeagueSeason_whenGenerateCard_thenStandingsCalledWithRegularPhaseIdAndNullGroup() throws Exception {
		// given
		var standingsService = mock(StandingsService.class);
		var seasonPhaseService = mock(SeasonPhaseService.class);
		var templateEngine = mock(TemplateEngine.class);
		var renderer = mock(TeamCardRenderer.class);
		when(renderer.render("<html></html>")).thenReturn(new byte[]{1});
		when(templateEngine.process(anyString(), any(Context.class))).thenReturn("<html></html>");
		var testService = new TeamCardService(templateEngine, standingsService, seasonPhaseService, null, null, null, renderer, mock(PowerRankingService.class), mock(MatchdayFigures.class), null, tempDir.toString());

		var season = new Season("Test", 2026, 1);
		season.setId(UUID.randomUUID());
		var team = new Team("TestTeam", "TT");
		team.setId(UUID.randomUUID());
		var seasonTeam = new SeasonTeam(season, team);

		var regularPhase = PhaseTestFixtures.regularPhase(season, null, null);
		when(seasonPhaseService.findRegularPhase(season.getId())).thenReturn(regularPhase);
		var standing = new TeamStanding(team);
		when(standingsService.standingsSoFar(eq(regularPhase.getId()), isNull()))
				.thenReturn(List.of(standing));

		// when
		testService.generateCard(seasonTeam);

		// then
		verify(seasonPhaseService).findRegularPhase(season.getId());
		verify(standingsService).standingsSoFar(eq(regularPhase.getId()), isNull());
	}

	@Test
	void givenTeam_whenGeneratingWithBackground_thenBothFilesAreStoredAndTheBackgroundHoldsNoFigures() throws Exception {
		// given
		var background = new BackgroundFixture();
		var seasonTeam = background.enter("Test Racing Alpha", "T-ALF", "#ff8000");

		// when
		String path = background.cards.generateWithStatsBackground(seasonTeam);

		// then
		assertThat(path).isEqualTo(background.cards.getCardPath(seasonTeam));
		assertThat(background.cards.cardFile(seasonTeam)).hasBinaryContent(new byte[]{1});
		assertThat(background.cards.statsBackgroundFile(seasonTeam)).hasBinaryContent(new byte[]{2});
		assertThat(background.backgrounds()).singleElement().asString()
				.contains("TEAM STATS", "RANK", "POINTS", "MATCHES", "WIN RATE", "WINS", "LOSSES", "SCORED", "CONCEDED", "DIFFERENCE", "RACES",
						"--primary: #ff8000", "data:image/png;base64,")
				.doesNotContain("Test Racing Alpha", "T-ALF");
	}

	@Test
	void givenFailingBackground_whenGenerating_thenTheOldPairStays() throws Exception {
		// given
		var background = new BackgroundFixture();
		var seasonTeam = background.enter("Test Racing Alpha", "T-ALF", "#ff8000");
		var card = background.cards.cardFile(seasonTeam);
		var stats = background.cards.statsBackgroundFile(seasonTeam);
		Files.createDirectories(stats.getParent());
		Files.write(card, new byte[]{8});
		Files.write(stats, new byte[]{8});
		doThrow(new IOException("Test failure")).when(background.renderer).render(contains("TEAM STATS"));

		// when / then
		assertThatThrownBy(() -> background.cards.generateWithStatsBackground(seasonTeam)).isInstanceOf(IOException.class);
		assertThat(card).hasBinaryContent(new byte[]{8});
		assertThat(stats).hasBinaryContent(new byte[]{8});
	}

	@Test
	void givenReplacedTeamWithTheShortNameOfItsSuccessor_whenGeneratingAll_thenTheBackgroundIsThatOfTheSuccessor() throws Exception {
		// given
		var background = new BackgroundFixture();
		var replaced = background.enter("Test Racing Alpha", "T-ALF", "#123456");
		replaced.setSuccessor(background.enter("Test Racing Bravo", "T-ALF", "#ff8000"));

		// when
		var paths = background.cards.generateAllCards(background.season);

		// then
		assertThat(paths).hasSize(2);
		assertThat(background.backgrounds()).singleElement().asString().contains("#ff8000").doesNotContain("#123456");
	}

	@ParameterizedTest
	@CsvSource(nullValues = "-", value = {"-, -, #333333", "#000000, #050505, #000000", "#000088, -, #000088"})
	void givenTeamWithoutReadableColours_whenGeneratingTheBackground_thenTheShortNameIsWhite(
			String primary, String accent, String expectedPrimary) throws Exception {
		// given
		var background = new BackgroundFixture();
		var seasonTeam = background.enter("Test Racing Alpha", "T-ALF", primary);
		seasonTeam.getTeam().setAccentColor(accent);

		// when
		background.cards.generateWithStatsBackground(seasonTeam);

		// then
		assertThat(background.backgrounds()).singleElement().asString()
				.contains("--primary: " + expectedPrimary + ";", "--accent-vis: #ffffff;");
	}

	@Test
	void givenParentWithTheShortNameOfItsSubTeam_whenGeneratingTheParent_thenTheBackgroundOfTheSubTeamStays() throws Exception {
		// given
		var background = new BackgroundFixture();
		var parent = background.enter("Test Racing Alpha", "T-ALF", "#123456");
		var sub = background.enter("Test Racing Alpha One", "T-ALF", "#ff8000");
		sub.getTeam().setParentTeam(parent.getTeam());
		parent.getTeam().getSubTeams().add(sub.getTeam());

		// when
		background.cards.generateWithStatsBackground(sub);
		background.cards.generateWithStatsBackground(parent);

		// then
		assertThat(background.backgrounds()).singleElement().asString().contains("#ff8000");
	}

	@Test
	void givenSecondObjectOfTheSameEntry_whenGenerating_thenItStillGetsItsBackground() throws Exception {
		// given
		var background = new BackgroundFixture();
		var listed = background.enter("Test Racing Alpha", "T-ALF", "#ff8000");
		var loadedAgain = new SeasonTeam(background.season, listed.getTeam());
		loadedAgain.setId(listed.getId());

		// when / then
		assertThat(background.cards.lacksStatsBackground(loadedAgain)).isTrue();
		background.cards.generateWithStatsBackground(loadedAgain);
		assertThat(background.cards.lacksStatsBackground(loadedAgain)).isFalse();
	}

	@Test
	void givenSeasonOfFifteenTeams_whenGeneratingAllAgainUnchanged_thenNothingIsRenderedTwice() throws Exception {
		// given
		var background = new BackgroundFixture();
		for (int team = 10; team < 25; team++) background.enter("Test Racing " + team, "T-" + team, "#ff80" + team);

		// when
		background.cards.generateAllCards(background.season);
		background.cards.generateAllCards(background.season);

		// then
		verify(background.renderer, times(30)).render(anyString());
	}

	@Test
	void givenCardForAPost_whenGenerating_thenNoBackgroundIsStored() throws Exception {
		// given
		var background = new BackgroundFixture();
		var seasonTeam = background.enter("Test Racing Alpha", "T-ALF", "#ff8000");

		// when
		background.cards.generateCard(seasonTeam);

		// then
		assertThat(background.cards.statsBackgroundFile(seasonTeam)).doesNotExist();
		assertThat(background.backgrounds()).isEmpty();
	}

	@Test
	void givenTeams_whenAskingForMissingBackgrounds_thenReplacedTeamsAndParentsOfSubTeamsDoNotCount() throws Exception {
		// given
		var background = new BackgroundFixture();
		var plain = background.enter("Test Racing Alpha", "T-ALF", "#ff8000");
		var generated = background.enter("Test Racing Bravo", "T-BRV", "#ff8000");
		var replaced = background.enter("Test Racing Charlie", "T-CHA", "#ff8000");
		replaced.setSuccessor(plain);
		var parent = background.enter("Test Racing Delta", "T-DEL", "#ff8000");
		var sub = background.enter("Test Racing Delta One", "T-DEL 1", "#ff8000");
		sub.getTeam().setParentTeam(parent.getTeam());
		parent.getTeam().getSubTeams().add(sub.getTeam());
		background.cards.generateWithStatsBackground(generated);

		// when / then
		assertThat(List.of(plain, generated, replaced, parent, sub)).filteredOn(background.cards::lacksStatsBackground)
				.containsExactly(plain, sub);
	}

	@Test
	void givenReaderOfTheStoredCard_whenGeneratingItAgain_thenTheReaderStillGetsTheWholeOldCard() throws Exception {
		// given
		var templates = mock(TemplateEngine.class);
		when(templates.process(anyString(), any(Context.class))).thenReturn("<html></html>");
		var renderer = mock(TeamCardRenderer.class);
		when(renderer.render(anyString())).thenReturn(new byte[]{9});
		var phases = mock(SeasonPhaseService.class);
		var season = new Season("Test", 2026, 1);
		season.setId(UUID.randomUUID());
		when(phases.findRegularPhase(season.getId())).thenReturn(PhaseTestFixtures.regularPhase(season, null, null));
		var cards = new TeamCardService(templates, mock(StandingsService.class), phases, null, null, null, renderer,
				mock(PowerRankingService.class), mock(MatchdayFigures.class), null, tempDir.toString());
		var team = new Team("TestTeam", "TT");
		team.setId(UUID.randomUUID());
		var seasonTeam = new SeasonTeam(season, team);
		var file = tempDir.resolve(cards.getCardPath(seasonTeam).substring("/uploads/".length()));
		Files.createDirectories(file.getParent());
		Files.write(file, new byte[]{1, 2, 3});

		try (var reader = Files.newInputStream(file)) {
			// when
			cards.generateCard(seasonTeam);

			// then
			assertThat(reader.readAllBytes()).containsExactly(1, 2, 3);
		}
		assertThat(file).hasBinaryContent(new byte[]{9});
		try (var left = Files.list(file.getParent())) {
			assertThat(left).as("no unfinished file stays").containsExactly(file);
		}
	}

	@Test
	void givenStoredCards_whenReadingThemForAMatchday_thenEachIsRenderedWithThatTable() throws Exception {
		// given
		var fixture = new MatchdayCards();
		var after = new TeamStanding(fixture.home);
		after.addWin();
		after.addMatchPoints(3);
		when(fixture.standings.tableAt(fixture.matchday, true)).thenReturn(List.of(after));

		// when
		var before = fixture.service.cardsBefore(fixture.race());
		var including = fixture.service.cardsAfter(fixture.race());

		// then
		assertThat(decoded(before.home())).as("card before the matchday").isEqualTo("Home 0 0 - 0 - 0");
		assertThat(decoded(including.home())).as("card including the matchday").isEqualTo("Home 3 1 - 0 - 0");
		assertThat(decoded(including.away())).as("team without a result").isEqualTo("Away 0 0 - 0 - 0");
	}

	@ParameterizedTest
	@CsvSource({"opaque.avif, logo.avif, image/avif", "alpha.webp, logo.webp, image/webp", "opaque.avif, logo.png, image/avif"})
	void givenLogo_whenCardIsRendered_thenTheContentNamesTheEmbeddedType(String fixtureName, String stored, String type) throws IOException {
		// given
		var fixture = new MatchdayCards();
		byte[] logo = TestImages.fixture(fixtureName);
		Files.write(Files.createDirectories(tempDir.resolve("teams")).resolve(stored), logo);
		fixture.home.setLogoUrl("/uploads/teams/" + stored);

		// when
		fixture.service.cardsBefore(fixture.race());

		// then
		assertThat(fixture.logos.getFirst()).isEqualTo("data:" + type + ";base64," + Base64.getEncoder().encodeToString(logo));
	}

	@Test
	void givenTheSameTable_whenReadingCardsAgain_thenTheyAreNotRenderedTwice() throws Exception {
		// given
		var fixture = new MatchdayCards();

		// when
		fixture.service.cardsBefore(fixture.race());
		fixture.service.cardsBefore(fixture.race());

		// then
		assertThat(fixture.rendered).as("rendered cards").containsExactly("Home 0 0 - 0 - 0", "Away 0 0 - 0 - 0");
	}

	@Test
	void givenAnotherCardStillBeingDrawn_whenReadingAFinishedOne_thenItDoesNotWait() throws Exception {
		// given
		var fixture = new MatchdayCards();
		fixture.service.cardsBefore(fixture.race());
		var drawing = new CountDownLatch(1);
		var finish = new CountDownLatch(1);
		fixture.whileDrawing = () -> {
			drawing.countDown();
			assertThat(finish.await(20, TimeUnit.SECONDS)).isTrue();
			return null;
		};
		var other = new SeasonTeam(fixture.matchday.getPhase().getSeason(), MatchdayCards.team("Other", "OTH"));
		try (var requests = Executors.newVirtualThreadPerTaskExecutor()) {
			var slow = requests.submit(() -> fixture.service.cardBefore(other, fixture.matchday));
			try {
				assertThat(drawing.await(5, TimeUnit.SECONDS)).as("the other card is being drawn").isTrue();

				// when
				var finished = requests.submit(() -> fixture.service.cardsBefore(fixture.race()));

				// then
				assertThat(finished).succeedsWithin(Duration.ofSeconds(5));
			} finally {
				finish.countDown();
			}
			assertThat(slow).succeedsWithin(Duration.ofSeconds(5));
		}
	}

	@Test
	void givenCardsRenderedAhead_whenReadingThem_thenNothingIsRenderedAgain() throws Exception {
		// given
		var fixture = new MatchdayCards();
		var race = fixture.race();
		when(fixture.races.findById(race.getId())).thenReturn(Optional.of(race));

		// when
		fixture.service.renderAhead(List.of(race.getId()), false);
		int ahead = fixture.rendered.size();
		fixture.service.cardsBefore(fixture.race());

		// then
		assertThat(ahead).as("cards rendered ahead").isEqualTo(2);
		assertThat(fixture.rendered).as("cards rendered in total").hasSize(2);
	}

	@Test
	void givenMatchRenderedAhead_whenReadingBothCards_thenNothingIsRenderedAgain() throws Exception {
		// given
		var fixture = new MatchdayCards();
		var match = new org.ctc.domain.model.Match(fixture.matchday, fixture.home, fixture.away);
		match.setId(UUID.randomUUID());
		when(fixture.matches.findById(match.getId())).thenReturn(Optional.of(match));

		// when
		fixture.service.renderAheadForMatch(match.getId());
		int ahead = fixture.rendered.size();
		fixture.service.cardsBefore(fixture.race());

		// then
		assertThat(ahead).as("cards rendered ahead").isEqualTo(2);
		assertThat(fixture.rendered).as("cards rendered in total").hasSize(2);
	}

	@Test
	void givenNoStoredCard_whenRenderingAhead_thenTheErrorIsLeftToTheGraphic() {
		assertThatNoException().isThrownBy(() -> {
			var fixture = new MatchdayCards();
			when(fixture.races.findById(any())).thenThrow(new IllegalStateException("no database"));
			fixture.service.renderAhead(List.of(UUID.randomUUID()), true);
		});
	}

	@Test
	void givenNoStoredCard_whenReadingTheCards_thenTheTeamIsNamed() throws Exception {
		// given
		var fixture = new MatchdayCards();
		Files.delete(fixture.awayCard);

		// when / then
		assertThatThrownBy(() -> fixture.service.cardsBefore(fixture.race()))
				.isInstanceOf(IllegalStateException.class).hasMessage("Team card not found for AWY");
	}

	@Test
	void givenRatingsPerMatchday_whenCardsAreRendered_thenTheRatingIsOfTheSameMomentAsPointsAndRecord() throws IOException {
		// given
		var fixture = new MatchdayCards();
		when(fixture.ratings.ratingAt(any(), eq(fixture.matchday), eq(false))).thenReturn(85);
		when(fixture.ratings.ratingAt(any(), eq(fixture.matchday), eq(true))).thenReturn(91);

		// when
		fixture.service.cardsBefore(fixture.race());
		fixture.service.cardsAfter(fixture.race());

		// then
		assertThat(fixture.shownRatings).containsExactly(85, 85, 91, 91);
	}

	@Test
	void givenBracketMatchday_whenCardsAreRenderedAhead_thenTheGraphicFindsThemAndOnlyTheSeededTeamShowsItsNumber() throws IOException {
		// given
		var fixture = new MatchdayCards();
		var bracket = PhaseTestFixtures.playoffPhase(fixture.matchday.getPhase().getSeason(), "Test Playoffs", null, null);
		bracket.setId(UUID.randomUUID());
		when(fixture.phases.findById(bracket.getId())).thenReturn(bracket);
		var matchday = new Matchday(bracket, "Final", 1);
		when(fixture.seeds.of(matchday)).thenReturn(Map.of(fixture.home.getId(), 10));
		var race = fixture.race();
		race.setMatchday(matchday);
		race.setPlayoffMatchup(new PlayoffMatchup(new PlayoffRound(new Playoff(bracket, "Test"), "Final", 0), 0));
		race.getPlayoffMatchup().setId(UUID.randomUUID());
		when(fixture.races.findById(race.getId())).thenReturn(Optional.of(race));

		// when
		fixture.service.renderAhead(List.of(race.getId()), false);
		var before = fixture.service.cardsBefore(race);

		// then
		assertThat(decoded(before.home())).isEqualTo("Home 0 0 - 0 - 0 bracket seed 10");
		assertThat(decoded(before.away())).as("no stored seed").isEqualTo("Away 0 0 - 0 - 0 bracket");
		assertThat(fixture.rendered).as("each card is rendered once").hasSize(2);
		verify(fixture.standings, times(2)).tableAt(matchday, false);
		verify(fixture.seeds, times(2)).of(matchday);
	}

	@Test
	void givenRegularMatchday_whenCardsAreRendered_thenTheyShowPointsWithoutASeed() throws IOException {
		// given
		var fixture = new MatchdayCards();
		when(fixture.seeds.of(any())).thenReturn(Map.of(fixture.home.getId(), 10));

		// when / then
		assertThat(decoded(fixture.service.cardsAfter(fixture.race()).home())).isEqualTo("Home 0 0 - 0 - 0");
		verify(fixture.seeds, never()).of(any());
	}

	private static String decoded(String dataUri) {
		return new String(Base64.getDecoder().decode(dataUri.substring(dataUri.indexOf(',') + 1)), StandardCharsets.UTF_8);
	}

	/** The bundled templates with a renderer that returns 2 for a stats background and 1 for a card. */
	private final class BackgroundFixture {
		private final TeamCardRenderer renderer = mock(TeamCardRenderer.class);
		private final Season season = new Season("Test", 2026, 1);
		private final TeamCardService cards;

		private BackgroundFixture() throws IOException {
			season.setId(UUID.randomUUID());
			var resolver = new ClassLoaderTemplateResolver();
			resolver.setPrefix("templates/");
			resolver.setSuffix(".html");
			var templates = new SpringTemplateEngine();
			templates.setTemplateResolver(resolver);
			var phases = mock(SeasonPhaseService.class);
			when(phases.findRegularPhase(season.getId())).thenReturn(PhaseTestFixtures.regularPhase(season, null, null));
			when(renderer.render(anyString())).thenAnswer(call -> new byte[]{(byte) (call.<String>getArgument(0).contains("TEAM STATS") ? 2 : 1)});
			cards = new TeamCardService(templates, mock(StandingsService.class), phases, null, null, null, renderer,
					mock(PowerRankingService.class), mock(MatchdayFigures.class), null, tempDir.toString());
		}

		private SeasonTeam enter(String name, String shortName, String primaryColor) {
			var team = new Team(name, shortName);
			team.setId(UUID.randomUUID());
			team.setPrimaryColor(primaryColor);
			var seasonTeam = new SeasonTeam(season, team);
			seasonTeam.setId(UUID.randomUUID());
			season.getSeasonTeams().add(seasonTeam);
			return seasonTeam;
		}

		private List<String> backgrounds() throws IOException {
			var html = ArgumentCaptor.forClass(String.class);
			verify(renderer, atLeast(0)).render(html.capture());
			return html.getAllValues().stream().filter(page -> page.contains("TEAM STATS")).toList();
		}
	}

	/** Two teams with a stored card; the renderer returns the HTML instead of a picture. */
	private final class MatchdayCards {
		final StandingsService standings = mock(StandingsService.class);
		final PowerRankingService ratings = mock(PowerRankingService.class);
		final BracketSeeds seeds = mock(BracketSeeds.class);
		final RaceRepository races = mock(RaceRepository.class);
		final MatchRepository matches = mock(MatchRepository.class);
		final SeasonPhaseService phases = mock(SeasonPhaseService.class);
		final Team home = team("Home", "HOM");
		final Team away = team("Away", "AWY");
		final Matchday matchday;
		final Path awayCard;
		final List<String> rendered = new ArrayList<>();
		final List<Object> shownRatings = new ArrayList<>();
		final List<Object> logos = new ArrayList<>();
		final TeamCardService service;
		Callable<Void> whileDrawing = () -> null;

		MatchdayCards() throws IOException {
			var season = new Season("Test", 2026, 1);
			season.setId(UUID.randomUUID());
			matchday = PhaseTestFixtures.matchdayInRegularPhase(season, "MD 1", 1);
			matchday.getPhase().setId(UUID.randomUUID());
			when(phases.findById(matchday.getPhase().getId())).thenReturn(matchday.getPhase());
			var seasonTeams = mock(SeasonTeamRepository.class);
			for (var team : List.of(home, away)) {
				when(seasonTeams.findBySeasonIdAndTeamId(season.getId(), team.getId())).thenReturn(Optional.of(new SeasonTeam(season, team)));
			}
			var templates = mock(TemplateEngine.class);
			when(templates.process(anyString(), any(Context.class))).thenAnswer(call -> {
				Context context = call.getArgument(1);
				shownRatings.add(context.getVariable("rating"));
				logos.add(context.getVariable("logoBase64"));
				return context.getVariable("teamName") + " " + context.getVariable("points") + " " + context.getVariable("record") + (Boolean.TRUE.equals(context.getVariable("bracket")) ? " bracket" : "")
						+ (context.getVariable("seed") == null ? "" : " seed " + context.getVariable("seed"));
			});
			var renderer = mock(TeamCardRenderer.class);
			when(renderer.render(anyString())).thenAnswer(call -> {
				String html = call.getArgument(0);
				rendered.add(html);
				whileDrawing.call();
				return html.getBytes(StandardCharsets.UTF_8);
			});
			service = new TeamCardService(templates, standings, phases, seasonTeams, races, matches, renderer, ratings,
					new MatchdayFigures(standings, phases, mock(PlayoffMatchupRepository.class), races, seeds),
					mock(PlatformTransactionManager.class), tempDir.toString());
			var directory = Files.createDirectories(tempDir.resolve("team-cards").resolve(season.getId().toString()));
			Files.createFile(directory.resolve("HOM.png"));
			awayCard = Files.createFile(directory.resolve("AWY.png"));
		}

		Race race() {
			var race = new Race();
			race.setId(UUID.randomUUID());
			race.setMatchday(matchday);
			race.setHomeTeamOverride(home);
			race.setAwayTeamOverride(away);
			return race;
		}

		private static Team team(String name, String shortName) {
			var team = new Team(name, shortName);
			team.setId(UUID.randomUUID());
			team.setPrimaryColor("#336699");
			return team;
		}
	}

	@Test
	void givenNullAccent_whenComputeAccentVisColor_thenReturnsPrimary() {
		assertThat(service.computeAccentVisColor(null, "#336699")).isEqualTo("#336699");
	}

	@Test
	void givenVeryDarkAccent_whenComputeAccentVisColor_thenReturnsPrimary() {
		// #0a0a0a luminance ~10, below the 28 visibility floor
		assertThat(service.computeAccentVisColor("#0a0a0a", "#336699")).isEqualTo("#336699");
	}

	@Test
	void givenNormalAccent_whenComputeAccentVisColor_thenReturnsAccent() {
		// #ff6600 luminance ~127, above the floor
		assertThat(service.computeAccentVisColor("#ff6600", "#336699")).isEqualTo("#ff6600");
	}

	@Test
	void givenBrightPrimary_whenContrastColor_thenReturnsDarkText() {
		// #f5c542 luminance ~198, above 140
		assertThat(service.contrastColor("#f5c542")).isEqualTo("#0b0b10");
	}

	@Test
	void givenDarkPrimary_whenContrastColor_thenReturnsWhiteText() {
		// #1a1a2e luminance ~27, below 140
		assertThat(service.contrastColor("#1a1a2e")).isEqualTo("#ffffff");
	}
}
