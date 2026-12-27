package org.ctc.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Page;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Car;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.Track;
import org.ctc.domain.repository.CarRepository;
import org.ctc.domain.repository.TrackRepository;
import org.ctc.domain.service.TeamManagementService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@Tag("e2e")
class ImageUploadFieldsE2ETest extends PlaywrightConfig {

	private static final Path SCREENSHOTS = Path.of(".screenshots/image-formats");

	@Autowired TestHelper helper;
	@Autowired TeamManagementService teamManagement;
	@Autowired CarRepository cars;
	@Autowired TrackRepository tracks;
	private TestHelper.SeasonFixture fixture;
	private Car car;
	private Track track;

	private record UploadField(String selector, String accept, String hint) { }

	@BeforeEach
	void setUp() {
		setupPage();
		String suffix = UUID.randomUUID().toString().substring(0, 7);
		fixture = helper.createFullSeasonFixture("TUF" + suffix);
		car = cars.save(new Car("Test Manufacturer", "Test Formats " + suffix));
		track = tracks.save(new Track("Test Formats " + suffix));
	}

	@AfterEach
	void tearDown() {
		teardownPage();
		if (car != null) cars.deleteById(car.getId());
		if (track != null) tracks.deleteById(track.getId());
		if (fixture == null) return;
		helper.deleteSeasonCascade(fixture.season());
		for (var team : new Team[] {fixture.homeTeam(), fixture.awayTeam()}) teamManagement.delete(team.getId());
	}

	@Test
	void givenAdminPagesWithImageUploads_whenOpened_thenEveryFileFieldOffersWebpAndAvif() {
		// given
		var fields = new ArrayList<UploadField>();

		// when
		page.navigate(url("/admin/teams/" + fixture.homeTeam().getId() + "/edit"));
		fields.add(visibleField("#teamLogo"));
		page.navigate(url("/admin/cars/" + car.getId() + "/edit"));
		fields.addAll(List.of(visibleField("#carImage"), visibleField("#car-gallery-files")));
		page.navigate(url("/admin/tracks/" + track.getId() + "/edit"));
		fields.addAll(List.of(visibleField("#trackImage"), visibleField("#track-gallery-files")));
		page.navigate(url("/admin/races/" + fixture.race().getId()));
		fields.add(visibleField("#race-attachment-file"));
		page.navigate(url("/admin/seasons/" + fixture.season().getId()));
		page.locator("#season-setup > summary").click();
		page.locator(".season-team-edit").first().click();
		fields.add(visibleField("#season-logo-override"));

		// then
		assertThat(fields).hasSize(7).allSatisfy(field -> {
			assertThat(field.accept()).as(field.selector()).contains("image/webp", "image/avif", ".avif");
			assertThat(field.hint()).as(field.selector()).contains("WebP", "AVIF");
		});
	}

	private UploadField visibleField(String selector) {
		var field = page.locator(selector);
		field.waitFor();
		field.scrollIntoViewIfNeeded();
		page.screenshot(new Page.ScreenshotOptions().setPath(SCREENSHOTS.resolve("upload-" + selector.substring(1) + ".png")));
		return new UploadField(selector, field.getAttribute("accept"), field.locator("xpath=following-sibling::small").innerText());
	}
}
