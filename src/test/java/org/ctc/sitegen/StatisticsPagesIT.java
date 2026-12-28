package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.ctc.TestHelper;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.ctc.testsupport.StatisticsFixture;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

@CtcDevSpringBootContext
@Tag("integration")
class StatisticsPagesIT {

	@Autowired private SiteGeneratorService generator;
	@Autowired private SiteProperties properties;
	@Autowired private StatisticsFixture fixtures;
	@Autowired private TestHelper helper;
	@Value("${app.upload-dir}") private String uploadDir;
	@TempDir Path parent;
	private Path site;
	private StatisticsFixture.Fixture fixture;
	private String outputDir;
	private boolean includeTestSeasons;

	@BeforeEach
	void generate() throws IOException {
		outputDir = properties.getOutputDir();
		includeTestSeasons = properties.isIncludeTestSeasons();
		site = parent.resolve("site");
		properties.setOutputDir(site.toString());
		properties.setIncludeTestSeasons(true);
		var picture = parent.resolve("uploads/cars/test/car.png");
		Files.createDirectories(picture.getParent());
		ImageIO.write(new BufferedImage(20, 10, BufferedImage.TYPE_INT_ARGB), "png", picture.toFile());
		generator.setUploadDir(parent.resolve("uploads").toString());
		fixture = fixtures.create("/uploads/cars/test/car.png");
		assertThat(generator.generate().getErrors()).isEmpty();
	}

	@AfterEach
	void restore() {
		properties.setOutputDir(outputDir);
		properties.setIncludeTestSeasons(includeTestSeasons);
		generator.setUploadDir(uploadDir);
		helper.deleteCreated();
	}

	@Test
	void whenGenerated_thenEveryLinkAndPictureOfTheStatisticsLeadsToAFile() throws IOException {
		for (var name : List.of("statistics.html", season(fixture.later().getId()), season(fixture.empty().getId()))) {
			// when
			var page = page(name);

			// then
			var references = page.select("main a[href], main option").stream().map(link -> link.hasAttr("href") ? link.attr("href") : link.attr("value"))
					.collect(java.util.stream.Collectors.toSet());
			references.addAll(page.select("main img").eachAttr("src"));
			assertThat(references).as(name).isNotEmpty();
			for (var reference : references) {
				if (reference.startsWith("http")) continue;
				var file = reference.startsWith("#") ? site.resolve(name) : site.resolve(name).resolveSibling(reference.replaceAll("[?#].*", "")).normalize();
				assertThat(file).as(name + " links " + reference).exists();
				if (reference.contains("#") && !reference.endsWith("#")) {
					assertThat(Jsoup.parse(Files.readString(file)).getElementById(reference.substring(reference.indexOf('#') + 1))).as(name + " links " + reference).isNotNull();
				}
			}
		}
	}

	@Test
	void whenGenerated_thenTheSeasonPageShowsItsFigures() throws IOException {
		// when
		var page = page(season(fixture.later().getId()));

		// then
		assertThat(page.title()).contains("Statistics", "2098");
		assertThat(page.select(".st-figures dt").eachText()).containsExactly("Races", "Different cars", "Different tracks", "Drivers");
		assertThat(figure(page, "Races")).isEqualTo("14");
		assertThat(figure(page, "Different cars")).isEqualTo("12");
		assertThat(figure(page, "Drivers")).isEqualTo("4");
		var leader = page.selectFirst(".st-leader");
		assertThat(leader.select(".st-leader-name").text()).isEqualTo(fixture.cars().getFirst().getManufacturer() + " Car 01");
		assertThat(leader.select(".st-leader-races").text()).isEqualTo("3 races");
		assertThat(leader.select("img").attr("src")).startsWith("../../assets/img/pictures/cars/test/car.png?v=");
		assertThat(page.select(".st-logo .st-leader-name").text()).as("tracks 1 and 2").isEqualTo("2 tracks share first place");
		assertThat(page.select(".st-heat").first().select("tbody th").eachText()).startsWith("Early Dawn").endsWith("Test noon").hasSize(12);
		assertThat(page.select(".st-heat-teams tbody th").eachText()).as("sub-teams").containsExactly(fixture.alpha().getShortName(), fixture.bravo().getShortName());
		assertThat(page.select(".st-best tbody tr").eachText()).satisfiesExactly(
				first -> assertThat(first).contains("Gr.3", fixture.drivers().getFirst().getPsnId(), "8 wins", fixture.alpha().getShortName(), "7 of 8 races won"),
				second -> assertThat(second).contains("Gr.4", fixture.bravo().getShortName(), "3 of 5 races won"));
		assertThat(page.text()).contains("46% of the races (6) had no mandatory tyres").doesNotContain(fixture.uncounted());
		assertThat(page.select(".st-mix-row.st-other")).as("the other seasons step back").isNotEmpty();
	}

