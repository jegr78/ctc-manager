package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.ctc.testsupport.PublicSiteFixture;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;

@CtcDevSpringBootContext
@ExtendWith(OutputCaptureExtension.class)
@Tag("integration")
class PublicSiteNavigationIT {

	@Autowired private SiteGeneratorService generator;
	@Autowired private SiteProperties properties;
	@Autowired private PublicSiteFixture fixtures;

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
	void givenEverythingRenamed_whenGeneratedAgain_thenEveryAddressStays() throws IOException {
		// given
		var groups = fixtures.splitIntoGroups(fixture);
		generate();
		var before = files();
		assertThat(before).contains(
				"driver/" + fixture.first().getId() + ".html",
				"team/" + fixture.alpha().getId() + ".html",
				"season/" + fixture.season().getId() + "/driver/" + fixture.first().getId() + ".html",
				"season/" + fixture.season().getId() + "/team/" + fixture.alpha().getId() + ".html",
				"season/" + fixture.season().getId() + "/matchday/" + fixture.matchdayOne() + ".html",
				"season/" + fixture.season().getId() + "/matchday/" + fixture.semifinalDayOne() + ".html",
				"season/" + fixture.season().getId() + "/standings-regular-group-" + groups.groupA() + ".html",
				"season/" + fixture.season().getId() + "/matchdays-regular-group-" + groups.groupB() + ".html",
				"season/" + fixture.season().getId() + "/standings-regular-after-" + fixture.matchdayOne() + ".html");
		assertThat(before).as("addresses with a name").noneMatch(path -> path.contains(fixture.id()) && !path.contains("assets/"));

		// when
		fixtures.renameEverything(fixture);
		generate();

		// then
		assertThat(files()).isEqualTo(before);
		assertThat(page(season("driver/" + fixture.first().getId() + ".html")).selectFirst("h1").text()).isEqualTo("Test_Renamed_" + fixture.id());
		assertThat(page(season("team/" + fixture.alpha().getId() + ".html")).selectFirst("h1").text()).contains("Test_Renamed_" + fixture.id());
		assertThat(page(season("matchday/" + fixture.matchdayOne() + ".html")).selectFirst("h1").text()).contains("Test Renamed Day");
	}

	@Test
	void givenMatchdaysOfTwoGroupsUnderOneLabel_whenGenerated_thenEachHasAPageAndTheirSharedTableOneAddress() throws IOException {
		// given
		var groups = fixtures.splitIntoGroups(fixture);

		// when
		generate();

		// then
		assertThat(page(season("matchday/" + fixture.matchdayOne() + ".html")).select(".race-card").text()).contains(fixture.alpha().getShortName());
		assertThat(page(season("matchday/" + groups.matchdayOneOfB() + ".html")).select(".race-card").text()).contains(fixture.charlie().getShortName());
		var first = "standings-regular-after-" + fixture.matchdayOne() + ".html";
		var joined = "standings-regular-after-" + groups.matchdayOneOfB() + ".html";
		assertThat(page(season(first)).select(".standings-table tbody tr")).as("both groups").hasSize(4);
		assertThat(page(season(joined)).selectFirst("meta[http-equiv=refresh]").attr("content")).isEqualTo("0; url=" + first);
		assertThat(page(season("standings.html")).select("a[href*=-after-]").eachAttr("href")).as("links to the page itself")
				.isNotEmpty().containsOnly(first);
		assertThat(page(season("standings-regular-group-" + groups.groupB() + ".html")).select(".group-tab.active").eachText()).contains("Test Group B");
	}

