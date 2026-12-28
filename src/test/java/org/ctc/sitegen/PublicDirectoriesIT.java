package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.service.SeasonManagementService;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.ctc.testsupport.DirectoryFixture;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@Tag("integration")
class PublicDirectoriesIT {

	@Autowired private SiteGeneratorService generator;
	@Autowired private SiteProperties properties;
	@Autowired private DirectoryFixture fixtures;
	@Autowired private SeasonManagementService seasonManagement;
	@Autowired private TestHelper helper;
	@Autowired private MatchRepository matches;
	@Autowired private TransactionTemplate tx;
	@TempDir Path parent;
	private DirectoryFixture.Fixture fixture;
	private String outputDir;
	private boolean includeTestSeasons;

	@BeforeEach
	void generate() {
		outputDir = properties.getOutputDir();
		includeTestSeasons = properties.isIncludeTestSeasons();
		properties.setOutputDir(parent.resolve("site").toString());
		properties.setIncludeTestSeasons(true);
		fixture = fixtures.create();
		assertThat(generator.generate().getErrors()).isEmpty();
	}

	@AfterEach
	void restore() {
		properties.setOutputDir(outputDir);
		properties.setIncludeTestSeasons(includeTestSeasons);
		fixtures.delete(fixture);
	}

	@Test
	void whenGenerated_thenTheDriverDirectoryShowsTheFiguresOfTheProfiles() throws IOException {
		// given
		var directory = page("drivers.html");
		assertThat(directory.select("thead th").eachText()).containsExactly("Driver", "Team", "Points", "Avg. Points", "Races", "Wins", "FLs", "Poles");
		assertThat(directory.select("thead th[aria-label]").eachAttr("aria-label")).containsExactly("Average points", "Fastest laps");

		for (int number : new int[] {1, 2, 13, 60}) {
			// when
			var driver = fixture.drivers().get(number - 1);
			var figures = figures(row(directory, driver.getPsnId()));

			// then
			var career = page("driver/" + driver.getId() + ".html");
			var season = page("season/" + fixture.later().getId() + "/driver/" + driver.getId() + ".html");
			assertThat(figures).as(driver.getPsnId()).containsExactly(metric(career, "Total points"), metric(season, "Average points"),
					metric(career, "Races"), metric(career, "Wins"), metric(career, "Fastest laps"), metric(career, "Poles"));
		}
		assertThat(figures(row(directory, fixture.drivers().getFirst().getPsnId()))).containsExactly("199", "199.0", "1", "1", "0", "1");
		assertThat(figures(row(directory, fixture.idle().getPsnId()))).as("without a result").containsExactly("0", "0.0", "0", "0", "0", "0");
	}

	@Test
	void whenGenerated_thenATeamIsLinkedOnlyWithACareerPageAndFoundByItsEarlierName() throws IOException {
		// when
		var directory = page("drivers.html");
		var first = row(directory, fixture.drivers().getFirst().getPsnId());
		var second = row(directory, fixture.drivers().get(1).getPsnId());
		var idle = row(directory, fixture.idle().getPsnId());

		// then
		assertThat(first.select(".overview-row-team a").attr("href")).isEqualTo("team/" + fixture.alpha().getId() + ".html");
		assertThat(second.select(".overview-row-team a").text()).isEqualTo(fixture.bravo().getShortName());
		assertThat(second.select(".overview-row-team a").attr("href")).as("a sub-team leads to its parent").isEqualTo("team/" + fixture.bravoParent().getId() + ".html");
		assertThat(idle.select(".overview-row-team").text()).startsWith("T-I01");
		assertThat(idle.select(".overview-row-team a")).as("no page, no link").isEmpty();
		assertThat(first.attr("data-search")).contains(fixture.echo().getShortName().toLowerCase(), fixture.echo().getName().toLowerCase(), "2095", "2096");
	}

	@Test
	void whenGenerated_thenTheTeamDirectoryFollowsTheAlltimeStandings() throws IOException {
		// given
		var directory = page("teams.html");
		assertThat(directory.select("thead th").eachText()).containsExactly("Team", "Points", "Matches", "Wins", "Draws", "Losses", "Win rate", "Titles");

		// when
		var alpha = row(directory, fixture.alpha().getShortName());
		var bravo = row(directory, fixture.bravoParent().getShortName());
		var echo = row(directory, fixture.echo().getShortName());

		// then
		var career = page("team/" + fixture.alpha().getId() + ".html");
		assertThat(figures(alpha)).containsExactly(metric(career, "Points"), metric(career, "Matches played"), metric(career, "Wins"),
				metric(career, "Draws"), metric(career, "Losses"), "100%", "0").startsWith("15", "5", "5");
		assertThat(figures(bravo)).as("the sub-team counts for its parent").startsWith("0", "5", "0", "0", "5", "0%");
		assertThat(figures(echo)).as("without a match").containsExactly("0", "0", "0", "0", "0", "0%", "0");
		assertThat(bravo.attr("data-search")).contains(fixture.bravo().getName().toLowerCase());
		assertThat(alpha.select("img, .overview-row-name")).isNotEmpty();
		assertThat(alpha.attr("style")).contains("--team:");
		var standings = page("alltime-standings.html").select("tbody tr a").eachAttr("href");
		assertThat(directory.select(".overview-row-name").eachAttr("href").subList(0, standings.size())).containsExactlyElementsOf(standings);
	}

