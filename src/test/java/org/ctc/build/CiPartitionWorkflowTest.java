package org.ctc.build;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.Yaml;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.assertThat;

class CiPartitionWorkflowTest {
    @Test
    void givenIncompleteOrConflictingPartitionEvidence_whenCheckingTheAggregate_thenRejectFalseSuccess(
            @TempDir Path directory) throws Exception {
        // given
        Path log = directory.resolve("ci-partitions.log");
        Process process = new ProcessBuilder("python3", "-m", "unittest", "discover",
                "-s", "scripts/tests", "-p", "test_ci_partitions.py")
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            // when
            boolean complete = process.waitFor(30, TimeUnit.SECONDS);
            // then
            assertThat(complete).as("CI partition fixtures completed").isTrue();
            assertThat(process.exitValue()).as("partition fixtures: %s", Files.readString(log)).isZero();
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(child -> child.destroyForcibly());
                process.destroyForcibly();
                process.waitFor(10, TimeUnit.SECONDS);
            }
        }
    }
    @Test
    @SuppressWarnings("unchecked")
    void givenParallelWorkers_whenCheckingRequiredAndReleaseGates_thenRequireEveryExpectedJob() throws Exception {
        // given
        Map<String, Object> workflow = new Yaml().load(Files.readString(Path.of(".github/workflows/ci.yml")));
        var jobs = (Map<String, Map<String, Object>>) workflow.get("jobs");
        var aggregate = jobs.get("build-and-test");
        // when / then
        assertThat((List<String>) aggregate.get("needs")).containsExactlyInAnyOrder("changes", "prepare-tests", "test-partition");
        assertThat(aggregate.get("if")).isEqualTo("${{ !cancelled() }}");
        var worker = jobs.get("test-partition");
        assertThat((List<String>) worker.get("needs")).containsExactly("changes", "prepare-tests");
        assertThat(worker.get("if")).isEqualTo("needs.changes.outputs.code == 'true'");
        assertThat(worker.get("timeout-minutes")).as("a hanging group ends").isEqualTo(25);
        var strategy = (Map<String, Object>) worker.get("strategy");
        assertThat(strategy.get("fail-fast")).as("one failure must not cancel the other groups").isEqualTo(false);
        assertThat(((Map<String, List<String>>) strategy.get("matrix")).get("group")).as("the groups of test-partitions.py")
                .containsExactly("core-1", "core-2", "core-3", "core-4", "mariadb-1", "mariadb-2", "mariadb-3", "browser-1", "browser-2");
        assertThat((List<Map<String, Object>>) worker.get("steps")).anySatisfy(step -> {
            assertThat(step.get("uses")).isEqualTo("./.github/actions/test-partition");
            assertThat((Map<String, String>) step.get("with")).containsEntry("group", "${{ matrix.group }}");
        });
        assertThat(Files.readString(Path.of(".github/workflows/release.yml")))
                .contains(".github/workflows/ci.yml:build-and-test", ".github/workflows/ci.yml:docker-build",
                        ".github/workflows/codeql.yml:Analyze (java-kotlin)");
        assertThat((List<String>) jobs.get("docker-build").get("needs"))
                .containsExactly("changes", "dockerfile-noble-pin-guard");
    }

    @Test
    @SuppressWarnings("unchecked")
    void givenMavenCache_whenComparingItsUsers_thenTheFirstJobFillsItForAllPhasesUnderOneKey() throws Exception {
        // given
        Map<String, Object> workflow = new Yaml().load(Files.readString(Path.of(".github/workflows/ci.yml")));
        var jobs = (Map<String, Map<String, Object>>) workflow.get("jobs");
        Map<String, Object> action = new Yaml().load(Files.readString(Path.of(".github/actions/test-partition/action.yml")));
        Map<String, Object> releaseWorkflow = new Yaml().load(Files.readString(Path.of(".github/workflows/release.yml")));

        // when
        var release = (List<Map<String, Object>>) ((Map<String, Map<String, Object>>) releaseWorkflow.get("jobs"))
                .get("release").get("steps");
        var prepare = (List<Map<String, Object>>) jobs.get("prepare-tests").get("steps");
        var partition = (List<Map<String, Object>>) ((Map<String, Object>) action.get("runs")).get("steps");
        var aggregate = (List<Map<String, Object>>) jobs.get("build-and-test").get("steps");

        // then
        assertThat(cacheInputs(prepare)).as("cache inputs").contains("scripts/ci/warm-maven-cache.sh")
                .isEqualTo(cacheInputs(partition)).isEqualTo(cacheInputs(aggregate)).isEqualTo(cacheInputs(release));
        assertThat(prepare).as("warm-up after a cache miss").anySatisfy(step -> {
            assertThat(step.get("run")).isEqualTo("bash scripts/ci/warm-maven-cache.sh");
            assertThat(step.get("if")).isEqualTo("steps.java.outputs.cache-hit != 'true'");
        });
    }

    @Test
    void givenARepeatedGroup_whenNamingItsEvidence_thenItReplacesTheOldOneAndFindsTheOtherGroups() throws Exception {
        // given
        String workflow = Files.readString(Path.of(".github/workflows/ci.yml"));
        String action = Files.readString(Path.of(".github/actions/test-partition/action.yml"));

        // when / then
        assertThat(workflow + action).as("names of another attempt cannot be found").doesNotContain("run_attempt");
        for (String uploads : List.of(workflow, action))
            assertThat(uploads.split("actions/upload-artifact@", -1)).hasSameSizeAs(uploads.split("overwrite: true", -1));
    }

    @Test
    void givenAStalledDownload_whenPreparingAGroup_thenItIsStoppedAndRepeatedButTestsAreNot(@TempDir Path directory) throws Exception {
        // given
        String action = Files.readString(Path.of(".github/actions/test-partition/action.yml"));
        Path calls = directory.resolve("calls");
        String stallsOnce = "echo call >> '" + calls + "'; [ $(wc -l < '" + calls + "') -gt 1 ] || sleep 30";

        // when
        Process process = new ProcessBuilder("scripts/ci/fetch.sh", "1", "bash", "-c", stallsOnce).redirectErrorStream(true)
                .redirectOutput(directory.resolve("log").toFile()).start();

        // then
        assertThat(process.waitFor(20, TimeUnit.SECONDS)).as("the stalled call is stopped").isTrue();
        assertThat(process.exitValue()).isZero();
        assertThat(Files.readAllLines(calls)).hasSize(2);
        assertThat(action.lines().filter(line -> line.contains("docker pull") || line.contains("CLI install"))).hasSize(4)
                .allMatch(line -> line.contains("scripts/ci/fetch.sh"));
        assertThat(action).as("root processes outlive the limit of a normal user").doesNotContain("--with-deps", "apt-get");
        assertThat(action.lines().filter(line -> line.contains("run-partition.py"))).isNotEmpty().noneMatch(line -> line.contains("fetch.sh"));
    }

    @Test
    void givenPlaywrightsPackageList_whenReadingIt_thenOnlyPackageNamesAndFfmpegRemain(@TempDir Path directory) throws Exception {
        // given
        Path missing = Files.writeString(directory.resolve("missing"),
                "Missing system dependencies (2):\n  libnss3\n  fonts-noto-color-emoji\n");
        Path complete = Files.writeString(directory.resolve("complete"), "All system dependencies are installed.\n");
        Path unknown = Files.writeString(directory.resolve("unknown"), "Failed to simulate dependency install\n");

        // when / then
        assertThat(systemPackages(directory, missing)).containsExactly("0", "ffmpeg", "fonts-noto-color-emoji", "libnss3");
        assertThat(systemPackages(directory, complete)).containsExactly("0", "ffmpeg");
        assertThat(systemPackages(directory, unknown)).as("an unknown report must not pass silently").containsExactly("1");
    }

    @Test
    void givenCachedPackages_whenInstallingThem_thenAptHasNoSourceToLoadFrom() throws Exception {
        // given
        String script = Files.readString(Path.of("scripts/ci/system-packages.sh"));

        // when
        String install = script.substring(script.indexOf("  install)"));

        // then
        assertThat(install).contains("Dir::Etc::sourcelist=/dev/null", "Dir::Etc::sourceparts=/dev/null").doesNotContain("update", "Acquire");
    }

    @Test
    void givenDatabaseImagesOfTheTests_whenLoadingThemBeforehand_thenTheTagsAreTheSame() throws Exception {
        // given
        String action = Files.readString(Path.of(".github/actions/test-partition/action.yml"));
        var tags = java.util.regex.Pattern.compile("mariadb:[0-9.]+");
        var used = new java.util.TreeSet<String>();
        try (var sources = Files.walk(Path.of("src/test/java"))) {
            for (Path source : sources.filter(path -> path.toString().endsWith("IT.java")).toList())
                tags.matcher(Files.readString(source)).results().forEach(match -> used.add(match.group()));
        }

        // when / then
        assertThat(tags.matcher(action).results().map(java.util.regex.MatchResult::group)).containsExactlyInAnyOrderElementsOf(used);
        var ryuk = java.util.regex.Pattern.compile("testcontainers/ryuk:[0-9.]+");
        try (var type = org.testcontainers.DockerClientFactory.class.getResourceAsStream("/org/testcontainers/utility/RyukContainer.class")) {
            var matcher = ryuk.matcher(new String(type.readAllBytes(), java.nio.charset.StandardCharsets.ISO_8859_1));
            assertThat(matcher.find()).isTrue();
            assertThat(action).as("image of the current Testcontainers version").contains("docker pull --quiet " + matcher.group() + "\n");
        }
    }

    private static List<String> systemPackages(Path directory, Path report) throws Exception {
        Path output = directory.resolve("packages");
        Process process = new ProcessBuilder("scripts/ci/system-packages.sh", "list", report.toString()).redirectOutput(output.toFile()).start();
        assertThat(process.waitFor(20, TimeUnit.SECONDS)).isTrue();
        var result = new java.util.ArrayList<>(List.of(String.valueOf(process.exitValue())));
        result.addAll(Files.readAllLines(output));
        return result;
    }

    @SuppressWarnings("unchecked")
    private static String cacheInputs(List<Map<String, Object>> steps) {
        return steps.stream().filter(step -> String.valueOf(step.get("uses")).startsWith("actions/setup-java"))
                .map(step -> ((Map<String, String>) step.get("with")).get("cache-dependency-path"))
                .findFirst().orElseThrow();
    }

    @Test
    void givenBrowserPartition_whenMergingItsIncludes_thenOnlyTheGeneratedFileDefinesBrowserSelection() throws Exception {
        // given
        var factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var document = factory.newDocumentBuilder().parse(Path.of("pom.xml").toFile());
        var xpath = javax.xml.xpath.XPathFactory.newInstance().newXPath();
        String selection = "/project/profiles/profile[id='ci-browser']/build/plugins/plugin[artifactId='maven-failsafe-plugin']"
                + "/executions/execution[id='e2e-it']/configuration/includes";
        // when / then
        assertThat(xpath.evaluate(selection + "/@combine.self", document)).isEqualTo("override");
        assertThat(xpath.evaluate("count(" + selection + "/include)", document)).isEqualTo("0");
    }

}