	@Test
	void givenTeamAndSubTeamWithOneShortName_whenGenerated_thenEachHasItsPageAndItsLinks() throws IOException {
		// given
		var sub = fixtures.addNamesakeOfDelta(fixture);

		// when
		generate();

		// then
		assertThat(page(teamPage(fixture.delta().getId())).title()).contains(fixture.delta().getName());
		assertThat(page(teamPage(sub.getId())).title()).contains("Test Delta Two " + fixture.id());
		assertThat(page(season("standings.html")).select(".standings-table tbody a").eachAttr("href"))
				.contains("team/" + fixture.delta().getId() + ".html", "team/" + sub.getId() + ".html").doesNotHaveDuplicates();
		assertThat(page(season("matchday/" + fixture.matchdayTwo() + ".html")).select(".match-team a").eachAttr("href"))
				.contains("../team/" + sub.getId() + ".html").doesNotContain("../team/" + fixture.delta().getId() + ".html");
	}

	@Test
	void givenAFullSite_whenFollowingEveryInternalReference_thenNoneIsDead() throws IOException {
		// given
		fixtures.splitIntoGroups(fixture);
		var namesake = fixtures.addNamesakeOfDelta(fixture);
		var own = Stream.of(fixture.season().getId(), fixture.alpha().getId(), fixture.bravo().getId(), fixture.charlie().getId(),
				fixture.delta().getId(), namesake.getId(), fixture.first().getId(), fixture.second().getId()).map(Object::toString).toList();

		// when
		generate();

		// then
		var pages = new HashMap<Path, Document>();
		try (var files = Files.walk(site("."))) {
			for (var file : files.filter(path -> path.toString().endsWith(".html")).toList()) pages.put(file.normalize(), page(file));
		}
		var ownPages = pages.keySet().stream().filter(file -> own.contains(owner(file))).toList();
		var dead = new ArrayList<String>();
		pages.forEach((file, doc) -> {
			if (owner(file) != null && !ownPages.contains(file)) return;
			var refresh = doc.select("meta[http-equiv=refresh]").eachAttr("content").stream().map(content -> content.substring("0; url=".length()));
			var references = Stream.concat(refresh, doc.select("a[href], link[href], img[src], script[src]").stream()
					.map(element -> element.attr(element.hasAttr("href") ? "href" : "src")));
			references.filter(reference -> !reference.matches("(https?|mailto|webcal|data):.*")).forEach(reference -> {
				var parts = reference.split("#", 2);
				var path = parts[0].replaceFirst("\\?.*", "");
				var target = path.isEmpty() ? file : file.resolveSibling(path).normalize();
				if (owner(file) == null && owner(target) != null && !own.contains(owner(target))) return;
				boolean anchored = parts.length < 2 || parts[1].isEmpty() || pages.containsKey(target) && pages.get(target).getElementById(parts[1]) != null;
				if (!Files.isRegularFile(target) || !anchored) dead.add(site(".").relativize(file) + " -> " + reference);
			});
		});
		assertThat(ownPages).as("pages of the fixture's season, teams and drivers").hasSizeGreaterThan(30);
		assertThat(dead).isEmpty();
	}

