package org.ctc.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.ctc.admin.service.TeamCardRenderer;
import org.ctc.admin.service.TeamCardService;
import org.ctc.discord.cards.TeamStatsCardPainter;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.ctc.domain.service.MatchdayFigures;
import org.ctc.domain.service.PhaseTestFixtures;
import org.ctc.domain.service.PowerRankingService;
import org.ctc.domain.service.SeasonPhaseService;
import org.ctc.domain.service.StandingsService;
import org.ctc.domain.stats.StatsPeriod;
import org.ctc.domain.stats.TeamStats;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

/** The painter reads its colors at fixed places of the picture that the real template draws. */
@Tag("e2e")
class TeamStatsCardBackgroundE2ETest {

	@TempDir
	Path uploads;

	@Test
	void givenTeamColors_whenTheBackgroundIsDrawn_thenRailPinstripeAndBarShowThemWhereThePainterReads() throws Exception {
		// when
		byte[] background = background("#ff8000", "#00ff80");

		// then
		var picture = read(background);
		assertThat(List.of(picture.getWidth(), picture.getHeight())).containsExactly(1080, 1920);
		assertClose(picture, 10, 0, new Color(0xff8000), 6);
		assertClose(picture, 45, 0, new Color(0x00ff80), 45);
		assertClose(picture, 540, 754, new Color(0xff8000), 6);
		var card = read(new TeamStatsCardPainter().paint(stats(), background).orElseThrow());
		assertThat(shows(card, 116, 300, 300, 438, new Color(picture.getRGB(10, 0)))).as("the rank").isTrue();
		assertThat(shows(card, 400, 680, 918, 972, new Color(picture.getRGB(45, 0)))).as("the short name").isTrue();
	}

	@Test
	void givenTeamWithoutColors_whenTheBackgroundIsDrawn_thenTheColorsForTheTextsAreReadable() throws Exception {
		// when
		var picture = read(background(null, null));

		// then
		assertThat(new Color(picture.getRGB(10, 0)).getGreen()).as("rank and period").isGreaterThan(100);
		assertThat(new Color(picture.getRGB(45, 0)).getGreen()).as("short name").isGreaterThan(200);
	}

	private byte[] background(String primary, String accent) throws IOException {
		var season = new Season("Test", 2026, 1);
		season.setId(UUID.randomUUID());
		var team = new Team("Test Racing Alpha", "T-ALF");
		team.setId(UUID.randomUUID());
		team.setPrimaryColor(primary);
		team.setAccentColor(accent);
		var entry = new SeasonTeam(season, team);
		entry.setId(UUID.randomUUID());
		season.getSeasonTeams().add(entry);
		var resolver = new ClassLoaderTemplateResolver();
		resolver.setPrefix("templates/");
		resolver.setSuffix(".html");
		var templates = new SpringTemplateEngine();
		templates.setTemplateResolver(resolver);
		var phases = mock(SeasonPhaseService.class);
		when(phases.findRegularPhase(season.getId())).thenReturn(PhaseTestFixtures.regularPhase(season, null, null));
		new TeamCardService(templates, mock(StandingsService.class), phases, null, null, null, new TeamCardRenderer(),
				mock(PowerRankingService.class), mock(MatchdayFigures.class), null, uploads.toString()).generateWithStatsBackground(entry);
		return Files.readAllBytes(uploads.resolve("team-cards").resolve(season.getId().toString()).resolve("stats/T-ALF.png"));
	}

	private static TeamStats stats() {
		return new TeamStats(UUID.randomUUID(), "Test Racing Alpha", "T-ALF", StatsPeriod.of(null, List.of(), false), 2, 16, null, 46, 28, 0, 18,
				3613, 3368, 84, 57, null, 4, "3rd in Test Season", 3, 1, 0, List.of(), null);
	}

	private static BufferedImage read(byte[] png) throws IOException {
		return ImageIO.read(new ByteArrayInputStream(png));
	}

	private static void assertClose(BufferedImage picture, int x, int y, Color expected, int tolerance) {
		var actual = new Color(picture.getRGB(x, y));
		assertThat(List.of(Math.abs(actual.getRed() - expected.getRed()), Math.abs(actual.getGreen() - expected.getGreen()),
				Math.abs(actual.getBlue() - expected.getBlue()))).as("%s at %d, %d", actual, x, y).allMatch(difference -> difference <= tolerance);
	}

	private static boolean shows(BufferedImage picture, int left, int right, int top, int bottom, Color color) {
		for (int x = left; x <= right; x++) {
			for (int y = top; y <= bottom; y++) if (picture.getRGB(x, y) == color.getRGB()) return true;
		}
		return false;
	}
}
