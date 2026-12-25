package org.ctc.build;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs the release scripts in {@code scripts/ci} in a temporary clone with a pushed master. Fake {@code gh}
 * and {@code docker} commands serve workflow runs, jobs, an existing release and an image revision from files,
 * or fail like an API error.
 */
class ReleaseScriptsTest {

	private static final String CI = ".github/workflows/ci.yml";
	private static final String CODEQL = ".github/workflows/codeql.yml";
	private static final String REQUIRED = CI + ":build-and-test\n" + CI + ":docker-build\n" + CODEQL
			+ ":Analyze (java-kotlin)\n";

	@TempDir
	Path dir;

	private Path work;
	private Path bin;

	@BeforeEach
	void createRepository() throws Exception {
		Path origin = dir.resolve("origin.git");
		work = dir.resolve("work");
		bin = Files.createDirectories(dir.resolve("bin"));
		command(dir, "git", "init", "--quiet", "--bare", "--initial-branch=master", origin.toString());
		command(dir, "git", "clone", "--quiet", origin.toString(), work.toString());
		Path gh = bin.resolve("gh");
		Files.writeString(gh, """
				#!/usr/bin/env bash
				if [ "$1 $2" = "release view" ]; then
				  [ -f "$FAKE_DIR/release.fail" ] && { echo "HTTP 502: Bad Gateway" >&2; exit 1; }
				  [ -f "$FAKE_DIR/release.txt" ] || { echo "release not found" >&2; exit 1; }
				  cat "$FAKE_DIR/release.txt"
				  exit 0
				fi
				if [ "$1 $2" = "release delete" ]; then
				  echo "$3" >> "$FAKE_DIR/deleted.txt"
				  exit 0
				fi
				[ "$1 $2 $3" = "api --method GET" ] || { echo "unexpected gh call: $*" >&2; exit 2; }
				case "$4" in
				  repos/owner/repo/actions/runs) file=runs ;;
				  repos/owner/repo/actions/runs/*/jobs) file=jobs-$(basename "$(dirname "$4")") ;;
				  *) echo "unexpected path: $4" >&2; exit 2 ;;
				esac
				if [ -f "$FAKE_DIR/$file.fail" ]; then
				  echo "HTTP 502: Bad Gateway" >&2
				  exit 1
				fi
				if [ -f "$FAKE_DIR/$file-stale.json" ]; then
				  printf '[%s]' "$(cat "$FAKE_DIR/$file-stale.json")"
				  [ -f "$FAKE_DIR/stale.forever" ] || rm "$FAKE_DIR/$file-stale.json"
				  exit 0
				fi
				printf '[%s]' "$(cat "$FAKE_DIR/$file.json")"
				""");
		Files.setPosixFilePermissions(gh, PosixFilePermissions.fromString("rwxr-xr-x"));
		Path docker = bin.resolve("docker");
		Files.writeString(docker, """
				#!/usr/bin/env bash
				[ "$1 $2 $3" = "buildx imagetools inspect" ] || { echo "unexpected docker call: $*" >&2; exit 2; }
				[ -f "$FAKE_DIR/image-revision.txt" ] || { echo "not found" >&2; exit 1; }
				cat "$FAKE_DIR/image-revision.txt"
				""");
		Files.setPosixFilePermissions(docker, PosixFilePermissions.fromString("rwxr-xr-x"));
		Files.writeString(work.resolve("pom.xml"), pom("1.3.0-SNAPSHOT"));
		git("add", "pom.xml");
		commit("chore: initial commit");
		git("tag", "-a", "v1.2.3", "-m", "Release v1.2.3");
		push();
	}

	@Nested
	class Gate {

		@Test
		void givenAllRequiredJobsSucceeded_whenGated_thenRelease() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");
			greenRuns();

			// when
			var run = gate(sha);

			// then
			assertThat(run.exit()).as("gate exit code: %s", run.output()).isZero();
			assertThat(run.outputs()).as("gate decision").containsEntry("decision", "release");
		}

		@Test
		void givenFailedCiRunAndCancelledCodeqlRun_whenGated_thenSkipNamingEach() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");
			runs(run(1, CI, "completed", "failure"), run(2, CODEQL, "completed", "cancelled"));

			// when
			var run = gate(sha);

