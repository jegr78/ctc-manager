package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.SiteSlugRepository;
import org.ctc.domain.model.SiteSlugKind;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.ctc.testsupport.PublicSiteFixture;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;

@CtcDevSpringBootContext
@Tag("integration")
class PublicSiteNavigationIT {

	@Autowired private SiteGeneratorService generator;
	@Autowired private SiteProperties properties;
	@Autowired private SiteSlugger slugger;
	@Autowired private PublicSiteFixture fixtures;
	@Autowired private DriverRepository drivers;
	@Autowired private SiteSlugRepository slugs;

	@TempDir
	Path out;

	private PublicSiteFixture.Fixture fixture;
	private String outputDir;
	private boolean includeTestSeasons;

	@BeforeEach
	void setUp() {
		outputDir = properties.getOutputDir();
		includeTestSeasons = properties.isIncludeTestSeasons();
		properties.setOutputDir(out.resolve("site").toString());
		properties.setIncludeTestSeasons(true);
		fixture = fixtures.create(null);
	}

	@AfterEach
	void tearDown() {
		properties.setOutputDir(outputDir);
		properties.setIncludeTestSeasons(includeTestSeasons);
		properties.setPublicBaseUrl(null);
		fixtures.delete(fixture);
	}

	@Test
	void givenRenamedDriver_whenGeneratedAgain_thenTheAddressIsHisIdAndStays() throws IOException {
		// given
		generate();
		var address = "driver/" + fixture.first().getId() + ".html";
		assertThat(site(address)).as("career page").exists();
		assertThat(season(address)).as("season page").exists();
		var driver = drivers.findById(fixture.first().getId()).orElseThrow();
		driver.setPsnId("Test_Renamed_" + fixture.id());
		drivers.save(driver);

		// when
		generate();

		// then
		assertThat(page(site(address)).selectFirst("h1").text()).isEqualTo("Test_Renamed_" + fixture.id());
		assertThat(page(season(address)).selectFirst("h1").text()).isEqualTo("Test_Renamed_" + fixture.id());
		try (var files = Files.walk(site("."))) {
			assertThat(files.map(Path::toString).filter(path -> path.contains(fixture.id()) && path.contains("/driver/")
					&& !path.contains("/season/")).toList()).as("addresses with a driver name").isEmpty();
		}
		assertThat(slugs.findByKind(SiteSlugKind.DRIVER)).as("driver slugs stored by the generation")
				.noneMatch(slug -> fixture.first().getId().equals(slug.getEntityId()));
	}

	@Test
	void givenPlayoffRaces_whenGenerated_thenTheBracketAndTheRacePagesLinkEachOther() throws IOException {
		// when
		generate();

		// then
		var bracketFile = season("playoff.html");
		var round = page(bracketFile).select(".playoff-round").first();
		var rows = round.select(".bracket-matchup").first().select(".playoff-legs tbody tr");
		assertThat(rows.select("th a")).as("a link per race row").hasSize(2);
		assertThat(rows.first().select("time").attr("datetime")).isEqualTo("2098-07-01T19:00:00Z");
		assertThat(rows.first().select("time").text()).isEqualTo("Tue 1 Jul 2098, 19:00 UTC");
		assertThat(rows.last().select("time")).as("a race without a date").isEmpty();

		var raceFile = target(bracketFile, rows.first().selectFirst("th a"));
		var race = page(raceFile);
		assertThat(race.getElementById("race-" + fixture.semifinalRaceOne())).as("the linked race").isNotNull();
		var back = race.selectFirst(".matchday-back-link");
		assertThat(back.text()).isEqualTo("← Playoff bracket");
		assertThat(target(raceFile, back)).isEqualTo(bracketFile);
		assertThat(back.attr("href")).endsWith("#" + round.id());
		assertThat(race.select(".subnav a[aria-current=page]").text()).isEqualTo("Playoff");
		var others = race.select(".race-siblings a");
		assertThat(others.eachText()).containsExactly("Race 2");
		assertThat(page(target(raceFile, others.first())).getElementById("race-" + fixture.semifinalRaceTwo())).isNotNull();
	}

