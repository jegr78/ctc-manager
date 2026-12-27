package org.ctc.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.options.FilePayload;
import java.awt.Color;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.assertj.core.data.Offset;
import org.ctc.TestHelper;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.TeamManagementService;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.util.FileSystemUtils;

@Tag("e2e")
class ImageFormatGraphicsE2ETest extends PlaywrightConfig {

	private static final Color LOGO = new Color(0xffdd00);
	private static final int TOLERANCE = 8;
	private static final Path SCREENSHOTS = Path.of(".screenshots/image-formats");

	@Autowired TestHelper helper;
	@Autowired TeamRepository teams;
	@Autowired SeasonTeamRepository seasonTeams;
	@Autowired TeamManagementService teamManagement;
	@Value("${app.upload-dir}") String uploadDir;
	private TestHelper.SeasonFixture fixture;

	@BeforeEach
	void setUp() {
		setupPage();
		fixture = helper.createFullSeasonFixture("TIF" + UUID.randomUUID().toString().substring(0, 7));
		for (var team : new Team[] {fixture.homeTeam(), fixture.awayTeam()}) {
			team.setPrimaryColor("#2060c0");
			team.setSecondaryColor("#2060c0");
			team.setAccentColor("#2060c0");
			teams.save(team);
		}
	}

	@AfterEach
	void tearDown() throws IOException {
		teardownPage();
		if (fixture == null) return;
		helper.deleteSeasonCascade(fixture.season());
		FileSystemUtils.deleteRecursively(Path.of(uploadDir, "team-cards", fixture.season().getId().toString()));
		for (var team : new Team[] {fixture.homeTeam(), fixture.awayTeam()}) {
			teamManagement.delete(team.getId());
			FileSystemUtils.deleteRecursively(Path.of(uploadDir, "teams", team.getId().toString()));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"alpha.avif", "alpha.webp"})
	void givenTransparentLogo_whenGeneratingTeamCard_thenLogoIsPaintedOnTheCardBackground(String logo) throws IOException {
		// given
		uploadLogo(fixture.homeTeam(), "invisible.png", invisibleLogo());
		var background = teamCard("invisible-logo");
		uploadLogo(fixture.homeTeam(), logo, TestImages.fixture(logo));

		// when
		var card = teamCard(logo);

		// then
		assertTransparentLogo(card, background, new Rectangle(card.getWidth(), card.getHeight()));
	}

	@Test
	void givenAvifAndWebpLogos_whenGeneratingMatchdayOverview_thenBothArePaintedOnTheGraphicBackground() throws IOException {
		// given
		uploadLogo(fixture.homeTeam(), "invisible.png", invisibleLogo());
		uploadLogo(fixture.awayTeam(), "invisible.png", invisibleLogo());
		var background = matchdayOverview("invisible-logos");
		uploadLogo(fixture.homeTeam(), "alpha.avif", TestImages.fixture("alpha.avif"));
		uploadLogo(fixture.awayTeam(), "alpha.webp", TestImages.fixture("alpha.webp"));

		// when
		var overview = matchdayOverview("avif-and-webp");

		// then
		int half = overview.getWidth() / 2;
		assertTransparentLogo(overview, background, new Rectangle(0, 0, half, overview.getHeight()));
		assertTransparentLogo(overview, background, new Rectangle(half, 0, half, overview.getHeight()));
	}

	/** Fully transparent and as large as the fixtures, so the graphic shows its background in the logo's place. */
	private static byte[] invisibleLogo() throws IOException {
		var png = new ByteArrayOutputStream();
		ImageIO.write(new BufferedImage(64, 48, BufferedImage.TYPE_INT_ARGB), "png", png);
		return png.toByteArray();
	}

	private void uploadLogo(Team team, String logo, byte[] data) {
		page.navigate(url("/admin/teams/" + team.getId() + "/edit"));
		page.locator("#teamLogo").setInputFiles(new FilePayload(logo,
				"image/" + logo.substring(logo.indexOf('.') + 1), data));
		page.locator("#team-logo button[type=submit]").click();
		assertThat(page.locator("body")).containsText("Logo updated");
	}

	private BufferedImage teamCard(String name) throws IOException {
		var seasonTeam = seasonTeams.findBySeasonIdAndTeamId(fixture.season().getId(), fixture.homeTeam().getId()).orElseThrow().getId();
		var generated = page.request().post(url("/admin/tools/team-cards/generate/" + seasonTeam));
		assertThat(generated.text()).contains("Card generated");
		return graphic(page.request().get(url("/admin/tools/team-cards/download/" + seasonTeam)).body(), "team-card-" + name);
	}

	private BufferedImage matchdayOverview(String name) throws IOException {
		var response = page.request().post(url("/admin/matchdays/" + fixture.matchday().getId() + "/download-overview"));
		assertThat(response.status()).isEqualTo(200);
		return graphic(response.body(), "matchday-overview-" + name);
	}

	private static BufferedImage graphic(byte[] png, String name) throws IOException {
		Files.createDirectories(SCREENSHOTS);
		Files.write(SCREENSHOTS.resolve(name + ".png"), png);
		return ImageIO.read(new ByteArrayInputStream(png));
	}

	/** Expects one 4:3 logo in the area: its color in the right half, the background in the left half. */
	private static void assertTransparentLogo(BufferedImage graphic, BufferedImage background, Rectangle area) {
		var painted = logoColored(graphic, area);
		assertThat(logoColored(background, area).isEmpty()).as("the logo color comes only from the logo").isTrue();
		assertThat(painted.isEmpty()).as("logo color missing in %s", area).isFalse();
		assertThat(painted.width).as("width of the painted half").isGreaterThanOrEqualTo(16);
		assertThat((double) painted.width / painted.height).as("shape of the painted half %s", painted)
				.isCloseTo(2.0 / 3, Offset.offset(0.06));
		for (int y = painted.y + painted.height / 4; y < painted.y + painted.height * 3 / 4; y++) {
			for (int x = painted.x + painted.width / 4; x < painted.x + painted.width * 3 / 4; x++) {
				assertThat(close(new Color(graphic.getRGB(x, y)), LOGO)).as("logo color at %d,%d", x, y).isTrue();
			}
		}
		// The height gives the exact middle of the logo, because scaling blurs the painted half's left edge.
		int half = painted.height * 2 / 3;
		int middle = painted.x + painted.width - half;
		int glow = Math.max(8, half / 8);
		for (int y = painted.y + 1; y < painted.y + painted.height - 1; y++) {
			for (int x = middle - half + 1; x < middle - glow; x++) {
				var expected = new Color(background.getRGB(x, y));
				var actual = new Color(graphic.getRGB(x, y));
				assertThat(close(actual, expected)).as("background at %d,%d: %s instead of %s", x, y, actual, expected).isTrue();
			}
		}
	}

	private static Rectangle logoColored(BufferedImage graphic, Rectangle area) {
		var found = new Rectangle(-1, -1);
		for (int y = area.y; y < area.y + area.height; y++) {
			for (int x = area.x; x < area.x + area.width; x++) {
				if (!close(new Color(graphic.getRGB(x, y)), LOGO)) continue;
				var pixel = new Rectangle(x, y, 1, 1);
				found = found.isEmpty() ? pixel : found.union(pixel);
			}
		}
		return found;
	}

	private static boolean close(Color actual, Color expected) {
		return Math.abs(actual.getRed() - expected.getRed()) <= TOLERANCE
				&& Math.abs(actual.getGreen() - expected.getGreen()) <= TOLERANCE
				&& Math.abs(actual.getBlue() - expected.getBlue()) <= TOLERANCE;
	}
}
