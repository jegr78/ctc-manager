package org.ctc.build;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class AppScriptTest {
    @Test
    void whenRunningTheAppScriptFixtures_thenAllPass(@TempDir Path directory) throws Exception {
        // given
        Path output = directory.resolve("app-script.log");
        Process process = new ProcessBuilder("python3", "-B", "-m", "unittest", "discover",
                "-s", "scripts/tests", "-p", "test_app_script.py")
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            // when
            boolean completed = process.waitFor(30, TimeUnit.SECONDS);
            // then
            assertThat(completed).as("app script fixtures completed").isTrue();
            assertThat(process.exitValue()).as("app script fixtures: %s", Files.readString(output)).isZero();
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(child -> child.destroyForcibly());
                process.destroyForcibly();
                process.waitFor(10, TimeUnit.SECONDS);
            }
        }
    }
}