	@Test
	void givenRegularMatchday_whenGenerated_thenItLeadsBackToTheOverviewAndShowsRaceStarts() throws IOException {
		// when
		generate();

		// then
		var doc = page(season("matchday/matchday-1.html"));
		assertThat(doc.selectFirst(".matchday-back-link").text()).isEqualTo("← Matchday overview");
		assertThat(doc.select(".subnav a[aria-current=page]").text()).isEqualTo("Matchdays");
		assertThat(doc.select(".race-siblings")).isEmpty();
		assertThat(doc.select(".race-card time").eachAttr("datetime")).containsExactlyInAnyOrder("2098-03-07T20:00:00Z", "2098-03-08T23:30:00Z");
		assertThat(doc.select(".race-card time").eachText()).contains("Fri 7 Mar 2098, 20:00 UTC");
		assertThat(page(season("matchday/matchday-2.html")).select("time")).as("no date").isEmpty();
	}

	@Test
	void givenMatchdays_whenGenerated_thenTheIndexShowsTheirDateRangeOrNothing() throws IOException {
		// when
		generate();

		// then
		var links = page(season("matchdays.html")).select(".matchday-link");
		assertThat(links.get(0).select("time").eachText()).containsExactly("Fri 7 Mar 2098", "Sat 8 Mar 2098");
		assertThat(links.get(0).select("time").eachAttr("datetime")).containsExactly("2098-03-07T20:00:00Z", "2098-03-08T23:30:00Z");
		assertThat(links.get(1).select("time")).isEmpty();
	}

	@Test
	void givenPlacesAndPairings_whenGenerated_thenTeamNamesOpenTheirSeasonPages() throws IOException {
		// when
		generate();

		// then
		var bracket = season("playoff.html");
		var places = page(bracket).select(".playoff-places tbody tr");
		assertThat(places.eachText()).extracting(text -> text.split(" ")[0]).containsExactly("1", "2", "3", "3");
		assertThat(target(bracket, places.first().selectFirst("a"))).isEqualTo(teamPage(fixture.alpha().getId())).exists();
		var matchday = season("matchday/matchday-1.html");
		var teams = page(matchday).select(".race-card .match-team a");
		assertThat(teams).hasSize(4);
		assertThat(teams).allSatisfy(link -> assertThat(target(matchday, link)).exists());
		assertThat(page(matchday).select("a a, summary a")).as("nested links").isEmpty();
	}

	@Test
	void givenSeasonWithATitle_whenGenerated_thenPagesShowItAndTheSearchKeepsYearAndShortName() throws IOException {
		// when
		generate();

		// then
		for (var name : List.of("standings.html", "matchdays.html", "driver-ranking.html", "incidents.html", "playoff.html")) {
			var doc = page(season(name));
			assertThat(doc.selectFirst(".standings-heading").text()).as(name).contains("Season 1 - 2098");
			assertThat(doc.title()).as(name).contains("Season 1 - 2098");
			assertThat(doc.selectFirst(".breadcrumb").text()).as(name).contains("Season 1 - 2098");
			assertThat(doc.text()).as(name).doesNotContain("| #");
		}
		var slug = slugger.slugify(fixture.season().getDisplayLabel());
		var archive = page(site("archive.html"));
		assertThat(archive.select(".archive-season:has(a[href*=" + slug + "]) h2").text()).isEqualTo("Season 1 - 2098");
		assertThat(archive.select("tbody tr:has(a[href*=" + slug + "])").attr("data-search")).contains("2098", "test_s1-2098", "season 1 - 2098");
		for (var name : List.of("teams.html", "drivers.html")) {
			var doc = page(site(name));
			assertThat(doc.select("#season-filter option[value=" + slug + "]").text()).as(name).isEqualTo("Season 1 - 2098");
			var row = doc.select(".overview-row:has(a[href*=" + slug + "])").first();
			assertThat(row.select(".season-tag").eachText()).as(name).contains("Season 1 - 2098");
			assertThat(row.attr("data-search")).as(name).contains("2098", "test_s1-2098");
			assertThat(doc.text()).as(name).doesNotContain("| #");
		}
	}

