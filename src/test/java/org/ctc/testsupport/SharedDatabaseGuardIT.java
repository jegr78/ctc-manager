package org.ctc.testsupport;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.stream.Stream;
import org.ctc.CtcManagerApplication;
import org.ctc.TestHelper;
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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;

/** Runs small Spring test classes in a launcher of their own; this class starts no context, so the guard does not watch it. */
@Tag("integration")
class SharedDatabaseGuardIT {

	private static final String SHORT_NAME = "T-GRD";

	private final JdbcTemplate shared = new JdbcTemplate(new DriverManagerDataSource(SharedDatabaseSnapshot.URL + ";IFEXISTS=TRUE", "sa", ""));

	@AfterEach
	void removeFixtureRows() {
		shared.update("DELETE FROM teams WHERE short_name = ?", SHORT_NAME);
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
	void givenClassThatRemovesTheRowOfAnEarlierClass_whenItEnds_thenItIsNotBlamed() {
		// when
		var summary = run(LeavesTeam.class, RemovesTeam.class);

		// then
		assertThat(summary.getFailures()).singleElement().satisfies(failure -> assertThat(failure.getException())
				.hasMessageStartingWith(LeavesTeam.class.getName()));
	}

	@Test
	void givenHelperRowOfAnEarlierClass_whenTheNextClassDeletesItsCreatedRows_thenTheRowStaysAndNobodyElseIsBlamed() {
		// when
		var summary = run(LeavesHelperTeam.class, DeletesCreatedRows.class);

		// then
		assertThat(summary.getTestsSucceededCount()).isEqualTo(2);
		assertThat(summary.getFailures()).singleElement().satisfies(failure -> assertThat(failure.getException())
				.hasMessageContainingAll(LeavesHelperTeam.class.getName(), "TEAMS added: 1"));
		assertThat(shared.queryForList("SELECT id FROM teams WHERE short_name = ?", SHORT_NAME)).as("the row of the earlier class").hasSize(1);
	}

	@Test
	void givenClassesThatChangeAndRemoveSeededRows_whenTheyEnd_thenBothFailAndTheRepairIsNoFinding() {
		// given
		run(Clean.class);
		var team = shared.queryForMap("SELECT id, name FROM teams WHERE short_name = 'T-ALF'");
		var alias = shared.queryForMap("SELECT * FROM psn_aliases ORDER BY id LIMIT 1");

		// when
		var summary = run(RenamesSeededTeam.class, RemovesSeededAlias.class);

		// then
		shared.update("UPDATE teams SET name = ? WHERE id = ?", team.get("NAME"), team.get("ID"));
		new SimpleJdbcInsert(shared).withTableName("PSN_ALIASES").execute(alias);
		assertThat(summary.getFailures()).extracting(failure -> failure.getException().getMessage()).satisfiesExactly(
				changed -> assertThat(changed).startsWith(RenamesSeededTeam.class.getName()).contains("TEAMS changed: 1", "'Test Guard Renamed' [NAME]"),
				removed -> assertThat(removed).startsWith(RemovesSeededAlias.class.getName()).contains("PSN_ALIASES removed: 1", alias.get("ID").toString()));
		assertThat(run(Clean.class).getFailures()).as("after the repair").isEmpty();
	}

	@Test
	void givenClassesThatLoseTheLogoFileOfASeededTeam_whenTheyEnd_thenEachOfThemFailsAndTheFileIsBack() {
		// when
		var summary = run(DeletesSeededLogo.class, Clean.class, ReplacesSeededLogo.class);

		// then
		assertThat(summary.getTestsSucceededCount()).as("each class finds the file again").isEqualTo(3);
		assertThat(summary.getFailures()).extracting(failure -> failure.getException().getMessage()).satisfiesExactly(
				deleted -> assertThat(deleted).startsWith(DeletesSeededLogo.class.getName() + " removed or replaced 1 logo files").contains(".png"),
				replaced -> assertThat(replaced).startsWith(ReplacesSeededLogo.class.getName() + " removed or replaced 1 logo files").contains(".png"));
		assertThat(run(Clean.class).getFailures()).as("after the guard restored the file").isEmpty();
	}

	@Test
	void givenRowWrittenBetweenTwoClasses_whenTheNextClassEnds_thenTheReportNamesTheEarlierClass() {
		// given
		run(Clean.class);
		shared.update("INSERT INTO teams (id, name, short_name, created_at, updated_at) VALUES (?, 'Test Guard Late', ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
				UUID.randomUUID(), SHORT_NAME);

		// when
		var summary = run(RemovesTeam.class, Clean.class);

		// then
		assertThat(summary.getTestsSucceededCount()).isEqualTo(2);
		assertThat(summary.getFailures()).singleElement().satisfies(failure -> assertThat(failure.getException())
				.hasMessageContainingAll("Rows were written after " + Clean.class.getName() + " ended", "TEAMS added: 1", "'Test Guard Late'"));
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
	void givenExistingDatabase_whenALaterContextWritesWhileItStarts_thenItsClassFails() {
		// when
		var summary = run(Clean.class, StartsWritingContext.class);

		// then
		assertThat(summary.getTestsSucceededCount()).isEqualTo(2);
		assertThat(summary.getFailures()).singleElement().satisfies(failure -> assertThat(failure.getException())
				.hasMessageContainingAll(StartsWritingContext.class.getName(), "TEAMS added: 1"));
	}

	@Test
	void givenContextStartThatFailsHalfway_whenBothClassesEnd_thenOnlyTheStartErrorIsReported() {
		// when
		var summary = run(FailsWhileStarting.class, Clean.class);

		// then
		assertThat(summary.getTestsSucceededCount()).isEqualTo(1);
		assertThat(summary.getFailures()).singleElement().satisfies(failure -> assertThat(failure.getException())
				.hasStackTraceContaining("Test Guard start failure"));
	}

	@Test
	void givenClassWithAPrivateDatabase_whenItLeavesARow_thenItPasses() {
		// given
		run(Clean.class);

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
	static class LeavesHelperTeam {
		@Test
		void create(@Autowired TestHelper helper) {
			helper.createTeam("Test Guard Team", SHORT_NAME);
		}
	}

	@CtcDevSpringBootContext
	static class DeletesCreatedRows {
		@Test
		void delete(@Autowired TestHelper helper) {
			helper.deleteCreated();
		}
	}

	@CtcDevSpringBootContext
	static class RenamesSeededTeam {
		@Test
		void rename(@Autowired JdbcTemplate jdbc) {
			assertThat(jdbc.update("UPDATE teams SET name = 'Test Guard Renamed' WHERE short_name = 'T-ALF'")).isEqualTo(1);
		}
	}

	@CtcDevSpringBootContext
	static class RemovesSeededAlias {
		@Test
		void remove(@Autowired JdbcTemplate jdbc) {
			assertThat(jdbc.update("DELETE FROM psn_aliases WHERE id = (SELECT id FROM psn_aliases ORDER BY id LIMIT 1)")).isEqualTo(1);
		}
	}

	@CtcDevSpringBootContext
	static class DeletesSeededLogo {
		@Test
		void delete(@Autowired JdbcTemplate jdbc, @Value("${app.upload-dir}") Path uploads) throws IOException {
			Files.delete(seededLogo(jdbc, uploads));
		}
	}

	@CtcDevSpringBootContext
	static class ReplacesSeededLogo {
		@Test
		void replace(@Autowired JdbcTemplate jdbc, @Value("${app.upload-dir}") Path uploads) throws IOException {
			assertThat(seededLogo(jdbc, uploads)).isRegularFile();
			Files.writeString(seededLogo(jdbc, uploads), "other content");
		}
	}

	private static Path seededLogo(JdbcTemplate jdbc, Path uploads) {
		return uploads.resolve(jdbc.queryForObject("SELECT logo_url FROM teams WHERE logo_url IS NOT NULL ORDER BY id LIMIT 1", String.class).substring("/uploads/".length()));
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
	@Import(StartsWritingContext.Writer.class)
	static class StartsWritingContext {
		@TestConfiguration
		static class Writer {
			@Bean
			CommandLineRunner guardRunner(TeamRepository teams) {
				return args -> teams.save(guardTeam());
			}
		}

		@Test
		void find(@Autowired TeamRepository teams) {
			assertThat(teams.findAllByShortName(SHORT_NAME)).hasSize(1);
		}
	}

	@SpringBootTest(classes = CtcManagerApplication.class)
	@ActiveProfiles("dev")
	@Import(FailsWhileStarting.Failure.class)
	static class FailsWhileStarting {
		@TestConfiguration
		static class Failure {
			@Bean
			@Order(Ordered.HIGHEST_PRECEDENCE)
			CommandLineRunner guardFailure() {
				return args -> {
					throw new IllegalStateException("Test Guard start failure");
				};
			}
		}

		@Test
		void neverRuns() {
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