			// then
			assertThat(run.exit()).as("gate exit code").isZero();
			assertThat(run.outputs()).as("gate decision").containsEntry("decision", "skip");
			assertThat(run.output()).as("skip notice").contains(CI + "=failure", CODEQL + "=cancelled");
		}

		@Test
		void givenCodeqlStillRunningAndNoRunOfAnotherRequiredWorkflow_whenGated_thenSkip() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");
			runs(run(2, CODEQL, "in_progress", null));

			// when
			var run = gate(sha, REQUIRED + ".github/workflows/other.yml:job\n");

			// then
			assertThat(run.outputs()).as("gate decision").containsEntry("decision", "skip");
			assertThat(run.output()).as("skip notice").contains(CI + "=missing", CODEQL + "=pending",
					".github/workflows/other.yml=missing");
		}

		@Test
		void givenSuccessfulRunWithoutARequiredJob_whenGated_thenSkip() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");
			runs(run(1, CI, "completed", "success"), run(2, CODEQL, "completed", "success"));
			jobs(1, job("build-and-test", "completed", "success"), job("docker-build", "completed", "skipped"));
			jobs(2, job("Analyze (java-kotlin)", "completed", "success"));

			// when
			var run = gate(sha, REQUIRED + CI + ":dockerfile-noble-pin-guard\n");

			// then
			assertThat(run.outputs()).as("gate decision").containsEntry("decision", "skip");
			assertThat(run.output()).as("skip notice").contains("docker-build=skipped",
					"dockerfile-noble-pin-guard=missing").doesNotContain("build-and-test=");
		}

		@Test
		void givenOlderFailedRunsBeforeAndAfterNewerSuccessfulRuns_whenGated_thenTheLatestRunCounts() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");
			greenRuns();
			jobs(3, job("Analyze (java-kotlin)", "completed", "success"));
			runs(run(0, CI, "completed", "failure"), run(1, CI, "completed", "success"),
					run(3, CODEQL, "completed", "success"), run(2, CODEQL, "completed", "failure"));

			// when
			var run = gate(sha);

			// then
			assertThat(run.outputs()).as("gate decision with a newer successful run").containsEntry("decision", "release");
		}

		@Test
		void givenMasterMovedPastTheRevision_whenGated_thenSkipAsObsolete() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");
			commitAndPush("feat: something newer");
			greenRuns();

			// when
			var run = gate(sha);

			// then
			assertThat(run.outputs()).as("gate decision for an obsolete revision").containsEntry("decision", "skip");
			assertThat(run.output()).as("skip notice").contains("master has moved on");
		}

		@Test
		void givenOnlyReleaseCommitsOfAnEarlierAttemptOnTop_whenGated_thenRelease() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");
			commit("release: v1.2.4");
			commitAndPush("chore: bump version to 1.3.0-SNAPSHOT [skip ci]");
			greenRuns();

			// when
			var run = gate(sha);

			// then
			assertThat(run.outputs()).as("gate decision with only release commits on top")
					.containsEntry("decision", "release");
		}

		@Test
		void givenWorkflowRunsApiFails_whenGated_thenTheGateFailsWithoutDecision() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");
			Files.writeString(bin.resolve("runs.fail"), "");

			// when
			var run = gate(sha);

			// then
			assertThat(run.exit()).as("gate exit code when the API fails").isNotZero();
			assertThat(run.outputs()).as("gate outputs when the API fails").doesNotContainKey("decision");
		}

		@Test
		void givenJobsApiFails_whenGated_thenTheGateFailsWithoutDecision() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");
			greenRuns();
			Files.writeString(bin.resolve("jobs-2.fail"), "");

			// when
			var run = gate(sha);

			// then
			assertThat(run.exit()).as("gate exit code when the jobs API fails").isNotZero();
			assertThat(run.outputs()).as("gate outputs when the jobs API fails").doesNotContainKey("decision");
		}

		@Test
		void givenTheTriggeringRunIsStillReportedAsRunning_whenGated_thenItReadsAgainAndReleases() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");
			greenRuns();
			staleRuns(run(1, CI, "in_progress", null), run(2, CODEQL, "completed", "success"));

			// when
			var run = triggeredGate(sha, 1, 1);

			// then
			assertThat(run.exit()).as("gate exit code: %s", run.output()).isZero();
			assertThat(run.outputs()).as("gate decision").containsEntry("decision", "release");
		}

		@Test
		void givenTheTriggeringRunStaysUnfinished_whenGated_thenTheGateFailsVisibly() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");
			greenRuns();
			staleRuns(run(1, CI, "in_progress", null), run(2, CODEQL, "completed", "success"));
			Files.writeString(bin.resolve("stale.forever"), "");

			// when
			var run = triggeredGate(sha, 1, 1);

			// then
			assertThat(run.exit()).as("gate exit code").isNotZero();
			assertThat(run.output()).as("error").contains(CI + "=unsettled", "Start the release by hand");
			assertThat(run.outputs()).as("gate outputs").doesNotContainKey("decision");
		}

		@Test
		void givenAnotherRunOrANewerAttemptIsRunning_whenGated_thenSkipWithoutWaiting() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");
			greenRuns();
			runs(run(1, CI, "in_progress", null), run(2, CODEQL, "completed", "success"));

			// when
			var otherRun = triggeredGate(sha, 2, 1);
			runs(run(1, CI, "in_progress", null).replace("\"id\":1,", "\"id\":1,\"run_attempt\":2,"), run(2, CODEQL, "completed", "success"));
			var newerAttempt = triggeredGate(sha, 1, 1);

			// then
			assertThat(otherRun.outputs()).as("CodeQL triggered while CI runs").containsEntry("decision", "skip");
			assertThat(newerAttempt.outputs()).as("the run was started again").containsEntry("decision", "skip");
		}

		@Test
		void givenTheListLacksTheTriggeringRunOrShowsItsFailedFirstAttempt_whenGated_thenItReadsAgainAndReleases() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");
			greenRuns();
			runs(run(1, CI, "completed", "success").replace("\"id\":1,", "\"id\":1,\"run_attempt\":2,"), run(2, CODEQL, "completed", "success"));

			// when
			staleRuns(run(2, CODEQL, "completed", "success"));
			var lacking = triggeredGate(sha, 1, 2);
			staleRuns(run(1, CI, "completed", "failure"), run(2, CODEQL, "completed", "success"));
			var firstAttempt = triggeredGate(sha, 1, 2);

			// then
			assertThat(lacking.outputs()).as("run missing at first: %s", lacking.output()).containsEntry("decision", "release");
			assertThat(firstAttempt.outputs()).as("first attempt listed: %s", firstAttempt.output()).containsEntry("decision", "release");
		}

		@Test
		void givenACompletedRunWithAJobStillReportedAsRunning_whenGated_thenItReadsAgainAndReleases() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");
			greenRuns();
			Files.writeString(bin.resolve("jobs-1-stale.json"), "{\"jobs\":[" + job("build-and-test", "completed", "success") + ","
					+ job("docker-build", "in_progress", null) + "]}");

			// when
			var run = triggeredGate(sha, 1, 1);

			// then
			assertThat(run.outputs()).as("gate decision: %s", run.output()).containsEntry("decision", "release");
		}

		@Test
		void givenARunGitHubMarkedAsStale_whenGatedByHand_thenSkipWithThatReason() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");
			greenRuns();
			runs(run(1, CI, "completed", "stale"), run(2, CODEQL, "completed", "success"));

			// when
			var run = gate(sha);

			// then
			assertThat(run.outputs()).as("gate decision").containsEntry("decision", "skip");
			assertThat(run.output()).as("skip notice").contains(CI + "=stale");
		}

		private void staleRuns(String... runs) throws IOException {
			Files.writeString(bin.resolve("runs-stale.json"), "{\"workflow_runs\":[" + String.join(",", runs) + "]}");
		}

		private Run triggeredGate(String sha, int runId, int attempt) throws Exception {
			return script("release-gate.sh", Map.of("SHA", sha, "REQUIRED_JOBS", REQUIRED, "OWNER_REPO", "owner/repo",
					"TRIGGER_RUN_ID", String.valueOf(runId), "TRIGGER_RUN_ATTEMPT", String.valueOf(attempt),
					"UNSETTLED_READS", "3", "UNSETTLED_WAIT", "0"));
		}

		private void greenRuns() throws IOException {
			runs(run(1, CI, "completed", "success"), run(2, CODEQL, "completed", "success"));
			jobs(1, job("build-and-test", "completed", "success"), job("docker-build", "completed", "success"),
					job("changes", "completed", "success"));
			jobs(2, job("Analyze (java-kotlin)", "completed", "success"));
		}

		private Run gate(String sha) throws Exception {
			return gate(sha, REQUIRED);
		}

		private Run gate(String sha, String required) throws Exception {
			return script("release-gate.sh", Map.of("SHA", sha, "REQUIRED_JOBS", required, "OWNER_REPO", "owner/repo"));
		}
	}

	@Nested
	class Version {

		@Test
		void givenFixSinceTheLastTag_whenVersionDetermined_thenPatchBump() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");

			// when
			var run = version(sha);

			// then
			assertThat(run.exit()).as("version exit code").isZero();
			assertThat(run.outputs()).as("version outputs").containsEntry("resume", "false")
					.containsEntry("new_version", "1.2.4").containsEntry("bump", "patch")
					.doesNotContainKey("should_skip").doesNotContainKey("next_snapshot");
		}

		@Test
		void givenFeatAndBreakingChangeFooter_whenVersionDetermined_thenMajorBump() throws Exception {
			// given
			commit("feat: a feature");
			String sha = commitAndPush("refactor: rework the API\n\nBREAKING CHANGE: the old URL is gone");

			// when
			var run = version(sha);

			// then
			assertThat(run.outputs()).as("version outputs").containsEntry("new_version", "2.0.0")
					.containsEntry("bump", "major");
		}

		@Test
		void givenFeat_whenVersionDetermined_thenMinorBump() throws Exception {
			// given
			String sha = commitAndPush("feat(lobby): a feature");

			// when
			var run = version(sha);

			// then
			assertThat(run.outputs()).as("version outputs").containsEntry("new_version", "1.3.0")
					.containsEntry("bump", "minor");
		}

		@Test
		void givenPerfAndDependencyChore_whenVersionDetermined_thenPatchBump() throws Exception {
			for (String subject : new String[] {"perf: faster standings", "chore(deps): update jsoup"}) {
				// given
				String sha = commitAndPush(subject);

				// when
				var run = version(sha);

				// then
				assertThat(run.outputs()).as("version outputs for %s", subject).containsEntry("bump", "patch");
			}
		}

		@Test
		void givenOnlyNonReleasingCommitsSinceTheLastTag_whenVersionDetermined_thenSkip() throws Exception {
			// given
			commit("docs: notes");
			commit("test: more cases");
			commit("chore: tidy");
			commit("refactor: rename");
			commit("style: format");
			commit("chore: bump version to 1.3.0-SNAPSHOT [skip ci]");
			String sha = commitAndPush("ci: tune the workflow");

			// when
			var run = version(sha);

			// then
			assertThat(run.exit()).as("version exit code: %s", run.output()).isZero();
			assertThat(run.outputs()).as("a change that does not reach the box needs no release")
					.containsEntry("should_skip", "true").doesNotContainKey("new_version");
		}

		@Test
		void givenTheRevisionIsAlreadyTagged_whenVersionDetermined_thenItResumesThatVersion() throws Exception {
			// given
			String sha = commitAndPush("feat: a feature");
			git("tag", "-a", "v1.3.0", "-m", "Release v1.3.0");

			// when
			var run = version(sha);

			// then
			assertThat(run.exit()).as("version exit code: %s", run.output()).isZero();
			assertThat(run.outputs()).as("a rerun completes the existing release").containsEntry("resume", "true")
					.containsEntry("new_version", "1.3.0");
		}

		@Test
		void givenNonSemverTagAboveTheLastRelease_whenVersionDetermined_thenItIsIgnored() throws Exception {
			// given
			git("tag", "-a", "v9.9.9-rc1", "-m", "Release candidate");
			String sha = commitAndPush("fix: a bug");

			// when
			var run = version(sha);

			// then
			assertThat(run.exit()).as("version exit code: %s", run.output()).isZero();
			assertThat(run.outputs()).as("version outputs").containsEntry("last_tag", "v1.2.3")
					.containsEntry("new_version", "1.2.4");
		}

		private Run version(String sha) throws Exception {
			return script("release-version.sh", Map.of("SHA", sha));
		}
	}

	@Nested
	class Plan {

		@Test
		void givenNoReleaseAndNoImage_whenPlanned_thenEveryPartIsCreated() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");

			// when
			var run = plan(sha);

			// then
			assertThat(run.exit()).as("plan exit code: %s", run.output()).isZero();
			assertThat(run.outputs()).as("plan outputs").containsEntry("publish", "true")
					.containsEntry("github_release", "true").containsEntry("image", "true");
		}

		@Test
		void givenDraftAndImageOfThisRevision_whenPlanned_thenTheRerunReusesBoth() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");
			release(true, sha);
			image(sha);

			// when
			var run = plan(sha);

			// then
			assertThat(run.exit()).as("plan exit code: %s", run.output()).isZero();
			assertThat(run.outputs()).as("a rerun completes only the missing parts")
					.containsEntry("github_release", "false").containsEntry("image", "false");
			assertThat(bin.resolve("deleted.txt")).as("deleted releases").doesNotExist();
		}

		@Test
		void givenDraftAndImageOfAnEarlierRevision_whenPlanned_thenBothAreReplaced() throws Exception {
			// given
			String earlier = commitAndPush("fix(deps): a dependency");
			release(true, earlier);
			image(earlier);
			String sha = commitAndPush("fix: a bug");

			// when
			var run = plan(sha);

			// then
			assertThat(run.exit()).as("plan exit code: %s", run.output()).isZero();
			assertThat(run.outputs()).as("the release must target the revision it contains")
					.containsEntry("github_release", "true").containsEntry("image", "true");
			assertThat(bin.resolve("deleted.txt")).as("the stale draft is removed").hasContent("v1.2.4");
		}

		@Test
		void givenImageWithoutRevisionLabel_whenPlanned_thenTheImageIsRebuilt() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");
			image("");

			// when
			var run = plan(sha);

			// then
			assertThat(run.outputs()).as("an image of unknown revision is never reused").containsEntry("image", "true");
		}

		@Test
		void givenPublishedReleaseOfAnotherRevision_whenPlanned_thenThePlanFails() throws Exception {
			// given
			String earlier = commitAndPush("fix(deps): a dependency");
			release(false, earlier);
			String sha = commitAndPush("fix: a bug");

			// when
			var run = plan(sha);

			// then
			assertThat(run.exit()).as("plan exit code for a published foreign release").isNotZero();
			assertThat(run.outputs()).as("plan outputs").doesNotContainKey("github_release");
			assertThat(bin.resolve("deleted.txt")).as("a published release is never deleted").doesNotExist();
		}

		@Test
		void givenDraftOfARevisionOutsideTheHistory_whenPlanned_thenThePlanFails() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");
			release(true, "0123456789abcdef0123456789abcdef01234567");

			// when
			var run = plan(sha);

			// then
			assertThat(run.exit()).as("plan exit code for an unrelated draft").isNotZero();
			assertThat(bin.resolve("deleted.txt")).as("an unrelated draft is never deleted").doesNotExist();
		}

		@Test
		void givenReleaseApiFails_whenPlanned_thenThePlanFailsWithoutDecision() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");
			Files.writeString(bin.resolve("release.fail"), "");

			// when
			var run = plan(sha);

			// then
			assertThat(run.exit()).as("plan exit code when the release API fails").isNotZero();
			assertThat(run.outputs()).as("plan outputs").doesNotContainKey("github_release");
		}

		@Test
		void givenDryRun_whenPlanned_thenNothingIsPublished() throws Exception {
			// given
			String sha = commitAndPush("fix: a bug");

			// when
			var run = script("release-plan.sh",
					Map.of("SHA", sha, "VERSION", "1.2.4", "IMAGE", "ghcr.io/owner/ctc-manager", "DRY_RUN", "true"));

			// then
			assertThat(run.exit()).as("plan exit code: %s", run.output()).isZero();
			assertThat(run.outputs()).as("a dry run publishes nothing").isEmpty();
		}

		private void release(boolean draft, String target) throws IOException {
			Files.writeString(bin.resolve("release.txt"), draft + " " + target + "\n");
		}

		private void image(String revision) throws IOException {
			Files.writeString(bin.resolve("image-revision.txt"), revision + "\n");
		}

		private Run plan(String sha) throws Exception {
			return script("release-plan.sh",
					Map.of("SHA", sha, "VERSION", "1.2.4", "IMAGE", "ghcr.io/owner/ctc-manager", "DRY_RUN", "false"));
		}
	}

	@Nested
	class ChangeBase {

		@Test
		void givenDocsCommitAfterUnreleasedCode_whenBaseDetermined_thenTheDiffContainsTheCode() throws Exception {
			// given
			String released = git("rev-parse", "HEAD").output().strip();
			commitFile("src/App.java", "feat: code whose CI was cancelled");
			commitFile("docs/notes.md", "docs: notes");
			push();

			// when
			var run = script("change-base.sh", Map.of());

			// then
			assertThat(run.exit()).as("change base exit code: %s", run.output()).isZero();
			assertThat(run.outputs()).as("base is the last released commit").containsEntry("base", released);
			assertThat(git("diff", "--name-only", run.outputs().get("base"), "HEAD").output().lines())
					.as("paths the CI filter classifies").contains("src/App.java", "docs/notes.md");
		}

		@Test
		void givenDocsCommitDirectlyAfterARelease_whenBaseDetermined_thenTheDiffContainsOnlyDocs() throws Exception {
			// given
			String released = commitFile("src/App.java", "feat: released code");
			git("tag", "-a", "v1.3.0", "-m", "Release v1.3.0");
			commitFile("docs/notes.md", "docs: notes");
			push();

			// when
			var run = script("change-base.sh", Map.of());

			// then
			assertThat(run.outputs()).as("base is the new release").containsEntry("base", released);
		}

		@Test
		void givenTheRevisionItselfIsReleased_whenItsCiIsRerun_thenBaseIsTheReleaseBefore() throws Exception {
			// given
			String previous = git("rev-parse", "HEAD").output().strip();
			commitFile("src/App.java", "feat: released code");
			git("tag", "-a", "v1.3.0", "-m", "Release v1.3.0");

			// when
			var run = script("change-base.sh", Map.of());

			// then
			assertThat(run.outputs()).as("a rerun still classifies the released code").containsEntry("base", previous);
		}

		@Test
		void givenReleaseCandidateTag_whenBaseDetermined_thenItIsIgnored() throws Exception {
			// given
			String released = git("rev-parse", "HEAD").output().strip();
			commitFile("src/App.java", "feat: code");
			git("tag", "-a", "v1.3.0-rc1", "-m", "Release candidate");
			commitFile("docs/notes.md", "docs: notes");

			// when
			var run = script("change-base.sh", Map.of());

			// then
			assertThat(run.outputs()).as("only full releases count").containsEntry("base", released);
		}

		@Test
		void givenNoReleaseTag_whenBaseDetermined_thenTheScriptFails() throws Exception {
			// given
			git("tag", "-d", "v1.2.3");
			commitFile("docs/notes.md", "docs: notes");

			// when
			var run = script("change-base.sh", Map.of());

			// then
			assertThat(run.exit()).as("a missing tag must not skip the build").isNotZero();
			assertThat(run.outputs()).as("no base is reported").doesNotContainKey("base");
		}

		private String commitFile(String path, String message) throws Exception {
			Path file = work.resolve(path);
			Files.createDirectories(file.getParent());
			Files.writeString(file, message);
			git("add", path);
			return commit(message);
		}
	}

	@Nested
	class Workflow {

		@Test
		void givenReleaseWorkflow_whenRead_thenThePlanChecksTheRevisionOfExistingParts() throws Exception {
			// given
			String workflow = Files.readString(Path.of(".github/workflows/release.yml"));

			// then
			assertThat(workflow).as("release planning").contains("bash scripts/ci/release-plan.sh")
					.contains("--label \"org.opencontainers.image.revision=$(git rev-parse HEAD)\"");
		}

		@Test
		void givenReleaseWorkflow_whenRead_thenItNeitherRetestsNorCommitsToMaster() throws Exception {
			// given
			String workflow = Files.readString(Path.of(".github/workflows/release.yml"));

			// then
			assertThat(workflow).as("release workflow")
					.doesNotContain("./mvnw verify").doesNotContain("git push").doesNotContain("git commit")
					.doesNotContain("RELEASE_TOKEN }}@github.com").contains("package -DskipTests");
		}

		@Test
		void givenReleaseWorkflow_whenRead_thenTheReleaseStaysADraftUntilItsBundleIsUploaded() throws Exception {
			// given
			String workflow = Files.readString(Path.of(".github/workflows/release.yml"));

			// then
			assertThat(workflow).as("release creation").contains("gh release create \"v${VERSION}\" --draft");
			assertThat(workflow.indexOf("--draft=false")).as("publication after the bundle upload")
					.isGreaterThan(workflow.indexOf("publish-deployment.sh"));
		}
	}

	private void runs(String... runs) throws IOException {
		Files.writeString(bin.resolve("runs.json"), "{\"workflow_runs\":[" + String.join(",", runs) + "]}");
	}

	private void jobs(int runId, String... jobs) throws IOException {
		Files.writeString(bin.resolve("jobs-" + runId + ".json"), "{\"jobs\":[" + String.join(",", jobs) + "]}");
	}

	private static String run(int id, String path, String status, String conclusion) {
		return "{\"id\":%d,\"path\":\"%s\",\"status\":\"%s\",\"conclusion\":%s}".formatted(id, path, status,
				json(conclusion));
	}

	private static String job(String name, String status, String conclusion) {
		return "{\"name\":\"%s\",\"status\":\"%s\",\"conclusion\":%s}".formatted(name, status, json(conclusion));
	}

	private static String json(String value) {
		return value == null ? "null" : "\"" + value + "\"";
	}

	private static String pom(String version) {
		return """
				<project>
				  <parent><version>4.0.0</version></parent>
				  <artifactId>ctc-manager</artifactId>
				  <version>%s</version>
				</project>
				""".formatted(version);
	}

	private void releaseCommit(String version) throws Exception {
		Files.writeString(work.resolve("pom.xml"), pom(version));
		git("add", "pom.xml");
		commit("release: v" + version);
	}

	private String commitAndPush(String message) throws Exception {
		String sha = commit(message);
		push();
		return sha;
	}

	private String commit(String message) throws Exception {
		git("commit", "--quiet", "--allow-empty", "-m", message);
		return git("rev-parse", "HEAD").output().strip();
	}

	private void push() throws Exception {
		git("push", "--quiet", "--follow-tags", "origin", "HEAD:master");
		git("fetch", "--quiet", "origin");
	}

	private Run git(String... args) throws Exception {
		var command = new ArrayList<>(List.of("git"));
		command.addAll(List.of(args));
		var run = command(work, command.toArray(String[]::new));
		assertThat(run.exit()).as("git %s: %s", String.join(" ", args), run.output()).isZero();
		return run;
	}

	private Run script(String name, Map<String, String> env) throws Exception {
		Path output = Files.createTempFile(dir, "github-output", ".txt");
		var environment = new HashMap<>(env);
		environment.put("GITHUB_OUTPUT", output.toString());
		var run = command(work, environment, "bash", Path.of("scripts/ci", name).toAbsolutePath().toString());
		var outputs = new HashMap<String, String>();
		for (String line : Files.readAllLines(output)) {
			int separator = line.indexOf('=');
			outputs.put(line.substring(0, separator), line.substring(separator + 1));
		}
		return new Run(run.exit(), run.output(), outputs);
	}

	private Run command(Path cwd, String... command) throws Exception {
		return command(cwd, Map.of(), command);
	}

	private Run command(Path cwd, Map<String, String> env, String... command) throws Exception {
		var process = new ProcessBuilder(command).directory(cwd.toFile()).redirectErrorStream(true);
		process.environment().putAll(Map.of("PATH", bin + ":" + System.getenv("PATH"), "FAKE_DIR", bin.toString(),
				"GIT_AUTHOR_NAME", "Test", "GIT_AUTHOR_EMAIL", "test@example.org", "GIT_COMMITTER_NAME", "Test",
				"GIT_COMMITTER_EMAIL", "test@example.org", "GIT_CONFIG_GLOBAL", "/dev/null", "GIT_CONFIG_NOSYSTEM", "1"));
		process.environment().putAll(env);
		Process started = process.start();
		assertThat(started.waitFor(60, TimeUnit.SECONDS)).as("%s finished", String.join(" ", command)).isTrue();
		return new Run(started.exitValue(), new String(started.getInputStream().readAllBytes(), StandardCharsets.UTF_8),
				Map.of());
	}

	private record Run(int exit, String output, Map<String, String> outputs) {
	}
}