	@Test
	void whenGenerated_thenSeasonLinksLiveOnTheCareerPagesOnly() throws IOException {
		// when / then
		for (var name : List.of("drivers.html", "teams.html")) {
			var directory = page(name);
			assertThat(directory.select("main a[href*=standings]")).as(name).isEmpty();
			assertThat(directory.select(".overview-row a[href^=season/]").not(".overview-row-name")).as(name).isEmpty();
			assertThat(directory.select(".directory-hint").text()).as(name).contains("The figures count all seasons");
		}
		var driver = fixture.drivers().getFirst();
		assertThat(seasonLinks("driver/" + driver.getId() + ".html")).as("also the season without a result")
				.containsExactly(season(fixture.later().getId(), "driver", driver.getId()), season(fixture.earlier().getId(), "driver", driver.getId()));
		assertThat(seasonLinks("team/" + fixture.alpha().getId() + ".html"))
				.containsExactly(season(fixture.later().getId(), "team", fixture.alpha().getId()), season(fixture.earlier().getId(), "team", fixture.alpha().getId()));
		assertThat(page("team/" + fixture.alpha().getId() + ".html").select(".career-seasons tbody tr").last().select("td").get(2).text()).isEqualTo("-");
		var career = page("driver/" + driver.getId() + ".html").select(".career-seasons tbody tr");
		assertThat(career.select("td:nth-child(2)").eachText()).as("full team names").containsExactly(fixture.alpha().getName(), fixture.echo().getName());
		assertThat(seasonLinks("team/" + fixture.bravoParent().getId() + ".html")).containsExactly(season(fixture.later().getId(), "team", fixture.bravo().getId()));
		assertThat(row(page("teams.html"), fixture.echo().getShortName()).select("a").attr("href")).as("the latest season with a profile")
				.isEqualTo("season/" + fixture.earlier().getId() + "/team/" + fixture.echo().getId() + ".html");
		assertThat(row(page("teams.html"), "T-I01" + fixture.id()).select("a")).as("a team without any page stays plain text").isEmpty();
	}

	@Test
	void givenAReplacedTeam_whenGenerated_thenItsSuccessorHoldsTheSeasonAndNoEmptyRowIsLeft() throws IOException {
		// given
		var successor = tx.execute(status -> {
			var day = helper.createMatchdayInRegularPhase(fixture.earlier(), "Test early day", 1);
			var match = helper.createMatch(day, fixture.alpha(), fixture.echo());
			match.setHomeScore(50);
			match.setAwayScore(40);
			matches.save(match);
			return helper.createTeam("Test Successor " + fixture.id(), "T-S" + fixture.id());
		});
		fixture.teamIds().add(successor.getId());
		seasonManagement.replaceTeam(fixture.later().getId(), fixture.alpha().getId(), successor.getId(), java.time.LocalDate.of(2096, 6, 1));

		// when
		assertThat(generator.generate().getErrors()).isEmpty();

		// then
		assertThat(seasonLinks("team/" + fixture.alpha().getId() + ".html")).containsExactly(season(fixture.earlier().getId(), "team", fixture.alpha().getId()));
		assertThat(seasonLinks("team/" + successor.getId() + ".html")).containsExactly(season(fixture.later().getId(), "team", successor.getId()));
		var teams = page("teams.html");
		assertThat(row(teams, successor.getShortName()).attr("data-search")).contains(fixture.alpha().getName().toLowerCase());
		assertThat(row(teams, fixture.alpha().getShortName()).attr("data-seasons")).isEqualTo(fixture.earlier().getId().toString());
		var driver = row(page("drivers.html"), fixture.drivers().getFirst().getPsnId());
		assertThat(driver.select(".overview-row-team a").attr("href")).isEqualTo("team/" + successor.getId() + ".html");
		assertThat(driver.attr("data-search")).contains(fixture.alpha().getName().toLowerCase(), successor.getName().toLowerCase());
	}

	private List<String> seasonLinks(String career) throws IOException {
		var links = page(career).select(".career-seasons a").eachAttr("href");
		links.forEach(link -> assertThat(parent.resolve("site").resolve(career).resolveSibling(link).normalize()).exists());
		return links;
	}

	private static String season(UUID season, String kind, UUID id) {
		return "../season/" + season + "/" + kind + "/" + id + ".html";
	}

	private static Element row(Document directory, String name) {
		return directory.select(".overview-row").stream().filter(row -> row.select(".overview-row-name").text().equals(name)).findFirst().orElseThrow();
	}

	private static List<String> figures(Element row) {
		return row.select(".directory-figure > span:last-child").eachText();
	}

	private static String metric(Document profile, String name) {
		return profile.select(".profile-metrics div").stream().filter(entry -> entry.select("dt").text().equals(name)).findFirst().orElseThrow().select("dd").text();
	}

	private Document page(String name) throws IOException {
		return Jsoup.parse(Files.readString(parent.resolve("site").resolve(name)));
	}
}