	@Test
	void givenCareerAndSeasonPages_whenGenerated_thenTheirTitlesDiffer() throws IOException {
		// when
		generate();

		// then
		var driver = "driver/" + fixture.first().getId() + ".html";
		assertThat(page(site(driver)).title()).isEqualTo("CTC - " + fixture.first().getPsnId() + " · Career");
		assertThat(page(season(driver)).title()).isEqualTo("CTC - " + fixture.first().getPsnId() + " · Season 1 - 2098");
		var team = teamPage(fixture.alpha().getId());
		assertThat(page(team).title()).isEqualTo("CTC - " + fixture.alpha().getName() + " · Season 1 - 2098");
		var career = page(site("team").resolve(team.getFileName()));
		assertThat(career.title()).isEqualTo("CTC - " + fixture.alpha().getShortName() + " · Career");
		assertThat(career.selectFirst(".career-best").text()).as("the title, not the last place of the table")
				.isEqualTo("Best result: 1st in Season 1 - 2098");
		for (var sharer : List.of(fixture.bravo(), fixture.delta())) {
			assertThat(page(site("team").resolve(teamPage(sharer.getId()).getFileName())).selectFirst(".career-best").text())
					.as("place of the match that was not played").isEqualTo("Best result: 3rd in Season 1 - 2098");
		}
	}

	@Test
	void givenNoBaseUrl_whenGenerated_thenTheMissingPageResolvesFromTheRoot() throws IOException {
		// when
		generate();

		// then
		var doc = page(site("404.html"));
		assertThat(doc.selectFirst("h1").text()).isEqualTo("Page not found");
		assertThat(doc.select("link[rel=stylesheet]").attr("href")).startsWith("./assets/css/style.css").contains("?v=");
		assertThat(doc.select("main a[href]").eachAttr("href")).contains("./index.html", "./archive.html");
	}

	@Test
	void givenBaseUrl_whenGenerated_thenTheMissingPageIsAbsoluteAndHasNoShareBar() throws IOException {
		// given
		properties.setPublicBaseUrl("https://example.test/ctc");

		// when
		generate();

		// then
		var doc = page(site("404.html"));
		assertThat(doc.select("link[href], script[src], img[src]")).isNotEmpty().allSatisfy(element ->
				assertThat(element.attr(element.hasAttr("src") ? "src" : "href")).startsWith("https://example.test/ctc/assets/").contains("?v="));
		assertThat(doc.select("a[href]").eachAttr("href")).filteredOn(href -> !href.startsWith("#") && !href.contains("youtube.com"))
				.isNotEmpty().allMatch(href -> href.startsWith("https://example.test/ctc/"));
		assertThat(doc.select(".share-bar, meta[property^=og:]")).isEmpty();
		assertThat(page(site("index.html")).select(".share-bar")).as("other pages keep the share bar").hasSize(1);
	}

	private void generate() {
		assertThat(generator.generate().getErrors()).isEmpty();
	}

	private Path teamPage(java.util.UUID teamId) {
		return season("team/" + slugs.findFirstByKindAndEntityId(SiteSlugKind.TEAM, teamId).orElseThrow().getSlug() + ".html");
	}

	private Path site(String name) {
		return out.resolve("site").resolve(name).normalize();
	}

	private Path season(String name) {
		return site("season").resolve(slugger.slugify(fixture.season().getDisplayLabel())).resolve(name);
	}

	private static Path target(Path page, Element link) {
		return page.resolveSibling(link.attr("href").split("#")[0]).normalize();
	}

	private static Document page(Path file) throws IOException {
		return Jsoup.parse(Files.readString(file));
	}
}
