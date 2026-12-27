package org.ctc.testsupport;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.stream.Stream;
import org.ctc.CtcManagerApplication;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.TeamRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.core.LauncherConfig;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import org.junit.platform.launcher.listeners.TestExecutionSummary;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;

/** Runs small Spring test classes in a launcher of their own; this class starts no context, so the guard does not watch it. */
@Tag("integration")
class SharedDatabaseGuardIT {

	private static final String SHORT_NAME = "T-GRD";

	@AfterEach
	void removeFixtureRows() throws SQLException {
		try (var connection = DriverManager.getConnection(SharedDatabaseSnapshot.URL + ";IFEXISTS=TRUE", "sa", "");
				var delete = connection.prepareStatement("DELETE FROM teams WHERE short_name = ?")) {
			delete.setString(1, SHORT_NAME);
			delete.executeUpdate();
		}
	}

	@Test
	void givenClassThatLeavesARow_whenItEnds_thenItFailsWithItsNameTheTableAndTheRow() {
		// when
		var summary = run(LeavesTeam.class);

		// then
		assertThat(summary.getTestsSucceededCount()).as("the test method itself passes").isEqualTo(1);
		assertThat(summary.getFailures()).singleElement().satisfies(failure -> assertThat(failure.getException())
				.hasMessageContainingAll(LeavesTeam.class.getName(), "TEAMS added: 1", "'Test Guard Team'", "TESTING.md"));
	}

	@Test
	void givenClassAfterOneThatLeftARow_whenItEnds_thenItIsNotBlamed() {
		// when
		var summary = run(LeavesTeam.class, Clean.class);

		// then
		assertThat(summary.getTestsSucceededCount()).isEqualTo(2);
		assertThat(summary.getFailures()).singleElement().satisfies(failure -> assertThat(failure.getException())
				.hasMessageStartingWith(LeavesTeam.class.getName()));
	}

	@Test
	void givenClassesThatChangeAndRemoveARowTheyFound_whenTheyEnd_thenBothFail() {
		// when
		var summary = run(LeavesTeam.class, RenamesTeam.class, RemovesTeam.class);

		// then
		assertThat(summary.getFailures()).extracting(failure -> failure.getException().getMessage()).satisfiesExactly(
				added -> assertThat(added).startsWith(LeavesTeam.class.getName()),
				changed -> assertThat(changed).startsWith(RenamesTeam.class.getName()).contains("TEAMS changed: 1", "'Test Guard Renamed' [NAME]"),
				removed -> assertThat(removed).startsWith(RemovesTeam.class.getName()).contains("TEAMS removed: 1", "'Test Guard Renamed'"));
	}

	@Test
	void givenRowFromBeforeAll_whenTheClassEnds_thenOnlyAfterAllSavesIt() {
		// when
		var summary = run(CleansUpInAfterAll.class, LeavesTeamFromBeforeAll.class);

		// then
		assertThat(summary.getTestsSucceededCount()).isEqualTo(2);
		assertThat(summary.getFailures()).singleElement().satisfies(failure -> assertThat(failure.getException())
				.hasMessageContainingAll(LeavesTeamFromBeforeAll.class.getName(), "TEAMS added: 1"));
	}

	@Test
	void givenContextThatWritesWhileItStarts_whenTheClassEnds_thenTheRowCountsAsSeed() {
		// when
		var summary = run(StartsSeedingContext.class);

		// then
		assertThat(summary.getFailures()).isEmpty();
		assertThat(summary.getTestsSucceededCount()).isEqualTo(1);
	}

	@Test
	void givenClassWithAPrivateDatabase_whenItLeavesARow_thenItPasses() {
		// when
		var summary = run(LeavesTeamInPrivateDatabase.class);

		// then
		assertThat(summary.getFailures()).isEmpty();
		assertThat(summary.getTestsSucceededCount()).isEqualTo(1);
	}

	private static TestExecutionSummary run(Class<?>... types) {
		var request = LauncherDiscoveryRequestBuilder.request().selectors(Stream.of(types).map(DiscoverySelectors::selectClass).toList()).build();
		var config = LauncherConfig.builder().enableTestExecutionListenerAutoRegistration(false).build();
		var listener = new SummaryGeneratingListener();
		LauncherFactory.create(config).execute(request, listener);
		return listener.getSummary();
	}

	private static Team guardTeam() {
		return new Team("Test Guard Team", SHORT_NAME);
	}

	@CtcDevSpringBootContext
	static class LeavesTeam {
		@Test
		void save(@Autowired TeamRepository teams) {
			teams.save(guardTeam());
		}
	}

	@CtcDevSpringBootContext
	static class Clean {
		@Test
		void useTheSharedDatabase(@Autowired TeamRepository teams, @Autowired Environment environment) {
			assertThat(environment.getProperty("spring.datasource.url")).startsWith(SharedDatabaseSnapshot.URL + ";");
			teams.delete(teams.save(new Team("Test Guard Removed", "T-GRX")));
		}
	}

	@CtcDevSpringBootContext
	static class RenamesTeam {
		@Test
		void rename(@Autowired TeamRepository teams) {
			var team = teams.findAllByShortName(SHORT_NAME).getFirst();
			team.setName("Test Guard Renamed");
			teams.save(team);
		}
	}

	@CtcDevSpringBootContext
	static class RemovesTeam {
		@Test
		void remove(@Autowired TeamRepository teams) {
			teams.deleteAll(teams.findAllByShortName(SHORT_NAME));
		}
	}

	@CtcDevSpringBootContext
	static class LeavesTeamFromBeforeAll {
		@BeforeAll
		static void create(@Autowired TeamRepository teams) {
			teams.save(guardTeam());
		}

		@Test
		void find(@Autowired TeamRepository teams) {
			assertThat(teams.findAllByShortName(SHORT_NAME)).hasSize(1);
		}
	}

	@CtcDevSpringBootContext
	static class CleansUpInAfterAll extends LeavesTeamFromBeforeAll {
		@AfterAll
		static void remove(@Autowired TeamRepository teams) {
			teams.deleteAll(teams.findAllByShortName(SHORT_NAME));
		}
	}

	@SpringBootTest(classes = CtcManagerApplication.class)
	@ActiveProfiles("dev")
	@Import(StartsSeedingContext.Seed.class)
	static class StartsSeedingContext {
		@TestConfiguration
		static class Seed {
			@Bean
			CommandLineRunner guardSeed(TeamRepository teams) {
				return args -> teams.save(guardTeam());
			}
		}

		@Test
		void find(@Autowired TeamRepository teams) {
			assertThat(teams.findAllByShortName(SHORT_NAME)).hasSize(1);
		}
	}

	@SpringBootTest(classes = CtcManagerApplication.class,
			properties = "spring.datasource.url=jdbc:h2:mem:guardprivate;DB_CLOSE_DELAY=-1")
	@ActiveProfiles("dev")
	static class LeavesTeamInPrivateDatabase {
		@Test
		void save(@Autowired TeamRepository teams) {
			teams.save(guardTeam());
		}
	}
}