	@Test
	void whenGenerated_thenTheFiguresAgreeWithTheDriverProfilesAndTheSeasonsAddUp() throws IOException {
		// given
		var all = page("statistics.html");
		var later = page(season(fixture.later().getId()));

		// when / then
		for (var top : all.select(".st-tops .st-card")) {
			for (var row : top.select("li")) {
				assertThat(row.select("b").text()).as(top.select("h3").text() + " of " + row.text()).isEqualTo(metric(page(row.select("a").attr("href")), top.select("h3").text()));
			}
		}
		for (var row : later.select(".st-tops .st-card").first().select("li")) {
			var career = page("driver/" + row.select("a").attr("href").replaceFirst(".*/", ""));
			int wins = career.select(".career-seasons thead th").eachText().indexOf("Wins");
			var season = career.select(".career-seasons tbody tr").stream().filter(entry -> entry.select("a").attr("href").contains(fixture.later().getId().toString())).findFirst().orElseThrow();
			assertThat(season.children().get(wins).text()).as("wins of " + row.text()).isEqualTo(row.select("b").text());
		}
		assertThat(all.select(".st-tops li")).isNotEmpty();
		assertThat(later.select(".st-tops li").eachText()).containsExactly("1 " + psnId(1) + " 10", "2 " + psnId(3) + " 4", "1 " + psnId(1) + " 14", "1 " + psnId(4) + " 14");
		int sum = 0;
		for (var link : all.select(".st-seasons a").eachAttr("href")) {
			if (link.contains("season/")) sum += Integer.parseInt(figure(page(link.replaceFirst("^\\./", "")), "Races"));
		}
		assertThat(figure(all, "Races")).isEqualTo(String.valueOf(sum));
		assertThat(all.select(".st-heat-teams tbody th").eachText()).as("sub-teams count for the parent").contains(fixture.bravoParent().getShortName())
				.doesNotContain(fixture.bravo().getShortName());
	}

	@Test
	void whenGenerated_thenTheNavigationMarksTheStatisticsAndASeasonWithoutRacesSaysSo() throws IOException {
		// given
		var directory = site.resolve("season/" + fixture.later().getId());
		for (var name : List.of("standings.html", "playoff.html", "driver/" + fixture.drivers().getFirst().getId() + ".html")) {
			var link = Jsoup.parse(Files.readString(directory.resolve(name))).select(".subnav a").last();
			assertThat(link.text()).isEqualTo("Statistics");
			assertThat(directory.resolve(name).resolveSibling(link.attr("href")).normalize()).as(name).isEqualTo(directory.resolve("statistics.html")).exists();
		}

		// when
		var empty = page(season(fixture.empty().getId()));

		// then
		assertThat(empty.select(".nav-links a[aria-current=page]").text()).isEqualTo("Statistics");
		assertThat(empty.select(".nav-links .nav-link-active")).hasSize(1);
		assertThat(page("drivers.html").select(".nav-links a").eachText()).containsSubsequence("Driver Ranking", "Statistics", "Archive");
		assertThat(empty.select(".st-figures dd").eachText()).containsOnly("0");
		assertThat(empty.text()).contains("No race has a result yet.");
		assertThat(empty.select(".st-card, .st-jump a[href^=#]")).isEmpty();
		assertThat(empty.select(".st-seasons a[aria-current=page]").text()).contains("2099");
	}

	private String psnId(int number) { return fixture.drivers().get(number - 1).getPsnId(); }

	private static String season(UUID id) { return "season/" + id + "/statistics.html"; }

	private Document page(String name) throws IOException { return Jsoup.parse(Files.readString(site.resolve(name))); }

	private static String figure(Document page, String label) {
		return page.select(".st-figures > div").stream().filter(entry -> entry.select("dt").text().equals(label)).map(entry -> entry.select("dd").text())
				.findFirst().orElseThrow().replace(",", "");
	}

	private static String metric(Document profile, String label) {
		return profile.select(".profile-metrics div").stream().filter(entry -> entry.select("dt").text().equals(label)).findFirst().orElseThrow().select("dd").text();
	}
}