	@Test
	void givenPlayoffRaces_whenGenerated_thenTheBracketAndTheRacePagesLinkEachOther() throws IOException {
		// when
		generate();

		// then
		var bracketFile = season("playoff.html");
		var round = page(bracketFile).select(".playoff-round").first();
		var rows = round.select(".bracket-matchup").first().select(".playoff-legs tbody tr");
		assertThat(rows.select("th a").eachText()).as("a link per race row").containsExactly("Race 1", "Race 2");
		assertThat(rows.first().selectFirst("th a").attr("aria-label"))
				.isEqualTo("Race 1, " + fixture.alpha().getShortName() + " vs " + fixture.bravo().getShortName());
		assertThat(rows.last().selectFirst("th a").attr("aria-label")).as("race 2 names its own home team first")
				.isEqualTo("Race 2, " + fixture.bravo().getShortName() + " vs " + fixture.alpha().getShortName());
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
		var doc = page(season("matchday/" + fixture.matchdayOne() + ".html"));
		assertThat(doc.selectFirst(".matchday-back-link").text()).isEqualTo("← Matchday overview");
		assertThat(doc.select(".subnav a[aria-current=page]").text()).isEqualTo("Matchdays");
		assertThat(doc.select(".race-siblings")).isEmpty();
		assertThat(doc.select(".race-card time").eachAttr("datetime")).containsExactlyInAnyOrder("2098-03-07T20:00:00Z", "2098-03-08T23:30:00Z");
		assertThat(doc.select(".race-card time").eachText()).contains("Fri 7 Mar 2098, 20:00 UTC");
		assertThat(page(season("matchday/" + fixture.matchdayTwo() + ".html")).select("time")).as("no date").isEmpty();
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
		var matchday = season("matchday/" + fixture.matchdayOne() + ".html");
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
		var slug = fixture.season().getId();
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
	void givenTeamColorsAndLogos_whenGenerated_thenCardsTablesAndBracketShowThoseOfTheSeason() throws IOException {
		// given
		var uploads = out.resolve("uploads");
		Files.createDirectories(uploads.resolve("teams/test"));
		Files.writeString(uploads.resolve("teams/test/logo.png"), "png");
		var before = (String) ReflectionTestUtils.getField(generator, "uploadDir");
		fixtures.delete(fixture);
		fixture = fixtures.create("/uploads/teams/test/logo.png");

		// when
		try {
			generator.setUploadDir(uploads.toString());
			generate();
		} finally {
			generator.setUploadDir(before);
		}

		// then
		var cards = page(season("matchday/" + fixture.matchdayOne() + ".html")).select(".race-card");
		var first = cards.first();
		assertThat(first.attr("style")).as("black primary replaced, season color before team color").isEqualTo("--home:#ff0000;--away:#016aff");
		assertThat(cards.last().attr("style")).as("invalid color").isEqualTo("--home:#9923e9;--away:#8f8f8f");
		assertThat(first.select(".match-team img")).hasSize(2).allSatisfy(logo -> {
			assertThat(logo.attr("loading")).isEqualTo("lazy");
			assertThat(logo.attr("width")).isNotBlank();
			assertThat(logo.attr("height")).isNotBlank();
			assertThat(logo.hasClass("logo-outline")).isTrue();
		});
		assertThat(cards.last().select(".match-team").first().select("img")).as("a team without a logo").isEmpty();
		var standings = page(season("standings.html"));
		for (var rows : List.of(standings.select(".standings-table tbody tr"), standings.select(".mobile-standings .standing"))) {
			assertThat(rows.eachAttr("style")).containsExactlyInAnyOrder("--team:#ff0000", "--team:#016aff", "--team:#9923e9", "--team:#8f8f8f");
			assertThat(rows.select("img.team-mark")).hasSize(3);
		}
		var alltime = page(site("alltime-standings.html"));
		assertThat(alltime.select(".standings-table tbody tr:contains(" + fixture.bravo().getShortName() + ")").attr("style"))
				.as("the latest season's color").isEqualTo("--team:#016aff");
		var bracket = page(season("playoff.html"));
		assertThat(bracket.select(".playoff-places tbody tr").first().attr("style")).isEqualTo("--team:#ff0000");
		assertThat(bracket.select(".bracket-matchup").first().select(".bracket-team").eachAttr("style")).containsExactly("--team:#ff0000", "--team:#016aff");
	}

	@Test
	void givenWinnersAndADraw_whenGenerated_thenOnlyWinnersAreMarkedInTextToo() throws IOException {
		// given
		fixtures.tie(fixture.semifinalRaceTwo());

		// when
		generate();

		// then
		var won = page(season("matchday/" + fixture.matchdayOne() + ".html")).select(".race-card").first();
		assertThat(won.select(".match-team-winner .match-team-name").text()).isEqualTo(fixture.bravo().getShortName());
		assertThat(won.select(".match-team-winner .winner-mark .sr-only").text()).isEqualTo("Winner");
		assertThat(won.select(".match-team-beaten .match-team-name").text()).isEqualTo(fixture.alpha().getShortName());
		var tied = page(season("matchday/" + fixture.semifinalDayTwo() + ".html")).select(".race-card").first();
		assertThat(tied.select(".match-score").text()).isEqualTo("20 : 20");
		assertThat(tied.select(".match-team-winner, .match-team-beaten, .winner-mark")).isEmpty();
		var bracket = page(season("playoff.html"));
		assertThat(bracket.select(".bracket-team.winner .bracket-winner").eachText()).containsOnly("Winner").hasSize(3);
		assertThat(bracket.select(".bracket-team.beaten")).hasSize(3);
		var notPlayed = bracket.select(".bracket-matchup:has(.matchup-status:containsOwn(Not played))");
		assertThat(notPlayed.select(".winner, .beaten, .bracket-winner")).isEmpty();
	}

	@Test
	void givenBeatenSemifinalistWithoutADecidedPlace_whenGenerated_thenTheRoundCountsOnceTheTitleIsDecided() throws IOException {
		// given
		fixtures.leaveThirdPlaceOpen(fixture);

		// when
		generate();

		// then
		assertThat(bestResult(fixture.bravo())).as("first in the table, beaten in the semifinal").isEqualTo("Best result: 3rd in Season 1 - 2098");
		assertThat(bestResult(fixture.charlie())).as("beaten in the final").isEqualTo("Best result: 2nd in Season 1 - 2098");
		assertThat(page(season("playoff.html")).select(".playoff-places tbody tr")).as("the bracket page lists decided places only").hasSize(2);

		// when
		fixtures.leaveTitleOpen(fixture);
		generate();

		// then
		assertThat(bestResult(fixture.bravo())).as("the title is open").isEqualTo("Best result: 1st in Season 1 - 2098");
	}

	@Test
	void givenNotPlayedMatchWithAnEmptySlot_whenGenerated_thenOnlyTheKnownTeamHasThePlace() throws IOException {
		// given
		fixtures.emptyThirdPlaceSlot(fixture);

		// when
		generate();

		// then
		assertThat(page(season("playoff.html")).select(".playoff-places tbody tr td:first-child").eachText()).containsExactly("1", "2", "3");
	}

	@Test
	void givenLegWithSwappedSides_whenGenerated_thenColorsLinksScoreAndWinnerFollowTheRace() throws IOException {
		// given
		fixtures.playSwappedLegs(fixture);

		// when
		generate();

		// then
		var cards = page(season("matchday/" + fixture.matchdayTwo() + ".html")).select(".race-card");
		var played = cards.stream().filter(card -> card.text().contains(fixture.bravo().getShortName())).findFirst().orElseThrow();
		assertThat(played.attr("style")).as("Bravo at home, Alpha away").isEqualTo("--home:#016aff;--away:#ff0000");
		assertThat(played.select(".match-team a").eachAttr("href"))
				.containsExactly("../team/" + fixture.bravo().getId() + ".html", "../team/" + fixture.alpha().getId() + ".html");
		assertThat(played.select(".match-score").text()).isEqualTo("30 : 10");
		assertThat(played.select(".match-team").first().select(".winner-mark")).hasSize(1);
		assertThat(played.select(".match-team-away").hasClass("match-team-beaten")).isTrue();
		var quick = cards.stream().filter(card -> card.text().contains(fixture.delta().getShortName())).findFirst().orElseThrow();
		assertThat(quick.select(".match-team-name").eachText()).containsExactly(fixture.charlie().getShortName(), fixture.delta().getShortName());
		assertThat(quick.select(".match-score").text()).as("stored as 4:9 for the match").isEqualTo("9 : 4");
		assertThat(quick.select(".match-team-winner .match-team-name").text()).isEqualTo(fixture.charlie().getShortName());
	}

	@Test
	void givenQuickScoreWithoutDriverResults_whenGenerated_thenTheScoreAndTheWinnerShow() throws IOException {
		// when
		generate();

		// then
		var card = page(season("matchday/" + fixture.matchdayOne() + ".html")).select(".race-card").last();
		assertThat(card.select(".match-score").text()).isEqualTo("25 : 20");
		assertThat(card.select(".match-team-winner .match-team-name").text()).isEqualTo(fixture.charlie().getShortName());
		assertThat(card.select(".race-empty").text()).isEqualTo("No driver results recorded.");
		assertThat(page(season("matchday/" + fixture.matchdayTwo() + ".html")).select(".match-score").text()).as("an open match").isEqualTo("vs");
	}

	@Test
	void givenReplacedTeam_whenGenerated_thenItsNameIsPlainText() throws IOException {
		// given
		fixtures.replaceCharlie(fixture);

		// when
		generate();

		// then
		assertThat(season("team/" + fixture.charlie().getId() + ".html")).as("a replaced team has no page of the season").doesNotExist();
		var team = page(season("matchday/" + fixture.matchdayOne() + ".html")).select(".race-card").last().select(".match-team").first();
		assertThat(team.select(".match-team-name").text()).isEqualTo(fixture.charlie().getShortName());
		assertThat(team.select("a")).isEmpty();
		var place = page(season("playoff.html")).select(".playoff-places tbody tr").get(1);
		assertThat(place.text()).contains(fixture.charlie().getShortName());
		assertThat(place.select("a")).isEmpty();
	}

	@Test
	void givenSeasonWithoutPages_whenGenerated_thenNoDirectoryLinksItOrTakesItsColors(CapturedOutput output) throws IOException {
		// given
		var bare = fixtures.addSeasonWithoutPhases(fixture);

		// when
		generate();

		// then
		for (var name : List.of("archive.html", "teams.html", "drivers.html", "alltime-standings.html", "alltime-driver-ranking.html")) {
			assertThat(Files.readString(site(name))).as(name).doesNotContain(bare.getId().toString());
		}
		assertThat(directoryRow(fixture.alpha()).attr("style")).as("the latest published season").isEqualTo("--team:#ff0000");
		assertThat(output).contains("Season " + bare.getId() + " has no regular phase and is left out of the website");
	}

	@Test
	void givenTeamColors_whenGenerated_thenTheDirectoryAndTheTeamPagesCarryThem() throws IOException {
		// when
		generate();

		// then
		assertThat(directoryRow(fixture.bravo()).attr("style")).as("the color of the season").isEqualTo("--team:#016aff");
		assertThat(directoryRow(fixture.delta()).attr("style")).as("invalid color").isEqualTo("--team:#8f8f8f");
		for (var file : List.of(teamPage(fixture.bravo().getId()), site("team/" + fixture.bravo().getId() + ".html"))) {
			assertThat(page(file).selectFirst(".team-header").attr("style")).as(file.toString()).isEqualTo("--team:#016aff");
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
		return season("team/" + teamId + ".html");
	}

	private Element directoryRow(org.ctc.domain.model.Team team) throws IOException {
		return page(site("teams.html")).selectFirst(".overview-row:has(a[href='team/" + team.getId() + ".html'])");
	}

	private String bestResult(org.ctc.domain.model.Team team) throws IOException {
		return page(site("team/" + team.getId() + ".html")).selectFirst(".career-best").text();
	}

	private Path site(String name) {
		return out.resolve("site").resolve(name).normalize();
	}

	private Path season(String name) {
		return site("season").resolve(fixture.season().getId().toString()).resolve(name);
	}

	/** The ID of the season, team or driver a page belongs to, or null for a page of the whole site. */
	private String owner(Path file) {
		var path = site(".").relativize(file);
		return List.of("season", "team", "driver").contains(path.getName(0).toString()) && path.getNameCount() > 1
				? path.getName(1).toString().replace(".html", "") : null;
	}

	private TreeSet<String> files() throws IOException {
		try (var files = Files.walk(site("."))) {
			return files.filter(Files::isRegularFile).map(file -> site(".").relativize(file).toString()).collect(Collectors.toCollection(TreeSet::new));
		}
	}

	private static Path target(Path page, Element link) {
		return page.resolveSibling(link.attr("href").split("#")[0]).normalize();
	}

	private static Document page(Path file) throws IOException {
		return Jsoup.parse(Files.readString(file));
	}
}
